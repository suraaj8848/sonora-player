//! Tries to break the engine with random and hostile input. Seeded, so failures repeat.
use music_core::dsp::{Band, Equalizer, Settings};
use music_core::link::{Query, parse};

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
    fn below(&mut self, n: usize) -> usize {
        (self.next() % n as u64) as usize
    }
    /// Any bit pattern: NaN, infinities, denormals and huge values included.
    fn wild(&mut self) -> f32 {
        f32::from_bits(self.next() as u32)
    }
    fn unit(&mut self) -> f32 {
        self.below(20001) as f32 / 10000.0 - 1.0
    }
}

fn wild_settings(r: &mut Rng) -> Settings {
    let n = r.below(20);
    let bands = (0..n).map(|_| Band { freq: r.wild(), gain_db: r.wild(), q: r.wild() }).collect();
    Settings {
        enabled: true,
        preamp_db: r.wild(),
        bass_boost_db: r.wild(),
        treble_db: r.wild(),
        beats: r.wild(),
        width: r.wild(),
        room: r.wild(),
        balance: r.wild(),
        level: r.below(2) == 0,
        bands,
    }
}

#[test]
fn garbage_settings_and_samples_stay_in_range() {
    let mut r = Rng(0x5EED);
    for _ in 0..3000 {
        let rate = [0, 8000, 22050, 44100, 48000, 96000, 192_000, u32::MAX][r.below(8)];
        let channels = r.below(9);
        let mut eq = Equalizer::new(rate, channels, &wild_settings(&mut r));
        for _ in 0..4 {
            let len = r.below(600) * channels.max(1);
            let mut buf: Vec<f32> =
                (0..len).map(|_| if r.below(4) == 0 { r.wild() } else { r.unit() }).collect();
            eq.process(&mut buf);
            assert!(buf.iter().all(|x| x.is_finite() && x.abs() <= 1.0), "rate {rate} channels {channels}");
            eq.apply(&wild_settings(&mut r));
        }
    }
}

#[test]
fn recovers_after_bad_samples() {
    let s = Settings::default();
    let mut eq = Equalizer::new(48000, 2, &s);
    eq.process(&mut [f32::NAN, f32::MAX, f32::INFINITY, f32::MIN]);
    eq.process(&mut vec![0.0; 48000 * 2 * 3]);
    let input: Vec<f32> = (0..9600).map(|i| 0.2 * ((i / 2) as f32 * 0.1).sin()).collect();
    let mut out = input.clone();
    eq.process(&mut out);
    assert!(input.iter().zip(&out).all(|(a, b)| (a - b).abs() < 0.01), "sound did not recover");
}

#[test]
fn chunk_size_does_not_change_the_sound() {
    let mut s = Settings {
        bass_boost_db: 6.0,
        treble_db: 3.0,
        beats: 0.7,
        width: 1.4,
        room: 0.5,
        level: true,
        ..Settings::default()
    };
    s.bands[3].gain_db = 8.0;
    let mut r = Rng(7);
    let mut whole: Vec<f32> = (0..20000).map(|_| r.unit() * 0.9).collect();
    let mut pieces = whole.clone();
    Equalizer::new(44100, 2, &s).process(&mut whole);
    let mut eq = Equalizer::new(44100, 2, &s);
    let mut rest = &mut pieces[..];
    while !rest.is_empty() {
        let n = ((r.below(300) + 1) * 2).min(rest.len());
        let (a, b) = rest.split_at_mut(n);
        eq.process(a);
        rest = b;
    }
    assert_eq!(whole, pieces);
}

