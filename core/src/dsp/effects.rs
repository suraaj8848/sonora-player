//! The effects around the equalizer. Each works on one frame (one sample of every channel) at a time.
use super::{Biquad, db_to_gain};
use std::f32::consts::PI;

/// How much of the way a one-step smoother goes per sample to follow a change within `ms`.
fn pace(ms: f32, rate: f32) -> f32 {
    1.0 - (-1000.0 / (ms * rate)).exp()
}

/// Measures loudness the way broadcasters do (ITU-R BS.1770) and slowly turns the music up or down to one level.
pub struct Leveler {
    shelf: Biquad,
    high: Biquad,
    sum: f32,
    count: usize,
    size: usize,
    /// Average power, and how many tenths of a second it stands for.
    power: f32,
    heard: usize,
    db: f32,
    goal: f32,
    gain: f32,
    smooth: f32,
}

impl Leveler {
    const TARGET: f32 = -14.0;
    /// 12 seconds, long enough to leave the quiet and loud parts of one song alone.
    const MEMORY: usize = 120;
    /// Power below -50 dB is silence and says nothing about the song.
    const SILENCE: f32 = 1e-5;

    pub fn new(rate: f32, channels: usize) -> Self {
        // The two filters of the standard, for any sample rate.
        let k = (PI * 1_681.974_5 / rate).tan();
        let (vh, q) = (10f32.powf(3.999_844 / 20.0), 0.707_175_2);
        let vb = vh.powf(0.499_666_77);
        let shelf = Biquad::new(
            [vh + vb * k / q + k * k, 2.0 * (k * k - vh), vh - vb * k / q + k * k],
            [1.0 + k / q + k * k, 2.0 * (k * k - 1.0), 1.0 - k / q + k * k],
            channels,
        );
        let k = (PI * 38.135_47 / rate).tan();
        let q = 0.500_327_05;
        let a = [1.0 + k / q + k * k, 2.0 * (k * k - 1.0), 1.0 - k / q + k * k];
        let high = Biquad::new([a[0], -2.0 * a[0], a[0]], a, channels);
        let size = (rate / 10.0) as usize;
        let smooth = pace(20.0, rate);
        Self {
            shelf,
            high,
            sum: 0.0,
            count: 0,
            size,
            power: 0.0,
            heard: 0,
            db: 0.0,
            goal: 1.0,
            gain: 1.0,
            smooth,
        }
    }

    pub fn restart(&mut self) {
        (self.sum, self.count, self.heard) = (0.0, 0, 0);
    }

    /// Listens to one frame and returns how much to turn it up or down.
    pub fn follow(&mut self, frame: &[f32]) -> f32 {
        for (ch, &x) in frame.iter().enumerate() {
            let y = self.shelf.run(ch, x);
            let y = self.high.run(ch, y);
            self.sum += y * y;
        }
        self.count += 1;
        if self.count >= self.size {
            let power = self.sum / self.count as f32;
            (self.sum, self.count) = (0.0, 0);
            if power > Self::SILENCE {
                self.heard = (self.heard + 1).min(Self::MEMORY);
                self.power += (power - self.power) / self.heard as f32;
                // Not log10(): on Linux that one needs a system library from 2026.
                let wanted = (Self::TARGET + 0.691 - 10.0 * std::f32::consts::LOG10_E * self.power.ln()).clamp(-15.0, 6.0);
                // Finds its place in the first moments of a song, then moves too slowly to notice.
                let (down, up) = if self.heard < 6 { (8.0, 4.0) } else { (0.8, 0.15) };
                self.db += (wanted - self.db).clamp(-down, up);
                self.goal = db_to_gain(self.db);
            }
        }
        self.gain += (self.goal - self.gain) * self.smooth;
        self.gain
    }
}

/// Makes drums hit harder: when the low end jumps above its own recent level, that moment gets louder.
pub struct Punch {
    amount: f32,
    cut: f32,
    low: Vec<f32>,
    fast: f32,
    slow: f32,
    gain: f32,
    /// How quickly the two levels and the gain rise and fall.
    paces: [[f32; 2]; 3],
}

/// Follows `now`, with one pace for rising and one for falling.
fn follow(v: f32, now: f32, [up, down]: [f32; 2]) -> f32 {
    v + (now - v) * if now > v { up } else { down }
}

impl Punch {
    pub fn new(rate: f32, channels: usize) -> Self {
        let cut = 1.0 - (-2.0 * PI * 100.0 / rate).exp();
        let paces = [[1.0, 60.0], [80.0, 160.0], [1.0, 25.0]].map(|p| p.map(|ms| pace(ms, rate)));
        Self { amount: 0.0, cut, low: vec![0.0; channels], fast: 0.0, slow: 0.0, gain: 0.0, paces }
    }

    pub fn set(mut self, amount: f32) -> Self {
        self.amount = amount;
        self
    }

    pub fn hit(&mut self, frame: &mut [f32]) {
        let mut now = 0f32;
        for (low, x) in self.low.iter_mut().zip(frame.iter()) {
            *low += (x - *low) * self.cut;
            now = now.max(low.abs());
        }
        self.fast = follow(self.fast, now, self.paces[0]);
        self.slow = follow(self.slow, now, self.paces[1]);
        let jump = ((self.fast - self.slow * 1.3) / (self.fast + 1e-4)).clamp(0.0, 1.0);
        self.gain = follow(self.gain, self.amount * 3.0 * jump, self.paces[2]);
        for (low, x) in self.low.iter().zip(frame.iter_mut()) {
            *x += low * self.gain;
        }
    }
}

struct Echo {
    sound: Vec<f32>,
    at: usize,
    soft: f32,
}

impl Echo {
    fn new(len: usize) -> Self {
        Self { sound: vec![0.0; len.max(1)], at: 0, soft: 0.0 }
    }

    fn swap(&mut self, x: f32) {
        self.sound[self.at] = x;
        self.at = if self.at + 1 == self.sound.len() { 0 } else { self.at + 1 };
    }

    /// Sound going round between two walls, a little weaker and duller each time.
    fn walls(&mut self, x: f32) -> f32 {
        let y = self.sound[self.at];
        self.soft = y * 0.7 + self.soft * 0.3;
        self.swap(x + self.soft * 0.8);
        y
    }

    /// Smears single echoes into a cloud without colouring the sound.
    fn smear(&mut self, x: f32) -> f32 {
        let old = self.sound[self.at];
        self.swap(x + old * 0.5);
        old - x
    }
}

/// The echo of a room, after Schroeder and Moorer.
pub struct Room {
    amount: f32,
    /// Four pairs of walls and two smears for each ear. The ears differ a little, which makes it sound wide.
    ears: [([Echo; 4], [Echo; 2]); 2],
}

impl Room {
    pub fn new(rate: f32) -> Self {
        let ear = |more: f32| {
            let echo = |n: f32| Echo::new(((n + more) * rate / 44_100.0) as usize);
            ([1116.0, 1188.0, 1277.0, 1356.0].map(echo), [556.0, 225.0].map(echo))
        };
        Self { amount: 0.0, ears: [ear(0.0), ear(23.0)] }
    }

    pub fn set(mut self, amount: f32) -> Self {
        self.amount = amount;
        self
    }

    pub fn add(&mut self, frame: &mut [f32]) {
        let x = frame.iter().sum::<f32>() / frame.len() as f32 * 0.12;
        for (s, (walls, smears)) in frame.iter_mut().zip(&mut self.ears) {
            let mut y = walls.iter_mut().map(|w| w.walls(x)).sum::<f32>();
            for e in smears {
                y = e.smear(y);
            }
            *s += y * self.amount;
        }
    }
}
