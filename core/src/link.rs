//! Decides what the single search box contains: a supported link or a search.

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Query {
    Empty,
    Search(String),
    YoutubeVideo {
        id: String,
        playlist: Option<String>,
    },
    YoutubePlaylist(String),
    /// A mix: a list that YouTube makes up around a song and that never ends.
    YoutubeMix {
        list: String,
        video: Option<String>,
    },
    /// An artist, album or podcast on YouTube Music.
    YoutubePage(String),
    SpotifyTrack(String),
    SpotifyAlbum(String),
    SpotifyPlaylist(String),
    UnsupportedLink(String),
}

fn valid_id(s: &str) -> bool {
    (2..=128).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// Lists that begin with RDCLAK are ordinary ones, made by YouTube Music's own people.
fn is_mix(list: &str) -> bool {
    list.starts_with("RD") && !list.starts_with("RDCLAK")
}

/// The song a mix grew from. Often its id is the end of the name of the list.
fn mix(list: String, video: Option<&str>) -> Query {
    let own = ["RDAMVM", "RDMM", "RD"].iter().find_map(|p| list.strip_prefix(p).filter(|r| r.len() == 11));
    let video = video.or(own).filter(|v| v.len() == 11 && valid_id(v)).map(String::from);
    Query::YoutubeMix { list, video }
}

fn video(id: &str, playlist: Option<String>) -> Option<Query> {
    if id.len() != 11 || !valid_id(id) {
        return None;
    }
    Some(match playlist {
        Some(l) if is_mix(&l) => mix(l, Some(id)),
        playlist => Query::YoutubeVideo { id: id.into(), playlist },
    })
}

fn spotify(kind: &str, id: &str) -> Option<Query> {
    if id.len() != 22 || !id.bytes().all(|b| b.is_ascii_alphanumeric()) {
        return None;
    }
    match kind {
        "track" => Some(Query::SpotifyTrack(id.into())),
        "album" => Some(Query::SpotifyAlbum(id.into())),
        "playlist" => Some(Query::SpotifyPlaylist(id.into())),
        _ => None,
    }
}

pub fn parse(input: &str) -> Query {
    let text = input.trim();
    if text.is_empty() {
        return Query::Empty;
    }
    if let Some((kind, id)) = text.strip_prefix("spotify:").and_then(|r| r.split_once(':')) {
        return spotify(kind, id).unwrap_or_else(|| Query::UnsupportedLink(text.into()));
    }
    let lower = text.to_ascii_lowercase();
    let scheme = ["https://", "http://"].into_iter().find(|s| lower.starts_with(s));
    let rest = &text[scheme.map_or(0, str::len)..];
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let host = rest[..end].to_ascii_lowercase();
    let is_youtube =
        matches!(host.as_str(), "youtube.com" | "www.youtube.com" | "m.youtube.com" | "music.youtube.com");
    let known = is_youtube || matches!(host.as_str(), "youtu.be" | "open.spotify.com");
    if !known {
        let is_link = scheme.is_some() && !text.contains(char::is_whitespace);
        return if is_link { Query::UnsupportedLink(text.into()) } else { Query::Search(text.into()) };
    }

    let tail = rest[end..].split('#').next().unwrap_or("");
    let (path, params) = tail.split_once('?').unwrap_or((tail, ""));
    let param = |key: &str| {
        params.split('&').filter_map(|p| p.split_once('=')).find(|(k, _)| *k == key).map(|(_, v)| v)
    };
    let list = param("list").filter(|l| valid_id(l)).map(String::from);
    let mut parts: Vec<&str> = path.split('/').filter(|p| !p.is_empty()).collect();
    if parts.first().is_some_and(|p| p.starts_with("intl-")) {
        parts.remove(0);
    }

    let found = if is_youtube {
        match parts.as_slice() {
            ["watch"] => param("v").and_then(|v| video(v, list)),
            ["playlist"] => list.map(|l| if is_mix(&l) { mix(l, None) } else { Query::YoutubePlaylist(l) }),
            ["channel" | "browse", id, ..] => {
                (["UC", "MPREb_", "MPSP", "VL"].iter().any(|p| id.starts_with(p)) && valid_id(id))
                    .then(|| Query::YoutubePage((*id).into()))
            }
            ["shorts" | "live" | "embed", id, ..] => video(id, list),
            _ => None,
        }
    } else if host == "youtu.be" {
        parts.first().and_then(|id| video(id, list))
    } else {
        match parts.as_slice() {
            [kind, id, ..] => spotify(kind, id),
            _ => None,
        }
    };
    found.unwrap_or_else(|| Query::UnsupportedLink(text.into()))
}

#[cfg(test)]
mod tests {
    use super::*;

    const V: &str = "dQw4w9WgXcQ";
    const S: &str = "37i9dQZF1DXcBWIGoYBM5M";

    #[test]
    fn youtube_links() {
        let v = Query::YoutubeVideo { id: V.into(), playlist: None };
        for u in [
            format!("https://www.youtube.com/watch?v={V}"),
            format!("  music.youtube.com/watch?v={V}&si=abc "),
            format!("HTTPS://YouTu.be/{V}?t=10"),
            format!("https://m.youtube.com/shorts/{V}#x"),
        ] {
            assert_eq!(parse(&u), v, "{u}");
        }
        let with_list = Query::YoutubeVideo { id: V.into(), playlist: Some("PL123".into()) };
        assert_eq!(parse(&format!("https://youtube.com/watch?list=PL123&v={V}")), with_list);
        let list = Query::YoutubePlaylist("PL123".into());
        assert_eq!(parse("https://music.youtube.com/playlist?list=PL123"), list);
        let artist = "UCedvOgsKFzcK3hA5taf3KoQ";
        assert_eq!(
            parse(&format!("https://music.youtube.com/channel/{artist}?si=x")),
            Query::YoutubePage(artist.into())
        );
        let odd = "https://music.youtube.com/browse/FEmusic_library";
        assert_eq!(parse(odd), Query::UnsupportedLink(odd.into()));
    }

    #[test]
    fn mixes_are_not_playlists() {
        let mix = |list: &str, video: Option<&str>| Query::YoutubeMix { list: list.into(), video: video.map(Into::into) };
        let own = format!("RD{V}");
        for u in [
            format!("https://www.youtube.com/watch?v={V}&list={own}&start_radio=1"),
            format!("https://youtu.be/{V}?list={own}"),
            format!("https://www.youtube.com/playlist?list={own}"),
        ] {
            assert_eq!(parse(&u), mix(&own, Some(V)), "{u}");
        }
        let radio = format!("RDAMVM{V}");
        assert_eq!(parse(&format!("https://music.youtube.com/playlist?list={radio}")), mix(&radio, Some(V)));
        assert_eq!(parse(&format!("https://music.youtube.com/watch?v={V}&list=RDMM")), mix("RDMM", Some(V)));
        assert_eq!(parse("https://music.youtube.com/playlist?list=RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY"), mix("RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY", None));
        let made = "RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs";
        assert_eq!(
            parse(&format!("https://music.youtube.com/playlist?list={made}")),
            Query::YoutubePlaylist(made.into())
        );
    }

    #[test]
    fn spotify_links() {
        let want = Query::SpotifyPlaylist(S.into());
        assert_eq!(parse(&format!("https://open.spotify.com/playlist/{S}?si=x")), want);
        assert_eq!(parse(&format!("https://open.spotify.com/intl-de/playlist/{S}")), want);
        assert_eq!(parse(&format!("spotify:playlist:{S}")), want);
    }

    #[test]
    fn plain_text_is_a_search() {
        for q in ["blinding lights", "AC/DC", "what is youtube.com?", "日本語 の歌"] {
            assert_eq!(parse(q), Query::Search(q.into()));
        }
        assert_eq!(parse("  "), Query::Empty);
    }

    #[test]
    fn lookalike_and_broken_links_are_rejected() {
        for u in [
            "https://youtube.com.evil.example/watch?v=dQw4w9WgXcQ",
            "https://youtube.com@evil.example/watch?v=dQw4w9WgXcQ",
            "https://youtube.com/watch?v=../../etc",
            "https://open.spotify.com/playlist/short",
        ] {
            assert_eq!(parse(u), Query::UnsupportedLink(u.into()));
        }
    }
}
