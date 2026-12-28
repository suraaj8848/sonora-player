//! Reads the pages YouTube Music sends (search, home, artist, album, podcast, playlist, radio).
//!
//! One answer can be 3 MB of nested JSON for a screen that shows a few dozen lines. It is unpacked here, outside the
//! memory of the Java machine, and only the few kilobytes the screens need are handed over.
use serde_json::{Map, Value, json};

type Obj = Map<String, Value>;

const CHEVRON: &str = " • ";

/// Turns an answer into the short form described in `Music.kt`. `None` if it is not JSON.
pub fn read(input: &[u8]) -> Option<String> {
    let root: Value = serde_json::from_slice(input).ok()?;
    let mut page = Page::default();
    if let Some(head) = HEADS.iter().find_map(|k| find(&root, k)) {
        page.header(head);
    }
    page.walk(&root);
    page.fill_in();
    let visitor = root.pointer("/responseContext/visitorData").and_then(Value::as_str);
    Some(
        json!({
            "title": page.title, "sub": page.sub, "about": page.about, "art": page.art, "round": page.round,
            "chips": page.chips, "shelves": page.shelves.into_iter().filter(|s| !s.tiles.is_empty()).map(Shelf::json).collect::<Vec<_>>(),
            "next": page.next, "after": page.after, "visitor": visitor,
        })
        .to_string(),
    )
}

const HEADS: [&str; 4] = [
    "musicResponsiveHeaderRenderer",
    "musicImmersiveHeaderRenderer",
    "musicVisualHeaderRenderer",
    "musicDetailHeaderRenderer",
];

#[derive(Default)]
struct Page {
    title: String,
    sub: String,
    about: String,
    by: String,
    art: Option<String>,
    round: bool,
    chips: Vec<Value>,
    shelves: Vec<Shelf>,
    /// Continues the list of songs.
    next: Option<String>,
    /// Continues with more shelves.
    after: Option<String>,
}

#[derive(Default)]
struct Shelf {
    title: String,
    kind: &'static str,
    more: Value,
    tiles: Vec<Tile>,
}

#[derive(Default)]
struct Tile {
    title: String,
    sub: String,
    by: String,
    art: Option<String>,
    round: bool,
    video: Option<String>,
    page: Value,
    ms: u64,
}

impl Shelf {
    fn json(self) -> Value {
        let tiles: Vec<Value> = self.tiles.into_iter().map(Tile::json).collect();
        json!({"title": self.title, "kind": self.kind, "more": self.more, "tiles": tiles})
    }
}

impl Tile {
    fn json(self) -> Value {
        json!({"t": self.title, "s": self.sub, "by": self.by, "a": self.art, "r": self.round, "v": self.video, "p": self.page, "ms": self.ms})
    }
}

/// The first object stored under `key`, at any depth.
fn find<'a>(v: &'a Value, key: &str) -> Option<&'a Value> {
    match v {
        Value::Object(o) => o.get(key).or_else(|| o.values().find_map(|x| find(x, key))),
        Value::Array(a) => a.iter().find_map(|x| find(x, key)),
        _ => None,
    }
}

fn runs(v: Option<&Value>) -> &[Value] {
    v.and_then(|t| t.get("runs")).and_then(Value::as_array).map_or(&[], Vec::as_slice)
}

fn text(v: Option<&Value>) -> String {
    let joined: String = runs(v).iter().filter_map(|r| r["text"].as_str()).collect();
    if joined.is_empty() {
        v.and_then(|t| t["simpleText"].as_str()).unwrap_or_default().trim().into()
    } else {
        joined.trim().into()
    }
}

/// Joins the parts that say something.
fn line<I: IntoIterator<Item = String>>(parts: I) -> String {
    parts
        .into_iter()
        .map(|p| p.trim().trim_matches('•').trim().to_owned())
        .filter(|p| !p.is_empty())
        .collect::<Vec<_>>()
        .join(CHEVRON)
}

/// A page to open, as `[id, params]`, or null.
fn target(endpoint: &Value) -> Value {
    let b = &endpoint["browseEndpoint"];
    if let Some(id) = b["browseId"].as_str() {
        return json!([id, b["params"].as_str()]);
    }
    let list = &endpoint["watchPlaylistEndpoint"]["playlistId"];
    list.as_str()
        .or_else(|| endpoint["watchEndpoint"]["playlistId"].as_str())
        .map_or(Value::Null, |l| json!([format!("VL{l}"), null]))
}

