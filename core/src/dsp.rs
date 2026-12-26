//! The sound engine: even volume -> preamp -> bass, treble and parametric bands -> beats -> stereo -> room -> peak limiter.
//! `process` never allocates, so it is safe to call on the audio thread.
mod effects;

use effects::{Leveler, Punch, Room};
use std::f32::consts::PI;

pub const MAX_GAIN_DB: f32 = 15.0;
pub const DEFAULT_FREQS: [f32; 10] =
    [31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0];
const CEILING: f32 = 0.98;
/// Far above real audio (1.0), but small enough that filters cannot overflow.
const MAX_INPUT: f32 = 8.0;
/// A filter that gets this loud is broken.
const MAX_INSIDE: f32 = 1e9;
/// Inaudible. Keeps silence from turning into tiny numbers that are very slow to calculate with.
const HUSH: f32 = 1e-18;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Band {
    pub freq: f32,
    pub gain_db: f32,
    pub q: f32,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Settings {
    pub enabled: bool,
    pub preamp_db: f32,
    pub bass_boost_db: f32,
    pub treble_db: f32,
    /// 0 to 1: how much harder drums hit.
    pub beats: f32,
    /// 0 is mono, 1 is as recorded, 2 is twice as wide.
    pub width: f32,
    /// 0 to 1: the echo of a room.
    pub room: f32,
    /// -1 is only left, 1 is only right.
    pub balance: f32,
    /// Plays quiet and loud songs equally loud.
    pub level: bool,
    pub bands: Vec<Band>,
}

impl Default for Settings {
    fn default() -> Self {
        let bands = DEFAULT_FREQS.iter().map(|&freq| Band { freq, gain_db: 0.0, q: 1.41 }).collect();
        Self {
            enabled: true,
            preamp_db: 0.0,
            bass_boost_db: 0.0,
            treble_db: 0.0,
            beats: 0.0,
            width: 1.0,
            room: 0.0,
            balance: 0.0,
            level: false,
            bands,
        }
    }
}

fn db_to_gain(db: f32) -> f32 {
    10f32.powf(db / 20.0)
}

/// Replaces NaN/infinite input with `fallback`, then clamps.
fn safe(v: f32, lo: f32, hi: f32, fallback: f32) -> f32 {
    if v.is_finite() { v.clamp(lo, hi) } else { fallback }
}

/// Audio EQ Cookbook biquad, transposed direct form II, one state per channel.
#[derive(Clone, Debug)]
struct Biquad {
    c: [f32; 5],
    z: Vec<[f32; 2]>,
}

impl Biquad {
    fn new(b: [f32; 3], a: [f32; 3], channels: usize) -> Self {
        let c = [b[0] / a[0], b[1] / a[0], b[2] / a[0], a[1] / a[0], a[2] / a[0]];
        Self { c, z: vec![[0.0; 2]; channels] }
    }

    fn peaking(rate: f32, band: Band, channels: usize) -> Self {
        let a = 10f32.powf(band.gain_db / 40.0);
        let (sin, cos) = (2.0 * PI * band.freq / rate).sin_cos();
        let alpha = sin / (2.0 * band.q);
        Self::new(
            [1.0 + alpha * a, -2.0 * cos, 1.0 - alpha * a],
            [1.0 + alpha / a, -2.0 * cos, 1.0 - alpha / a],
            channels,
        )
    }

    /// Lifts or lowers everything below `freq`, or everything above it when `high`.
    fn shelf(rate: f32, freq: f32, gain_db: f32, high: bool, channels: usize) -> Self {
        let a = 10f32.powf(gain_db / 40.0);
        let (sin, cos) = (2.0 * PI * freq / rate).sin_cos();
        let cos = if high { -cos } else { cos };
        let flip = if high { -1.0 } else { 1.0 };
        let k = 2.0 * a.sqrt() * sin / 2f32.sqrt();
        let (p, m) = (a + 1.0, a - 1.0);
        Self::new(
            [a * (p - m * cos + k), flip * 2.0 * a * (m - p * cos), a * (p - m * cos - k)],
            [p + m * cos + k, flip * -2.0 * (m + p * cos), p + m * cos - k],
            channels,
        )
    }

    fn run(&mut self, ch: usize, x: f32) -> f32 {
        let [b0, b1, b2, a1, a2] = self.c;
        let z = &mut self.z[ch];
        let y = b0 * x + z[0];
        z[0] = b1 * x - a1 * y + z[1];
        z[1] = b2 * x - a2 * y;
        y
    }
}

pub struct Equalizer {
    rate: f32,
    channels: usize,
    enabled: bool,
    preamp: f32,
    filters: Vec<Biquad>,
    level: Option<Leveler>,
    punch: Option<Punch>,
    width: f32,
    sides: [f32; 2],
    room: Option<Room>,
    limiter: f32,
    release: f32,
}

impl Equalizer {
    pub fn new(sample_rate: u32, channels: usize, settings: &Settings) -> Self {
        let rate = sample_rate.clamp(8000, 768_000) as f32;
        let mut eq = Self {
            rate,
            channels: channels.max(1),
            enabled: false,
            preamp: 1.0,
            filters: Vec::new(),
            level: None,
            punch: None,
            width: 1.0,
            sides: [1.0; 2],
            room: None,
            limiter: 1.0,
            release: 1.0 - (-1.0 / (0.1 * rate)).exp(),
        };
        eq.apply(settings);
        eq
    }

    /// Rebuilds the filters. Keeps their state when the layout is unchanged,
    /// so dragging a slider does not restart them.
    pub fn apply(&mut self, s: &Settings) {
        self.enabled = s.enabled;
        self.preamp = db_to_gain(safe(s.preamp_db, -MAX_GAIN_DB, MAX_GAIN_DB, 0.0));
        let bass = safe(s.bass_boost_db, 0.0, MAX_GAIN_DB, 0.0);
        let treble = safe(s.treble_db, -MAX_GAIN_DB, MAX_GAIN_DB, 0.0);
        let mut next = vec![
            Biquad::shelf(self.rate, 90.0, bass, false, self.channels),
            Biquad::shelf(self.rate, (self.rate * 0.2).min(6000.0), treble, true, self.channels),
        ];
        for b in &s.bands {
            let band = Band {
                freq: safe(b.freq, 20.0, self.rate * 0.45, 1000.0),
                gain_db: safe(b.gain_db, -MAX_GAIN_DB, MAX_GAIN_DB, 0.0),
                q: safe(b.q, 0.1, 10.0, 1.41),
            };
            next.push(Biquad::peaking(self.rate, band, self.channels));
        }
        if next.len() == self.filters.len() {
            for (n, old) in next.iter_mut().zip(&mut self.filters) {
                std::mem::swap(&mut n.z, &mut old.z);
            }
        }
        self.filters = next;

        // Each effect keeps what it has heard so far, and costs nothing while it is off.
        let (rate, channels) = (self.rate, self.channels);
        let old = self.level.take();
        self.level = s.level.then(|| old.unwrap_or_else(|| Leveler::new(rate, channels)));
        let beats = safe(s.beats, 0.0, 1.0, 0.0);
        let old = self.punch.take();
        self.punch = (beats > 0.0).then(|| old.unwrap_or_else(|| Punch::new(rate, channels)).set(beats));
        let room = safe(s.room, 0.0, 1.0, 0.0);
        let old = self.room.take();
        self.room = (room > 0.0 && channels <= 2).then(|| old.unwrap_or_else(|| Room::new(rate)).set(room));
        self.width = safe(s.width, 0.0, 2.0, 1.0);
        let balance = safe(s.balance, -1.0, 1.0, 0.0);
        self.sides = [(1.0 - balance).min(1.0), (1.0 + balance).min(1.0)];
    }

    /// A new song starts, so what was learned about the loudness of the last one no longer counts.
    pub fn restart(&mut self) {
        if let Some(l) = &mut self.level {
            l.restart();
        }
    }

    /// Processes interleaved samples in place.
    pub fn process(&mut self, samples: &mut [f32]) {
        if !self.enabled {
            return;
        }
        for frame in samples.chunks_exact_mut(self.channels) {
            for s in frame.iter_mut() {
                *s = if s.is_finite() { s.clamp(-MAX_INPUT, MAX_INPUT) } else { 0.0 } + HUSH;
            }
            let gain = self.level.as_mut().map_or(1.0, |l| l.follow(frame)) * self.preamp;
            for (ch, s) in frame.iter_mut().enumerate() {
                let mut x = *s * gain;
                for f in &mut self.filters {
                    x = f.run(ch, x);
                }
                if x.is_nan() || x.abs() > MAX_INSIDE {
                    // Never let a broken filter state silence the rest of the song.
                    self.filters.iter_mut().for_each(|f| f.z[ch] = [0.0; 2]);
                    x = 0.0;
                }
                *s = x;
            }
            if let Some(p) = &mut self.punch {
                p.hit(frame);
            }
            if let [l, r] = frame {
                let (mid, side) = ((*l + *r) * 0.5, (*l - *r) * 0.5 * self.width);
                *l = (mid + side) * self.sides[0];
                *r = (mid - side) * self.sides[1];
            }
            if let Some(r) = &mut self.room {
                r.add(frame);
            }
            let peak = frame.iter().fold(0f32, |m, x| m.max(x.abs()));
            let target = if peak > CEILING { CEILING / peak } else { 1.0 };
            if target < self.limiter {
                self.limiter = target;
            } else {
                self.limiter += (target - self.limiter) * self.release;
            }
            for s in frame {
                *s *= self.limiter;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn gain_at(freq: f32, s: &Settings) -> f32 {
        let mut eq = Equalizer::new(48000, 2, s);
        let mut buf: Vec<f32> =
            (0..48000).flat_map(|i| [0.05 * (2.0 * PI * freq * i as f32 / 48000.0).sin(); 2]).collect();
        eq.process(&mut buf);
        let peak = buf[48000..].iter().fold(0f32, |m, x| m.max(x.abs()));
        20.0 * (peak / 0.05).log10()
    }

    #[test]
    fn flat_is_transparent() {
        for f in [50.0, 1000.0, 10000.0] {
            assert!(gain_at(f, &Settings::default()).abs() < 0.1);
        }
    }

    #[test]
    fn band_changes_its_own_frequency() {
        let mut s = Settings::default();
        s.bands[5].gain_db = 9.0;
        assert!((gain_at(1000.0, &s) - 9.0).abs() < 0.3);
        assert!(gain_at(60.0, &s).abs() < 0.3);
        s.bands[5].gain_db = -9.0;
        assert!((gain_at(1000.0, &s) + 9.0).abs() < 0.3);
    }

    #[test]
    fn bass_boost_lifts_only_lows() {
        let s = Settings { bass_boost_db: 10.0, ..Settings::default() };
        assert!(gain_at(30.0, &s) > 9.0);
        assert!(gain_at(5000.0, &s).abs() < 0.3);
    }

    #[test]
    fn treble_changes_only_highs() {
        for db in [10.0, -10.0] {
            let s = Settings { treble_db: db, ..Settings::default() };
            assert!((gain_at(18000.0, &s) - db).abs() < 1.0);
            assert!(gain_at(300.0, &s).abs() < 0.3);
        }
    }

    /// Four drum hits a second, each a short falling tone.
    fn drums() -> Vec<f32> {
        (0..96000)
            .flat_map(|i| {
                let t = (i % 12000) as f32 / 48000.0;
                [0.2 * (-t * 25.0).exp() * (2.0 * PI * 60.0 * t).sin(); 2]
            })
            .collect()
    }

    #[test]
    fn beats_lift_drums_but_not_a_steady_bass() {
        let s = Settings { beats: 1.0, ..Settings::default() };
        let peak = |v: &[f32]| v[96000..].iter().fold(0f32, |m, x| m.max(x.abs()));
        let plain = drums();
        let mut hit = plain.clone();
        Equalizer::new(48000, 2, &s).process(&mut hit);
        let lift = 20.0 * (peak(&hit) / peak(&plain)).log10();
        assert!((3.0..10.0).contains(&lift), "{lift}");
        assert!(gain_at(60.0, &s).abs() < 1.5, "{}", gain_at(60.0, &s));
        assert!(gain_at(3000.0, &s).abs() < 0.3);
    }

    #[test]
    fn width_and_balance_move_the_sides() {
        let run = |width, balance| {
            let s = Settings { width, balance, ..Settings::default() };
            let mut buf = [0.4, 0.2].repeat(200);
            Equalizer::new(48000, 2, &s).process(&mut buf);
            [buf[398], buf[399]]
        };
        let near = |a: [f32; 2], b: [f32; 2]| (a[0] - b[0]).abs() < 0.01 && (a[1] - b[1]).abs() < 0.01;
        assert!(near(run(1.0, 0.0), [0.4, 0.2]));
        assert!(near(run(0.0, 0.0), [0.3, 0.3]));
        assert!(near(run(2.0, 0.0), [0.5, 0.1]));
        assert!(near(run(1.0, 1.0), [0.0, 0.2]));
        assert!(near(run(1.0, -0.5), [0.4, 0.1]));
    }

    #[test]
    fn room_echoes_and_then_falls_silent() {
        let s = Settings { room: 1.0, ..Settings::default() };
        let mut eq = Equalizer::new(48000, 2, &s);
        let mut buf = vec![0f32; 48000 * 2 * 4];
        buf[..960].fill(0.5);
        eq.process(&mut buf);
        let power = |from: f32| {
            let i = (from * 48000.0) as usize * 2;
            (buf[i..i + 9600].iter().map(|x| x * x).sum::<f32>() / 9600.0).sqrt()
        };
        assert!(power(0.1) > 0.003, "{}", power(0.1));
        assert!(power(0.1) < 0.2, "{}", power(0.1));
        assert!(power(3.8) < 0.0003, "{}", power(3.8));
    }

    #[test]
    fn quiet_and_loud_songs_come_out_equally_loud() {
        let s = Settings { level: true, ..Settings::default() };
        let mut eq = Equalizer::new(48000, 2, &s);
        // One engine plays them in a row, as in real life.
        for volume in [0.1, 0.7, 0.12, 0.5] {
            eq.restart();
            let mut buf: Vec<f32> = (0..48000 * 6)
                .flat_map(|i| [volume * (2.0 * PI * 997.0 * i as f32 / 48000.0).sin(); 2])
                .collect();
            eq.process(&mut buf);
            let at = |sec: usize| {
                20.0 * buf[sec * 96000..][..9600].iter().fold(0f32, |m, x| m.max(x.abs())).log10()
            };
            assert!((at(5) + 14.0).abs() < 0.5, "{volume}: {}", at(5));
            assert!((at(1) + 14.0).abs() < 2.0, "{volume}: {}", at(1));
        }
        // Silence between songs is not turned up into noise.
        eq.restart();
        let mut quiet = vec![0.0005f32; 48000 * 6];
        eq.process(&mut quiet);
        assert!(quiet.iter().all(|x| x.abs() < 0.0015));
    }

    #[test]
    fn never_clips_or_emits_nan() {
        let mut s = Settings {
            preamp_db: 15.0,
            bass_boost_db: 15.0,
            treble_db: 15.0,
            beats: 1.0,
            width: 2.0,
            room: 1.0,
            level: true,
            ..Settings::default()
        };
        s.bands.iter_mut().for_each(|b| b.gain_db = 15.0);
        s.bands[0].freq = f32::NAN;
        let mut eq = Equalizer::new(44100, 2, &s);
        let mut buf: Vec<f32> = (0..88200).map(|i| if i % 80 < 40 { 1.0 } else { -1.0 }).collect();
        buf[100] = f32::NAN;
        buf[101] = f32::INFINITY;
        eq.process(&mut buf);
        assert!(buf.iter().all(|x| x.is_finite() && x.abs() <= 1.0));
    }

    #[test]
    fn disabled_leaves_audio_untouched() {
        let s = Settings { enabled: false, preamp_db: 12.0, ..Settings::default() };
        let mut buf = vec![0.3, -0.7, 0.1, 0.9];
        Equalizer::new(48000, 2, &s).process(&mut buf);
        assert_eq!(buf, [0.3, -0.7, 0.1, 0.9]);
    }
}