#[test]
fn random_text_never_crashes_the_search_box() {
    let bits = [
        "https://",
        "http://",
        "youtube.com",
        "youtu.be/",
        "open.spotify.com",
        "/watch",
        "?",
        "v=",
        "&",
        "=",
        "#",
        "list=",
        "spotify:",
        "track",
        ":",
        "/",
        "//",
        "%00",
        "\0",
        "é",
        "🎵",
        "İ",
        "日本",
        " ",
        "\n",
        "dQw4w9WgXcQ",
        "@",
        "..",
        "intl-",
        "'; DROP TABLE x",
    ];
    let mut r = Rng(99);
    for _ in 0..300_000 {
        let text: String = (0..r.below(9)).map(|_| bits[r.below(bits.len())]).collect();
        if let Query::YoutubeVideo { id, .. } = parse(&text) {
            assert!(
                id.len() == 11 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
            );
        }
    }
    parse(&"https://youtube.com/watch?".repeat(100_000));
}

/// Real answers with random parts removed, swapped or replaced must never crash the reader.
#[test]
fn damaged_pages_never_crash() {
    use serde_json::{Value, json};
    fn damage(v: &mut Value, r: &mut Rng) {
        if r.below(12) == 0 {
            *v = [Value::Null, json!(-1), json!("x • 1:99 • ∞"), json!([]), json!({}), json!([[{}]])]
                [r.below(6)]
            .clone();
            return;
        }
        match v {
            Value::Array(a) => a.iter_mut().for_each(|x| damage(x, r)),
            Value::Object(o) => o.values_mut().for_each(|x| damage(x, r)),
            _ => {}
        }
    }
    let run = json!({"runs": [{"text": "Name", "navigationEndpoint": {"browseEndpoint": {"browseId": "UC1", "params": "a"}, "watchEndpoint": {"videoId": "tqxRidAWER8"}}}]});
    let art = json!({"musicThumbnailRenderer": {"thumbnailCrop": "MUSIC_THUMBNAIL_CROP_CIRCLE", "thumbnail": {"thumbnails": [{"url": "https://yt3.googleusercontent.com/x=w60-h60", "width": 60}]}}});
    let row = json!({"musicResponsiveListItemRenderer": {"flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {"text": run}}, {"musicResponsiveListItemFlexColumnRenderer": {"text": run}}], "thumbnail": art, "playlistItemData": {"videoId": "tqxRidAWER8"}}});
    let two = json!({"musicTwoRowItemRenderer": {"title": run, "subtitle": run, "thumbnailRenderer": art, "navigationEndpoint": {"browseEndpoint": {"browseId": "MPEDtqxRidAWER8"}}}});
    let whole = json!({"header": {"musicResponsiveHeaderRenderer": {"title": run, "straplineTextOne": run, "thumbnail": art, "description": {"x": {"description": run}}}},
        "a": [row, two, {"musicCardShelfRenderer": {"title": run, "subtitle": run, "thumbnail": art, "contents": [row]}}, {"musicShelfRenderer": {"title": run, "contents": [row, row], "continuations": [{"nextContinuationData": {"continuation": "t"}}]}},
            {"musicCarouselShelfRenderer": {"header": {"h": {"title": run}}, "contents": [two, row]}}, {"gridRenderer": {"items": [{"musicNavigationButtonRenderer": {"buttonText": run, "clickCommand": {"browseEndpoint": {"browseId": "FE"}}}}]}},
            {"chipCloudChipRenderer": {"text": run, "navigationEndpoint": {"browseEndpoint": {"browseId": "FE"}}}}]});
    let mut r = Rng(0xBAD);
    for _ in 0..20_000 {
        let mut v = whole.clone();
        damage(&mut v, &mut r);
        let short = music_core::pages::read(v.to_string().as_bytes()).expect("still JSON");
        serde_json::from_str::<Value>(&short).expect("answers with JSON");
    }
    let text = whole.to_string();
    for _ in 0..5000 {
        let mut bytes = text.clone().into_bytes();
        for _ in 0..=r.below(4) {
            let i = r.below(bytes.len());
            bytes[i] = r.next() as u8;
        }
        bytes.truncate(r.below(bytes.len() + 1));
        let _ = music_core::pages::read(&bytes);
    }
    assert_eq!(music_core::pages::read("[".repeat(200_000).as_bytes()), None, "endless nesting is refused");
}