fn is_person(run: &Value) -> bool {
    let kind = run
        .pointer("/navigationEndpoint/browseEndpoint/browseEndpointContextSupportedConfigs/browseEndpointContextMusicConfig/pageType");
    kind.and_then(Value::as_str)
        .is_some_and(|k| k.contains("ARTIST") || k.contains("USER_CHANNEL") || k.contains("PODCAST_SHOW"))
}

/// A picture about 400 points wide: sharp on a phone, small on mobile data.
fn picture(v: &Value) -> Option<String> {
    let all = find(v, "thumbnails")?.as_array()?;
    let wide = |t: &&Value| t["width"].as_u64().unwrap_or(0);
    let best =
        all.iter().filter(|t| wide(t) >= 200).min_by_key(wide).or_else(|| all.iter().max_by_key(wide))?;
    let url = best["url"].as_str()?;
    let url = if url.starts_with("//") { format!("https:{url}") } else { url.to_owned() };
    if !url.starts_with("https://") {
        return None;
    }
    // Album covers come in any size that is asked for.
    if url.contains("googleusercontent.com/")
        && let Some((base, _)) = url.rsplit_once("=w")
    {
        return Some(format!("{base}=w400-h400-l90-rj"));
    }
    Some(url)
}

fn is_round(v: &Value) -> bool {
    find(v, "thumbnailCrop").and_then(Value::as_str) == Some("MUSIC_THUMBNAIL_CROP_CIRCLE")
}

/// "4:32", "1:02:03" or "1 hr 15 min" in milliseconds.
fn duration(s: &str) -> Option<u64> {
    let s = s.trim();
    if s.contains(':') {
        let parts: Vec<u64> =
            s.split(':').map(|p| if p.len() <= 3 { p.parse().ok() } else { None }).collect::<Option<_>>()?;
        return (parts.len() <= 3).then(|| parts.iter().fold(0, |t, p| t * 60 + p) * 1000);
    }
    let words: Vec<&str> = s.split_whitespace().collect();
    if words.is_empty() || words.len() % 2 != 0 {
        return None;
    }
    let mut total = 0;
    for w in words.as_chunks::<2>().0 {
        let n = w[0].parse::<u64>().ok().filter(|n| *n < 10_000)?;
        total += n * match w[1].trim_end_matches(',') {
            "hr" | "hrs" | "hour" | "hours" => 3600,
            "min" | "mins" | "minute" | "minutes" => 60,
            "sec" | "secs" | "second" | "seconds" => 1,
            _ => return None,
        };
    }
    Some(total * 1000)
}

fn video_id(v: &Value) -> Option<String> {
    v.as_str()
        .filter(|s| s.len() == 11 && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_'))
        .map(Into::into)
}

/// Words in a description that name the kind of thing, not who made it.
fn is_label(s: &str) -> bool {
    let kinds =
        ["Song", "Video", "Episode", "Single", "EP", "Album", "Podcast", "Playlist", "Artist", "Profile"];
    let counts = ["views", "plays", "view", "play", "ago", "songs", "subscribers"];
    kinds.contains(&s) || counts.iter().any(|c| s.ends_with(&format!(" {c}"))) || duration(s).is_some()
}

fn columns<'a>(row: &'a Value, group: &str, item: &str) -> Vec<&'a Value> {
    row[group].as_array().into_iter().flatten().map(|c| &c[item]["text"]).collect()
}

