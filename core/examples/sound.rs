//! Runs 48 kHz stereo 16-bit sound from stdin through the engine to stdout, for measuring with other tools.
//! Usage: sound <level 0/1> <bass dB> <treble dB> <beats> <width> <room>
use music_core::dsp::{Equalizer, Settings};
use std::io::{Read, Write};

fn main() {
    let a: Vec<f32> = std::env::args().skip(1).map(|x| x.parse().expect("a number")).collect();
    let s = Settings {
        level: a[0] > 0.0,
        bass_boost_db: a[1],
        treble_db: a[2],
        beats: a[3],
        width: a[4],
        room: a[5],
        ..Settings::default()
    };
    let mut raw = Vec::new();
    std::io::stdin().read_to_end(&mut raw).unwrap();
    let mut sound: Vec<f32> =
        raw.as_chunks::<2>().0.iter().map(|b| f32::from(i16::from_le_bytes(*b)) / 32768.0).collect();
    let start = std::time::Instant::now();
    let mut eq = Equalizer::new(48000, 2, &s);
    sound.chunks_mut(1920).for_each(|c| eq.process(c));
    eprintln!(
        "{:.2}% of one processor core",
        start.elapsed().as_secs_f64() / (sound.len() as f64 / 96000.0) * 100.0
    );
    let out: Vec<u8> = sound.iter().flat_map(|x| ((x * 32768.0).round() as i16).to_le_bytes()).collect();
    std::io::stdout().write_all(&out).unwrap();
}