/// One line or cover. `None` for anything that can be neither played nor opened.
fn tile(kind: &str, o: &Value) -> Option<Tile> {
    let mut t = Tile {
        round: is_round(o),
        art: picture(&o["thumbnail"]).or_else(|| picture(&o["thumbnailRenderer"])),
        ..Tile::default()
    };
    let mut described: Vec<&Value> = Vec::new();
    match kind {
        "musicResponsiveListItemRenderer" => {
            if o["musicItemRendererDisplayPolicy"].as_str().is_some_and(|p| p.contains("GREY_OUT")) {
                return None;
            }
            let cols = columns(o, "flexColumns", "musicResponsiveListItemFlexColumnRenderer");
            let first = *cols.first()?;
            t.title = text(Some(first));
            t.sub = line(cols[1..].iter().map(|c| text(Some(c))));
            described = cols[1..].iter().flat_map(|c| runs(Some(c))).collect();
            let fixed = columns(o, "fixedColumns", "musicResponsiveListItemFixedColumnRenderer");
            if let Some((time, ms)) =
                fixed.iter().map(|c| text(Some(c))).find_map(|s| duration(&s).map(|ms| (s, ms)))
            {
                t.ms = ms;
                t.sub = line([t.sub, time]);
            }
            t.page = target(&o["navigationEndpoint"]);
            t.video = video_id(&o["playlistItemData"]["videoId"]).or_else(|| {
                runs(Some(first))
                    .iter()
                    .find_map(|r| video_id(&r["navigationEndpoint"]["watchEndpoint"]["videoId"]))
            });
            if t.page.is_null() && t.video.is_none() {
                t.page = runs(Some(first))
                    .iter()
                    .map(|r| target(&r["navigationEndpoint"]))
                    .find(|p| !p.is_null())
                    .unwrap_or_default();
            }
        }
        "musicTwoRowItemRenderer" => {
            t.title = text(o.get("title"));
            t.sub = text(o.get("subtitle"));
            described = runs(o.get("subtitle")).iter().collect();
            t.video = video_id(&o["navigationEndpoint"]["watchEndpoint"]["videoId"]);
            t.page = target(&o["navigationEndpoint"]);
        }
        "musicMultiRowListItemRenderer" => {
            t.title = text(o.get("title"));
            let long = text(o.pointer("/playbackProgress/musicPlaybackProgressRenderer/durationText"));
            t.ms = duration(long.trim_matches([' ', '•'])).unwrap_or(0);
            t.sub = line([text(o.get("subtitle")), long]);
            t.video = video_id(&o["onTap"]["watchEndpoint"]["videoId"]);
        }
        "musicNavigationButtonRenderer" => {
            t.title = text(o.get("buttonText"));
            t.page = target(&o["clickCommand"]);
        }
        "playlistPanelVideoRenderer" => {
            t.title = text(o.get("title"));
            t.sub = text(o.get("longBylineText"));
            described = runs(o.get("longBylineText")).iter().collect();
            t.ms = duration(&text(o.get("lengthText"))).unwrap_or(0);
            t.video = video_id(&o["videoId"]);
        }
        _ => return None,
    }
    // An episode's own page holds nothing but the episode, so play it instead.
    if t.video.is_none()
        && let Some(id) = t.page[0].as_str().and_then(|p| p.strip_prefix("MPED"))
    {
        t.video = video_id(&Value::from(id));
    }
    if t.video.is_some() {
        t.page = Value::Null;
        let people: Vec<&str> =
            described.iter().filter(|r| is_person(r)).filter_map(|r| r["text"].as_str()).collect();
        t.by = people.join(", ");
        if t.by.is_empty() {
            let words = t.sub.split('•').map(str::trim);
            t.by = words
                .clone()
                .find(|w| !w.is_empty() && !is_label(w))
                .filter(|_| kind != "musicMultiRowListItemRenderer")
                .unwrap_or_default()
                .into();
        }
        if t.ms == 0 {
            t.ms = t.sub.split('•').find_map(duration).unwrap_or(0);
        }
    }
    (!t.title.is_empty() && (t.video.is_some() || !t.page.is_null())).then_some(t)
}

const TILES: [&str; 5] = [
    "musicResponsiveListItemRenderer",
    "musicTwoRowItemRenderer",
    "musicMultiRowListItemRenderer",
    "musicNavigationButtonRenderer",
    "playlistPanelVideoRenderer",
];

fn token(continuations: &Value) -> Option<String> {
    continuations
        .as_array()?
        .iter()
        // A mix calls it by another name.
        .find_map(|c| {
            ["nextContinuationData", "nextRadioContinuationData"].iter().find_map(|k| c[k]["continuation"].as_str())
        })
        .map(Into::into)
}

impl Page {
    fn header(&mut self, h: &Value) {
        self.title = text(h.get("title"));
        self.by = text(h.get("straplineTextOne"));
        let fans = text(h.get("monthlyListenerCount"));
        let fans = if fans.is_empty() {
            find(h, "subscriberCountText")
                .map(|t| text(Some(t)))
                .filter(|s| !s.is_empty())
                .map(|s| format!("{s} subscribers"))
                .unwrap_or_default()
        } else {
            fans
        };
        self.sub = line([self.by.clone(), text(h.get("subtitle")), text(h.get("secondSubtitle")), fans]);
        self.about = find(&h["description"], "description")
            .map_or_else(|| text(h.get("description")), |d| text(Some(d)));
        self.art = picture(&h["thumbnail"]).or_else(|| picture(&h["foregroundThumbnail"]));
        self.round = is_round(&h["thumbnail"]);
    }

    fn tiles(&mut self, list: &Value) -> Vec<Tile> {
        let mut out = Vec::new();
        for item in list.as_array().into_iter().flatten().filter_map(Value::as_object) {
            for (k, v) in item {
                if k == "continuationItemRenderer" {
                    self.next = find(v, "token").and_then(Value::as_str).map(Into::into);
                } else {
                    out.extend(tile(k, v));
                }
            }
        }
        out
    }

    fn walk(&mut self, v: &Value) {
        match v {
            Value::Array(a) => a.iter().for_each(|x| self.walk(x)),
            Value::Object(o) => self.object(o),
            _ => {}
        }
    }

    fn object(&mut self, o: &Obj) {
        for (k, v) in o {
            match k.as_str() {
                k if TILES.contains(&k) => {
                    // Loose results form one list, in the order they came.
                    if !self.shelves.last().is_some_and(|s| s.kind == "loose") {
                        self.shelves.push(Shelf { kind: "loose", ..Shelf::default() });
                    }
                    let found = tile(k, v);
                    self.shelves.last_mut().expect("just added").tiles.extend(found);
                }
                "musicCardShelfRenderer" => self.card(v),
                "musicShelfRenderer" | "musicPlaylistShelfRenderer" => {
                    let tiles = self.tiles(&v["contents"]);
                    self.next = token(&v["continuations"]).or(self.next.take());
                    let more = [
                        target(&v["bottomEndpoint"]),
                        runs(v.get("title"))
                            .first()
                            .map(|r| target(&r["navigationEndpoint"]))
                            .unwrap_or_default(),
                    ];
                    let more = more.into_iter().find(|m| !m.is_null()).unwrap_or_default();
                    self.shelves.push(Shelf { title: text(v.get("title")), kind: "rows", more, tiles });
                }
                "musicCarouselShelfRenderer" | "gridRenderer" => {
                    let tiles =
                        self.tiles(v.get("contents").or_else(|| v.get("items")).unwrap_or(&Value::Null));
                    let title = find(&v["header"], "title");
                    let more =
                        runs(title).first().map(|r| target(&r["navigationEndpoint"])).unwrap_or_default();
                    let buttons = v
                        .pointer("/contents/0/musicNavigationButtonRenderer")
                        .or_else(|| v.pointer("/items/0/musicNavigationButtonRenderer"));
                    let kind = if buttons.is_some() {
                        "buttons"
                    } else if k == "gridRenderer" {
                        "grid"
                    } else {
                        "cards"
                    };
                    self.shelves.push(Shelf { title: text(title), kind, more, tiles });
                }
                "chipCloudChipRenderer" => {
                    let page = target(&v["navigationEndpoint"]);
                    let name = text(v.get("text"));
                    if !page.is_null() && !name.is_empty() {
                        self.chips.push(json!([name, page[0], page[1]]));
                    }
                }
                "continuationItemRenderer" => {
                    self.next = find(v, "token").and_then(Value::as_str).map(Into::into)
                }
                "continuations" => self.after = token(v).or(self.after.take()),
                "musicShelfContinuation" | "musicPlaylistShelfContinuation" => {
                    let tiles = self.tiles(&v["contents"]);
                    self.next = token(&v["continuations"]).or(self.next.take());
                    self.shelves.push(Shelf { kind: "loose", tiles, ..Shelf::default() });
                }
                "menu" | "header" | "responseContext" | "frameworkUpdates" | "microformat" | "overlay"
                | "background" => {
                    if k == "header" {
                        self.walk(&v["chipCloudRenderer"]);
                    }
                }
                _ => self.walk(v),
            }
        }
    }

    /// The best match at the top of a search, and what comes with it.
    fn card(&mut self, v: &Value) {
        let title = runs(v.get("title")).first();
        let end = title.map_or(&Value::Null, |r| &r["navigationEndpoint"]);
        let video = video_id(&end["watchEndpoint"]["videoId"]);
        let sub = text(v.get("subtitle"));
        let mut top = Tile {
            title: text(v.get("title")),
            art: picture(&v["thumbnail"]),
            round: is_round(&v["thumbnail"]),
            page: if video.is_some() { Value::Null } else { target(end) },
            ms: sub.split('•').find_map(duration).unwrap_or(0),
            by: runs(v.get("subtitle"))
                .iter()
                .filter(|r| is_person(r))
                .filter_map(|r| r["text"].as_str())
                .collect::<Vec<_>>()
                .join(", "),
            video,
            sub,
        };
        if top.by.is_empty() {
            top.by = top
                .sub
                .split('•')
                .map(str::trim)
                .find(|w| !w.is_empty() && !is_label(w))
                .unwrap_or_default()
                .into();
        }
        let mut tiles = self.tiles(&v["contents"]);
        if top.video.is_some() || !top.page.is_null() {
            // An artist's best songs are listed without repeating the name.
            for t in tiles.iter_mut().filter(|t| t.video.is_some() && t.by.is_empty()) {
                t.by.clone_from(if top.video.is_some() { &top.by } else { &top.title });
            }
            tiles.insert(0, top);
            self.shelves.push(Shelf { kind: "top", tiles, ..Shelf::default() });
        } else {
            self.shelves.push(Shelf { kind: "rows", tiles, ..Shelf::default() });
        }
    }

    /// Songs on an album or in a podcast do not repeat its cover and maker.
    fn fill_in(&mut self) {
        let by = if self.by.is_empty() { &self.title } else { &self.by };
        for t in self
            .shelves
            .iter_mut()
            .filter(|s| s.kind != "cards")
            .flat_map(|s| &mut s.tiles)
            .filter(|t| t.video.is_some())
        {
            if t.by.is_empty() {
                t.by.clone_from(by);
            }
            if t.art.is_none() {
                t.art.clone_from(&self.art);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(text: &str, page: Option<(&str, &str)>) -> Value {
        match page {
            Some((id, kind)) => {
                json!({"text": text, "navigationEndpoint": {"browseEndpoint": {"browseId": id,
                "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": kind}}}}})
            }
            None => json!({"text": text}),
        }
    }

    fn row(cols: Vec<Vec<Value>>, rest: Value) -> Value {
        let cols: Vec<Value> = cols
            .into_iter()
            .map(|r| json!({"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": r}}}))
            .collect();
        let mut o = json!({"flexColumns": cols});
        o.as_object_mut().unwrap().extend(rest.as_object().unwrap().clone());
        json!({"musicResponsiveListItemRenderer": o})
    }

    fn parsed(v: Value) -> Value {
        serde_json::from_str(&read(v.to_string().as_bytes()).unwrap()).unwrap()
    }

    #[test]
    fn a_mixed_search_keeps_songs_playlists_episodes_and_podcasts_in_order() {
        let artist = ("UC1", "MUSIC_PAGE_TYPE_ARTIST");
        let out = parsed(json!({"contents": [
            {"itemSectionRenderer": {"contents": [row(vec![vec![run("Without Me", None)], vec![run("Song", None), run(" • ", None), run("Eminem", Some(artist))], vec![run("3.4B plays", None)]], json!({"playlistItemData": {"videoId": "tqxRidAWER8"}}))]}},
            {"itemSectionRenderer": {"contents": [row(vec![vec![run("Queens Speak", None)], vec![run("Playlist • YouTube Music • 88 songs", None)]], json!({"navigationEndpoint": {"browseEndpoint": {"browseId": "VLRD1"}}}))]}},
            {"itemSectionRenderer": {"contents": [row(vec![vec![run("Rap Radar: Dave", None)], vec![run("Episode • Dec 16, 2019 • ", None), run("RAP RADAR", Some(("MPSP1", "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE")))]], json!({"playlistItemData": {"videoId": "VN0Kkd3FOSs"}}))]}},
            {"itemSectionRenderer": {"contents": [row(vec![vec![run("Gone", None)]], json!({}))]}},
        ]}));
        let shelves = out["shelves"].as_array().unwrap();
        assert_eq!(shelves.len(), 1);
        let t = &shelves[0]["tiles"];
        assert_eq!(
            (t[0]["t"].as_str(), t[0]["by"].as_str(), t[0]["v"].as_str()),
            (Some("Without Me"), Some("Eminem"), Some("tqxRidAWER8"))
        );
        assert_eq!(
            (t[1]["t"].as_str(), t[1]["p"][0].as_str(), t[1]["v"].as_str()),
            (Some("Queens Speak"), Some("VLRD1"), None)
        );
        assert_eq!(
            (t[2]["by"].as_str(), t[2]["s"].as_str()),
            (Some("RAP RADAR"), Some("Episode • Dec 16, 2019 • RAP RADAR"))
        );
        assert_eq!(
            t.as_array().unwrap().len(),
            3,
            "a line that can be neither played nor opened is left out"
        );
    }

    #[test]
    fn album_songs_borrow_the_cover_and_the_artist() {
        let out = parsed(json!({
            "header": {"musicResponsiveHeaderRenderer": {"title": {"runs": [run("The Album", None)]}, "straplineTextOne": {"runs": [run("Someone", None)]}, "subtitle": {"runs": [run("Album • 2001", None)]},
                "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://yt3.googleusercontent.com/x=w60-h60", "width": 60}]}}}}},
            "body": {"musicShelfRenderer": {"contents": [row(vec![vec![run("One", None)], vec![]], json!({"playlistItemData": {"videoId": "aaaaaaaaaaa"}, "fixedColumns": [{"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "4:09"}]}}}]}))],
                "continuations": [{"nextContinuationData": {"continuation": "SONGS"}}]}},
            "continuations": [{"nextContinuationData": {"continuation": "SHELVES"}}],
        }));
        assert_eq!(
            (out["title"].as_str(), out["sub"].as_str()),
            (Some("The Album"), Some("Someone • Album • 2001"))
        );
        assert_eq!((out["next"].as_str(), out["after"].as_str()), (Some("SONGS"), Some("SHELVES")));
        let t = &out["shelves"][0]["tiles"][0];
        assert_eq!(
            (t["by"].as_str(), t["ms"].as_u64(), t["a"].as_str()),
            (Some("Someone"), Some(249_000), Some("https://yt3.googleusercontent.com/x=w400-h400-l90-rj"))
        );
    }

    #[test]
    fn a_mix_goes_on() {
        let song = |id: &str| {
            json!({"playlistPanelVideoRenderer": {"videoId": id, "title": {"runs": [{"text": "T"}]},
                "longBylineText": {"runs": [{"text": "A"}]}, "lengthText": {"runs": [{"text": "3:00"}]}}})
        };
        let more = json!([{"nextRadioContinuationData": {"continuation": "MORE"}}]);
        let first = parsed(json!({"contents": {"playlistPanelRenderer": {"contents": [song("aaaaaaaaaaa")], "continuations": more}}}));
        let second = parsed(json!({"continuationContents": {"playlistPanelContinuation": {"contents": [song("bbbbbbbbbbb")], "continuations": more}}}));
        for (page, id) in [(first, "aaaaaaaaaaa"), (second, "bbbbbbbbbbb")] {
            assert_eq!(page["shelves"][0]["tiles"][0]["v"], id);
            assert_eq!(page["after"], "MORE");
        }
    }

    #[test]
    fn durations() {
        for (s, want) in [
            ("4:32", Some(272_000)),
            ("1:02:03", Some(3_723_000)),
            ("1 hr 15 min", Some(4_500_000)),
            ("Nov 15", None),
            ("12M plays", None),
            ("", None),
            ("1:2:3:4", None),
            ("9999999999999999999:1", None),
        ] {
            assert_eq!(duration(s), want, "{s}");
        }
    }

    #[test]
    fn unsafe_pictures_and_ids_are_dropped() {
        let art = |u: &str| json!({"thumbnail": {"thumbnails": [{"url": u, "width": 300}]}});
        assert_eq!(picture(&art("http://x/a.jpg")), None);
        assert_eq!(picture(&art("file:///etc/passwd")), None);
        assert_eq!(picture(&art("//i.ytimg.com/a.jpg")).as_deref(), Some("https://i.ytimg.com/a.jpg"));
        assert_eq!(video_id(&json!("../../../etc")), None);
    }
}
