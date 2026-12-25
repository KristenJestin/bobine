//! A fake Jellyfin server for the tests, on a local port: it answers the routes Bobine uses with
//! the fixtures beside this file (written from the API description, every name in them invented)
//! and keeps every request it gets.

use serde_json::{Value, json};
use std::io::{Read, Write};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use tiny_http::{Header, Response, Server};

/// A letter beyond `f`: no device id, which is hex, can hold it by chance.
pub const USER: &str = "zoe";
pub const PASSWORD: &str = "correct horse battery staple";
pub const USER_ID: &str = "0f1e2d3c4b5a69788796a5b4c3d2e1f0";
/// A second user of the same server, with the same password: another account.
pub const OTHER_USER: &str = "noor";
pub const OTHER_USER_ID: &str = "7a6b5c4d3e2f10f0e1d2c3b4a5968778";
pub const SERVER_ID: &str = "a1b2c3d4e5f60718293a4b5c6d7e8f90";
pub const TOKEN: &str = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10";
pub const FILMS_LIBRARY: &str = "11111111111111111111111111111111";
pub const FILM: &str = "f0000000000000000000000000000001";
pub const SOURCE: &str = "5a000000000000000000000000000001";
pub const PLAY_SESSION: &str = "9c0ffee09c0ffee09c0ffee09c0ffee0";
/// The play session of a playback the server converts.
pub const TRANSCODE_SESSION: &str = "7e57c0de7e57c0de7e57c0de7e57c0de";
pub const IMAGE: &[u8] = b"\x89PNG fake image";
/// What a trickplay tile answers: a JPEG's first bytes, then nothing a decoder reads.
pub const TILE: &[u8] = b"\xff\xd8\xff fake tile";
pub const LETTERS_LIBRARY: &str = "33333333333333333333333333333333";
pub const SERIES_LIBRARY: &str = "22222222222222222222222222222222";
pub const SERIES: &str = "50000000000000000000000000000001";
pub const SEASON: &str = "5e000000000000000000000000000002";
pub const EPISODE: &str = "e0000000000000000000000000000021";
/// The season after `EPISODE`'s, when `State::later_season`.
pub const LATER_SEASON: &str = "5e000000000000000000000000000003";
/// Its first episode.
pub const LATER_SEASON_EPISODE: &str = "e0000000000000000000000000000031";
/// The third episode of `SEASON`, not aired yet, when `State::unaired`.
pub const UNAIRED: &str = "e0000000000000000000000000000023";
/// The playlist that holds titles; the others hold none, or music.
pub const PLAYLIST: &str = "p0000000000000000000000000000001";
/// The id the server gives the playlist it makes.
pub const NEW_PLAYLIST: &str = "p0000000000000000000000000000009";
/// The trailer file the server holds for the film and for the series.
pub const TRAILER: &str = "7a000000000000000000000000000001";
/// The version of that file: not its id, as it is on a real server for some files.
pub const TRAILER_SOURCE: &str = "7b000000000000000000000000000001";
/// A trailer hosted elsewhere.
pub const REMOTE_TRAILER: &str = "https://www.youtube.com/watch?v=aBcDeFgHiJk";
/// The file of the film's first version, as `/Items/{SOURCE}/Download` serves it.
pub const MEDIA: &[u8] = b"\x1aE\xdf\xa3 the quiet harbour, every byte of it, from first to last";
/// What the server's HTTP answers mark that file with.
pub const MEDIA_ETAG: &str = "\"1d9c3a2b7e4f\"";
/// The same version's file once replaced on the server, and its mark.
pub const CHANGED_MEDIA: &[u8] =
    b"\x1aE\xdf\xa3 the quiet harbour, remastered, and longer than it was before";
pub const CHANGED_MEDIA_ETAG: &str = "\"2e0d4b3c8f50\"";
/// What the version says of its file: what changes when the file does.
pub const MEDIA_VERSION: &str = "c0ffee0000000000000000000000beef";
/// What an external subtitle file answers.
pub const SUBTITLE: &[u8] = b"1\n00:00:01,000 --> 00:00:02,000\nAhoy.\n";
pub const OTHER_REMOTE_TRAILER: &str = "https://www.youtube.com/watch?v=zYxWvUtSrQp";

fn fixture(name: &str) -> Value {
    let text = match name {
        "system_info_public" => include_str!("fixtures/system_info_public.json"),
        "authenticate_by_name" => include_str!("fixtures/authenticate_by_name.json"),
        "user_views" => include_str!("fixtures/user_views.json"),
        "films" => include_str!("fixtures/films.json"),
        "letters" => include_str!("fixtures/letters.json"),
        "film_detail" => include_str!("fixtures/film_detail.json"),
        "boxsets" => include_str!("fixtures/boxsets.json"),
        "favourites" => include_str!("fixtures/favourites.json"),
        "boxset_sea_stories" => include_str!("fixtures/boxset_sea_stories.json"),
        "boxset_lone_wolves" => include_str!("fixtures/boxset_lone_wolves.json"),
        "boxset_harbour_trilogy" => include_str!("fixtures/boxset_harbour_trilogy.json"),
        "boxset_tide_tales" => include_str!("fixtures/boxset_tide_tales.json"),
        "boxset_night_shelf" => include_str!("fixtures/boxset_night_shelf.json"),
        "boxset_reel_odds" => include_str!("fixtures/boxset_reel_odds.json"),
        "boxset_quiet_rooms" => include_str!("fixtures/boxset_quiet_rooms.json"),
        "boxset_quiet_rooms_early" => include_str!("fixtures/boxset_quiet_rooms_early.json"),
        "similar" => include_str!("fixtures/similar.json"),
        "resume" => include_str!("fixtures/resume.json"),
        "search_series" => include_str!("fixtures/search_series.json"),
        "persons" => include_str!("fixtures/persons.json"),
        "person_titles" => include_str!("fixtures/person_titles.json"),
        "person_episodes" => include_str!("fixtures/person_episodes.json"),
        "playback_info" => include_str!("fixtures/playback_info.json"),
        "series" => include_str!("fixtures/series.json"),
        "latest_series" => include_str!("fixtures/latest_series.json"),
        "new_episodes" => include_str!("fixtures/new_episodes.json"),
        "series_detail" => include_str!("fixtures/series_detail.json"),
        "series_similar" => include_str!("fixtures/series_similar.json"),
        "seasons" => include_str!("fixtures/seasons.json"),
        "episodes" => include_str!("fixtures/episodes.json"),
        "next_up" => include_str!("fixtures/next_up.json"),
        "next_up_across" => include_str!("fixtures/next_up_across.json"),
        "featured" => include_str!("fixtures/featured.json"),
        "media_segments" => include_str!("fixtures/media_segments.json"),
        "tmdb_index" => include_str!("fixtures/tmdb_index.json"),
        "playlists" => include_str!("fixtures/playlists.json"),
        "playlist_items" => include_str!("fixtures/playlist_items.json"),
        "played_items" => include_str!("fixtures/played_items.json"),
        "watched_titles" => include_str!("fixtures/watched_titles.json"),
        _ => panic!("no fixture {name}"),
    };
    serde_json::from_str(text).unwrap()
}

/// A request as the fake server got it.
#[derive(Debug, Clone)]
pub struct Seen {
    pub method: String,
    pub path: String,
    pub query: Vec<(String, String)>,
    pub authorization: Option<String>,
    pub range: Option<String>,
    pub if_range: Option<String>,
    pub accept_encoding: Option<String>,
    pub body: String,
}

impl Seen {
    pub fn param(&self, key: &str) -> Option<&str> {
        self.query
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case(key))
            .map(|(_, v)| v.as_str())
    }

    pub fn json(&self) -> Value {
        serde_json::from_str(&self.body).unwrap()
    }
}

#[derive(Default)]
pub struct State {
    pub seen: Vec<Seen>,
    /// Answers every route like a web server that is not Jellyfin.
    pub not_jellyfin: bool,
    /// The token was revoked: every authenticated route answers 401.
    pub revoked: bool,
    /// The user may not see what is asked (parental control, access schedule): every
    /// authenticated route answers 403.
    pub forbidden: bool,
    /// Routes that answer a status of their own, whatever the request: (path, status).
    pub broken: Vec<(String, u16)>,
    /// The films of this collection cannot be listed: asking for them answers 500.
    pub broken_parent: Option<String>,
    /// The account is disabled: the login answers 403.
    pub account_disabled: bool,
    /// How long an image takes to be answered (a server converting a person's photo).
    pub image_delay: std::time::Duration,
    /// The server made no trickplay images: its items carry no `Trickplay`.
    pub no_trickplay: bool,
    /// Every episode of every series is watched: Next Up has nothing.
    pub all_watched: bool,
    /// The episodes the server has not added yet: the list of new episodes leaves them out.
    pub not_added_yet: Vec<String>,
    /// The films, series and episodes the user put in their list: the film and the series of the
    /// pages start out of it.
    pub favourites: Vec<String>,
    /// How many search requests are held until they have all arrived (0: none held), to tell
    /// requests sent at the same time from requests sent one after another.
    pub search_gate: usize,
    /// Search requests arrived at the gate so far.
    gate_arrivals: usize,
    /// For each held search request, whether all the others had arrived when it was let go.
    pub gate_met: Vec<bool>,
    /// The film's version cannot be played as it is: the server only offers to convert it.
    pub transcode_only: bool,
    /// The server converts nothing: no transcoding address in its answer.
    pub no_transcoding: bool,
    /// The extracted subtitle comes from another host, as an absolute address.
    pub absolute_delivery: bool,
    /// The film's version is not a file on the server's disks: its `Protocol` and `IsRemote`, as
    /// Jellyfin gives a `.strm` that names an address.
    pub source_origin: Option<(&'static str, bool)>,
    /// The conversion's address is an absolute one, on another host.
    pub transcoding_elsewhere: bool,
    /// The entries put in the playlist that holds titles so far: a series goes in as its
    /// episodes, as Jellyfin 10.9 and later do.
    pub playlist_added: usize,
    /// The entries the playlist made last holds.
    pub playlist_made: usize,
    /// The film and the series have a trailer file of their own.
    pub local_trailer: bool,
    /// The trailers hosted elsewhere that the film and the series list, in order.
    pub remote_trailers: Vec<String>,
    /// The rows the Playback Reporting plugin answers a query with, every user's, whatever the
    /// query: `DateCreated, UserId, ItemId, ItemType, ItemName, PlayDuration`. None: the plugin
    /// is not installed, its routes answer 404.
    pub reporting: Option<Vec<[&'static str; 6]>>,
    /// How many seconds each row of `reporting` is ahead of UTC, as its query's `ServerOffset`
    /// cell says (`"7200.0000001"`; an empty text is a row the server could not date). None:
    /// the column is missing from its answer.
    pub reporting_offsets: Option<Vec<&'static str>>,
    /// The user has played nothing.
    pub nothing_played: bool,
    /// A request for episodes by id that names this one answers 500.
    pub broken_episode: Option<&'static str>,
    /// Episodes the library holds beside `EPISODE`, with their series: (episode, series).
    pub episodes: Vec<(&'static str, &'static str)>,
    /// The film's file was replaced on the server since it was first fetched.
    pub media_changed: bool,
    /// The user's policy refuses downloads: no item can be downloaded, and the file route
    /// answers 403.
    pub downloads_refused: bool,
    /// The film and the episode cannot be downloaded, though the user may download.
    pub not_downloadable: bool,
    /// A proxy in front of the server drops `If-Range`: a ranged request is answered 206 from
    /// the byte asked, whatever the file has become.
    pub ignore_if_range: bool,
    /// The file's answer stops after half of its bytes: a whole answer from a proxy that cut
    /// a range short (its `Content-Range` still names the whole file), or, to a request for all
    /// of it, one that promises every byte and closes the connection after half of them.
    pub cut_body: bool,
    /// The file's answer sends half of its bytes, then nothing for `STALL`.
    pub stall_body: bool,
    /// Every answer waits this long: a server that takes the connection and does not answer,
    /// as one reached through a network that swallows its packets.
    pub stall_answers: std::time::Duration,
    /// The most answers held by `stall_answers` at the same moment: requests sent together.
    pub most_at_once: usize,
    /// The answers held by `stall_answers` now.
    at_once: usize,
    /// The user's data of the film as the server holds it, as its JSON; the last one written
    /// replaces it. None: never played.
    pub user_data: Option<Value>,
    /// The `Date` every answer carries, instead of the time it is sent.
    pub date: Option<String>,
    /// The series has a third season, `LATER_SEASON`, whose first episode is
    /// `LATER_SEASON_EPISODE`, and `EPISODE` is the last of its own.
    pub later_season: bool,
    /// `EPISODE` and the episode after it are each kept in the versions these name, in order:
    /// a version `(name, width, height)`. Empty: as the fixture has them.
    pub episode_versions: Vec<(&'static str, u32, u32)>,
    /// Paths a proxy in front of the server moved: a request for the first, any method, with or
    /// without the token, answers a redirect to the second.
    pub moved: Vec<(String, String)>,
    /// Paths a single sign-on proxy guards: a request for the first without the token answers a
    /// redirect to the second, its login page; one with it goes through to the server.
    pub guarded: Vec<(String, String)>,
    /// How long a `HEAD` waits for its answer, as a server that does not answer them.
    pub stall_heads: std::time::Duration,
    /// The display preferences written, each record whole by its id and its client: `(id,
    /// client, record)`, the last write of each replacing the one before.
    pub display_preferences: Vec<(String, String, Value)>,
    /// What `/Shows/Upcoming` lists for the series, as written: the episodes it dates from the
    /// day before on, held or not.
    pub upcoming: Vec<Value>,
    /// `SEASON` holds a third episode not aired yet, `UNAIRED`: an entry without a file, as a
    /// metadata plugin makes them. `/Shows/{id}/Episodes` lists it only to a user who shows
    /// missing episodes, never with `IsMissing=false`; Next Up and the seasons' counts leave it
    /// out, as Jellyfin's do (they ask `IsVirtualItem = false`).
    pub unaired: bool,
    /// The series' details carry no TMDb id.
    pub no_tmdb: bool,
}

/// Where a client's display preferences are read and written.
const DISPLAY_PREFERENCES: &str = "/DisplayPreferences/";

/// The display preferences record of `id` for `client`: the last one written, else the one the
/// server makes the first time it is asked, with the keys it always adds.
fn display_preferences(state: &State, id: &str, client: &str) -> Value {
    let written = state
        .display_preferences
        .iter()
        .find(|(i, c, _)| i == id && c == client);
    match written {
        Some((_, _, record)) => record.clone(),
        None => json!({
            "Id": id,
            "SortBy": "SortName",
            "RememberIndexing": false,
            "PrimaryImageHeight": 0,
            "PrimaryImageWidth": 0,
            "CustomPrefs": {
                "chromecastVersion": "stable",
                "skipForwardLength": "30000",
                "skipBackLength": "10000",
                "enableNextVideoInfoOverlay": "False",
                "tvhome": null,
                "dashboardTheme": null,
            },
            "ScrollDirection": "Horizontal",
            "ShowBackdrop": true,
            "RememberSorting": false,
            "SortOrder": "Ascending",
            "ShowSidebar": false,
            "Client": client,
        }),
    }
}

/// How long a stalled body sends nothing.
const STALL: std::time::Duration = std::time::Duration::from_secs(2);

/// How many episodes the series of the pages puts in a playlist.
pub const SERIES_EPISODES: usize = 3;

/// How long a held search request waits for the others before it is let go anyway.
const GATE_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(2);

/// A person with more titles than one page holds.
pub const PERSON_WITH_MANY_TITLES: &str = "9e000000000000000000000000000004";
/// A person with more titles than the program ever asks for.
pub const PERSON_WITH_ENDLESS_TITLES: &str = "9e000000000000000000000000000005";
/// A person seen only in episodes.
pub const PERSON_IN_EPISODES: &str = "9e000000000000000000000000000002";

pub struct FakeServer {
    pub url: String,
    pub state: Arc<Mutex<State>>,
    server: Arc<Server>,
    thread: Option<JoinHandle<()>>,
}

impl Drop for FakeServer {
    fn drop(&mut self) {
        self.server.unblock();
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

fn decode(value: &str) -> String {
    let bytes = value.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'+' => out.push(b' '),
            b'%' if i + 2 < bytes.len() => {
                out.push(u8::from_str_radix(&value[i + 1..i + 3], 16).unwrap());
                i += 2;
            }
            b => out.push(b),
        }
        i += 1;
    }
    String::from_utf8(out).unwrap()
}

fn split(url: &str) -> (String, Vec<(String, String)>) {
    let (path, query) = url.split_once('?').unwrap_or((url, ""));
    let query = query
        .split('&')
        .filter(|p| !p.is_empty())
        .map(|p| {
            let (k, v) = p.split_once('=').unwrap_or((p, ""));
            (decode(k), decode(v))
        })
        .collect();
    (path.to_string(), query)
}

enum Answer {
    Json(u16, Value),
    Bytes(Vec<u8>),
    Empty(u16),
    /// A file as ASP.NET serves it with ranges: its status, its headers, its bytes.
    File(u16, Vec<(&'static str, String)>, Vec<u8>),
    /// The file is somewhere else: another address, which answers the same request.
    Redirect(String),
}

/// The file's answer, cut or stalled when the state says so. The server's own writer cannot
/// send fewer bytes than it promised and then close, so the file moves to a listener that does:
/// it promises all the bytes, sends half of them, then closes, or, when `stall_body`, sends
/// nothing for `STALL` first. A cut range is the exception: a short answer that is whole in
/// itself.
fn interrupted(state: &State, answer: Answer) -> Answer {
    let Answer::File(code, headers, bytes) = answer else {
        return answer;
    };
    if !state.cut_body && !state.stall_body {
        return Answer::File(code, headers, bytes);
    }
    if code == 206 && !state.stall_body {
        let half = bytes.len() / 2;
        return Answer::File(code, headers, bytes[..half].to_vec());
    }
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port();
    let stall = state.stall_body;
    std::thread::spawn(move || {
        let Ok((mut stream, _)) = listener.accept() else {
            return;
        };
        let mut asked = Vec::new();
        let mut chunk = [0; 1024];
        while !asked.ends_with(b"\r\n\r\n") {
            match stream.read(&mut chunk) {
                Ok(0) | Err(_) => return,
                Ok(n) => asked.extend_from_slice(&chunk[..n]),
            }
        }
        let mut head = format!(
            "HTTP/1.1 {code} Partial\r\nContent-Length: {}\r\n",
            bytes.len()
        );
        for (name, value) in headers {
            head.push_str(&format!("{name}: {value}\r\n"));
        }
        head.push_str("\r\n");
        let _ = stream.write_all(head.as_bytes());
        let _ = stream.write_all(&bytes[..bytes.len() / 2]);
        let _ = stream.flush();
        if stall {
            std::thread::sleep(STALL);
        }
    });
    Answer::Redirect(format!("http://127.0.0.1:{port}/file"))
}

/// An item as the server shows it: whether it can be downloaded, and its first version's file
/// size and mark.
fn downloadable(state: &State, mut item: Value) -> Value {
    item["CanDownload"] = json!(!state.downloads_refused && !state.not_downloadable);
    if let Some(first) = item
        .get_mut("MediaSources")
        .and_then(|sources| sources.get_mut(0))
    {
        first["Size"] = json!(media(state).0.len());
        first["ETag"] = json!(MEDIA_VERSION);
    }
    item
}

/// The film's file and its HTTP mark.
fn media(state: &State) -> (&'static [u8], &'static str) {
    if state.media_changed {
        (CHANGED_MEDIA, CHANGED_MEDIA_ETAG)
    } else {
        (MEDIA, MEDIA_ETAG)
    }
}

/// A file answered as `PhysicalFile(…, enableRangeProcessing: true)` does: from the byte a
/// `Range: bytes=N-` asks, unless an `If-Range` no longer matches the file, then all of it.
fn ranged(state: &State, seen: &Seen, bytes: &[u8], etag: &str) -> Answer {
    let headers = vec![
        ("ETag", etag.to_string()),
        ("Accept-Ranges", "bytes".to_string()),
    ];
    let from = seen
        .range
        .as_deref()
        .and_then(|r| r.strip_prefix("bytes="))
        .and_then(|r| r.strip_suffix('-'))
        .map(|n| n.parse::<usize>().unwrap());
    let still = state.ignore_if_range || seen.if_range.as_deref().is_none_or(|v| v == etag);
    match from {
        // Past the end, as ASP.NET answers a range that starts after the last byte.
        Some(from) if still && from >= bytes.len() => Answer::File(
            416,
            vec![("Content-Range", format!("bytes */{}", bytes.len()))],
            Vec::new(),
        ),
        Some(from) if still => {
            let mut headers = headers;
            headers.push((
                "Content-Range",
                format!("bytes {from}-{}/{}", bytes.len() - 1, bytes.len()),
            ));
            Answer::File(206, headers, bytes[from..].to_vec())
        }
        _ => Answer::File(200, headers, bytes.to_vec()),
    }
}

/// What an item is ordered by for one `SortBy` field: nothing sorts before everything.
fn sort_key(item: &Value, field: &str) -> (bool, f64, String) {
    match &item[field] {
        Value::Null => (false, 0., String::new()),
        Value::Number(n) => (true, n.as_f64().unwrap(), String::new()),
        Value::String(text) => (true, 0., text.clone()),
        other => (true, 0., other.to_string()),
    }
}

/// Whether the item passes the filters of the request, as Jellyfin reads them.
fn passes(item: &Value, seen: &Seen) -> bool {
    let genres = seen
        .param("Genres")
        .map(|g| g.split('|').collect::<Vec<_>>());
    if let Some(wanted) = genres
        && !item["Genres"]
            .as_array()
            .is_some_and(|have| have.iter().any(|g| wanted.iter().any(|w| g == w)))
    {
        return false;
    }
    if let Some(years) = seen.param("Years")
        && !years
            .split(',')
            .any(|y| item["ProductionYear"].as_i64() == y.parse().ok())
    {
        return false;
    }
    if seen.param("IsPlayed") == Some("false") && item["UserData"]["Played"] == true {
        return false;
    }
    if let Some(before) = seen.param("NameLessThan")
        // The raw strings: SortName is stored lowercase and accents stay, so "éclipse" sorts
        // after "z", and a letter sent in uppercase sorts before every title.
        && item["SortName"].as_str().unwrap() >= before
    {
        return false;
    }
    true
}

/// The films (or series) of the library that pass the filters, in the order asked, one page.
/// `Limit=0` means no limit, as on Jellyfin.
fn films(seen: &Seen, fixture_name: &str) -> Value {
    let mut films = fixture(fixture_name).as_array().unwrap().clone();
    films.retain(|item| passes(item, seen));
    let by = seen.param("SortBy").unwrap_or("SortName");
    let fields: Vec<&str> = by.split(',').collect();
    // One order per field, the way Jellyfin reads them; a field without one goes up.
    let orders: Vec<&str> = seen.param("SortOrder").unwrap_or("").split(',').collect();
    films.sort_by(|a, b| {
        fields
            .iter()
            .enumerate()
            .fold(std::cmp::Ordering::Equal, |order, (index, field)| {
                order.then_with(|| {
                    let (ka, kb) = (sort_key(a, field), sort_key(b, field));
                    let by = ka.partial_cmp(&kb).unwrap();
                    if orders.get(index) == Some(&"Descending") {
                        by.reverse()
                    } else {
                        by
                    }
                })
            })
    });
    let total = films.len();
    let start: usize = seen.param("StartIndex").map_or(0, |s| s.parse().unwrap());
    let limit = seen
        .param("Limit")
        .map(|s| s.parse::<usize>().unwrap())
        .filter(|limit| *limit > 0)
        .unwrap_or(total);
    let page: Vec<Value> = films.into_iter().skip(start).take(limit).collect();
    json!({ "Items": page, "TotalRecordCount": total, "StartIndex": start })
}

/// The genres of a library's titles, as `/Genres` lists them.
fn genres(fixture_name: &str) -> Value {
    let mut names: Vec<String> = fixture(fixture_name)
        .as_array()
        .unwrap()
        .iter()
        .flat_map(|item| item["Genres"].as_array().unwrap().clone())
        .map(|g| g.as_str().unwrap().to_string())
        .collect();
    names.sort();
    names.dedup();
    let items: Vec<Value> = names
        .iter()
        .map(|n| json!({ "Name": n, "Id": n }))
        .collect();
    json!({ "Items": items, "TotalRecordCount": items.len() })
}

/// The years of a library's titles, as `/Items/Filters` lists them.
fn years(fixture_name: &str) -> Value {
    let mut years: Vec<i64> = fixture(fixture_name)
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|item| item["ProductionYear"].as_i64())
        .collect();
    years.sort();
    years.dedup();
    json!({ "Genres": [], "Tags": [], "OfficialRatings": [], "Years": years })
}

/// The fixture a library holds.
fn library_fixture(seen: &Seen) -> &'static str {
    match seen.param("ParentId") {
        Some(SERIES_LIBRARY) => "series",
        Some(LETTERS_LIBRARY) => "letters",
        _ => "films",
    }
}

/// The items of a fixture whose name holds the search term, at most `Limit` of them.
fn matching(fixture_name: &str, seen: &Seen) -> Value {
    let term = seen.param("SearchTerm").unwrap_or_default().to_lowercase();
    let limit: usize = seen
        .param("Limit")
        .map_or(usize::MAX, |s| s.parse().unwrap());
    let found: Vec<Value> = fixture(fixture_name)
        .as_array()
        .unwrap()
        .iter()
        .filter(|item| {
            item["Name"]
                .as_str()
                .unwrap()
                .to_lowercase()
                .contains(&term)
        })
        .take(limit)
        .cloned()
        .collect();
    json!({ "Items": found, "TotalRecordCount": found.len() })
}

/// The items of `list` of the types asked, as the server keeps only those; all when none asked.
fn of_types(mut list: Value, seen: &Seen) -> Value {
    if let Some(types) = seen.param("IncludeItemTypes") {
        let items = list["Items"].as_array_mut().unwrap();
        items.retain(|item| types.split(',').any(|t| item["Type"] == t));
        list["TotalRecordCount"] = json!(items.len());
    }
    list
}

/// The items that have an image of each type in `ImageTypes`, as the server filters them.
fn with_images(mut list: Value, seen: &Seen) -> Value {
    if let Some(types) = seen.param("ImageTypes") {
        let items = list["Items"].as_array_mut().unwrap();
        items.retain(|item| types.split(',').all(|t| item["ImageTags"].get(t).is_some()));
        list["TotalRecordCount"] = json!(items.len());
    }
    list
}

/// What a person took part in, as the server pages it: only the types asked, `Limit` of them
/// from `StartIndex`, and the total of them all.
fn person_titles(seen: &Seen) -> Value {
    let person = seen.param("PersonIds").unwrap();
    let mut items: Vec<Value> = match person {
        PERSON_WITH_MANY_TITLES => generated_films(250),
        PERSON_WITH_ENDLESS_TITLES => generated_films(2500),
        PERSON_IN_EPISODES => fixture("person_episodes").as_array().unwrap().clone(),
        _ => fixture("person_titles").as_array().unwrap().clone(),
    };
    let types = seen.param("IncludeItemTypes").unwrap_or_default();
    items.retain(|item| types.split(',').any(|t| item["Type"] == t));
    let total = items.len();
    let start: usize = seen.param("StartIndex").map_or(0, |s| s.parse().unwrap());
    let limit: usize = seen.param("Limit").map_or(total, |s| s.parse().unwrap());
    let page: Vec<Value> = items.into_iter().skip(start).take(limit).collect();
    json!({ "Items": page, "TotalRecordCount": total, "StartIndex": start })
}

/// The episodes not played, the newest added first, as the server pages them. The fixture keeps
/// a played one and one whose date cannot be read, to show what the client makes of them, and
/// one not aired yet that only "show missing episodes" lists, which `IsMissing=false` leaves out.
fn new_episodes(state: &State, seen: &Seen) -> Value {
    let items: Vec<Value> = fixture("new_episodes")
        .as_array()
        .unwrap()
        .iter()
        .filter(|item| {
            seen.param("IsMissing") != Some("false") || item["LocationType"] != "Virtual"
        })
        .filter(|item| {
            !state
                .not_added_yet
                .iter()
                .any(|id| item["Id"] == id.as_str())
        })
        .cloned()
        .collect();
    let total = items.len();
    let start: usize = seen.param("StartIndex").map_or(0, |s| s.parse().unwrap());
    let limit: usize = seen.param("Limit").map_or(total, |s| s.parse().unwrap());
    let page: Vec<Value> = items.into_iter().skip(start).take(limit).collect();
    json!({ "Items": page, "TotalRecordCount": total, "StartIndex": start })
}

fn generated_films(count: usize) -> Vec<Value> {
    (0..count)
        .map(|i| {
            json!({
                "Name": format!("Reel {i:04}"),
                "Id": format!("f1{i:030}"),
                "Type": "Movie",
                "ProductionYear": 1950 + i % 70,
            })
        })
        .collect()
}

/// An item list the last made first, when that is the order asked; one with no date last.
fn newest_first(mut list: Value, seen: &Seen) -> Value {
    if seen.param("SortBy") == Some("DateCreated") && seen.param("SortOrder") == Some("Descending")
    {
        list["Items"].as_array_mut().unwrap().sort_by(|a, b| {
            let made = |item: &Value| item["DateCreated"].as_str().unwrap_or_default().to_owned();
            made(b).cmp(&made(a))
        });
    }
    list
}

/// An item list cut to the `Limit` asked.
fn limited(mut list: Value, seen: &Seen) -> Value {
    if let Some(limit) = seen.param("Limit") {
        list["Items"]
            .as_array_mut()
            .unwrap()
            .truncate(limit.parse().unwrap());
    }
    list
}

/// An item as the server shows it to a user whose list holds `state.favourites`.
fn favourite_of(state: &State, id: &str, mut item: Value) -> Value {
    item["UserData"]["IsFavorite"] = json!(state.favourites.iter().any(|f| f == id));
    item
}

/// A list as the server shows it to a user whose list holds `state.favourites`: each item says
/// its own mark, an episode's not its series'.
fn favourites_of(state: &State, mut list: Value) -> Value {
    for item in list["Items"].as_array_mut().unwrap() {
        let id = item["Id"].as_str().unwrap_or_default().to_owned();
        *item = favourite_of(state, &id, item.take());
    }
    list
}

/// The trailers the state gives a film or a series, as the server lists them on the item.
fn trailers_of(state: &State, mut item: Value) -> Value {
    item["LocalTrailerCount"] = json!(u32::from(state.local_trailer));
    item["RemoteTrailers"] = state
        .remote_trailers
        .iter()
        .map(|url| json!({ "Url": url }))
        .collect();
    item
}

/// What `/Items/{id}/LocalTrailers` answers: a bare array of the trailer items.
fn local_trailers(state: &State) -> Value {
    if !state.local_trailer {
        return json!([]);
    }
    json!([{
        "Id": TRAILER,
        "Name": "Trailer",
        "Type": "Trailer",
        "MediaSources": [{ "Id": TRAILER_SOURCE, "Container": "mp4" }],
    }])
}

fn answer(state: &State, seen: &Seen) -> Answer {
    if state.not_jellyfin {
        return Answer::Json(404, json!({ "error": "not here" }));
    }
    let route = (seen.method.as_str(), seen.path.as_str());
    match route {
        ("GET", "/System/Info/Public") => return Answer::Json(200, fixture("system_info_public")),
        ("POST", "/Users/AuthenticateByName") => {
            if state.account_disabled {
                return Answer::Json(403, json!("User is disabled."));
            }
            let body = seen.json();
            return if body["Username"] == USER && body["Pw"] == PASSWORD {
                Answer::Json(200, fixture("authenticate_by_name"))
            } else if body["Username"] == OTHER_USER && body["Pw"] == PASSWORD {
                let mut other = fixture("authenticate_by_name");
                other["User"]["Name"] = json!(OTHER_USER);
                other["User"]["Id"] = json!(OTHER_USER_ID);
                other["SessionInfo"]["UserId"] = json!(OTHER_USER_ID);
                Answer::Json(200, other)
            } else {
                Answer::Json(401, json!("Error processing request."))
            };
        }
        _ => {}
    }
    if let Some((_, to)) = state.moved.iter().find(|(path, _)| *path == seen.path) {
        return Answer::Redirect(to.clone());
    }
    let token = format!("Token=\"{TOKEN}\"");
    let signed_in = seen
        .authorization
        .as_deref()
        .is_some_and(|a| a.starts_with("MediaBrowser ") && a.contains(&token));
    if let Some((_, to)) = state.guarded.iter().find(|(path, _)| *path == seen.path)
        && !signed_in
    {
        return Answer::Redirect(to.clone());
    }
    if !signed_in || state.revoked {
        return Answer::Empty(401);
    }
    if state.forbidden {
        return Answer::Empty(403);
    }
    if let Some((_, status)) = state.broken.iter().find(|(path, _)| *path == seen.path) {
        return Answer::Empty(*status);
    }
    if seen.path == "/Items"
        && state.broken_parent.is_some()
        && seen.param("ParentId") == state.broken_parent.as_deref()
    {
        return Answer::Empty(500);
    }
    if seen.path == "/Items"
        && state
            .broken_episode
            .is_some_and(|id| seen.param("Ids").is_some_and(|ids| ids.contains(id)))
    {
        return Answer::Empty(500);
    }
    let images = format!("/Items/{FILM}/Images/");
    match route {
        ("POST", "/Sessions/Logout") => Answer::Empty(204),
        ("GET", "/UserViews") => Answer::Json(200, fixture("user_views")),
        ("GET", "/UserItems/Resume") => {
            let mut started = favourites_of(state, fixture("resume"));
            // A list gives what an item can do only when asked.
            if seen
                .param("Fields")
                .is_some_and(|f| f.contains("CanDownload"))
            {
                for item in started["Items"].as_array_mut().unwrap() {
                    *item = downloadable(state, item.take());
                }
            }
            Answer::Json(200, started)
        }
        ("GET", "/Genres") => Answer::Json(200, genres(library_fixture(seen))),
        ("GET", "/Items/Filters") => Answer::Json(200, years(library_fixture(seen))),
        ("GET", "/Persons") => Answer::Json(200, matching("persons", seen)),
        ("POST", "/user_usage_stats/submit_custom_query") if state.reporting.is_some() => {
            let rows = state.reporting.as_ref().unwrap();
            let mut names = vec![
                "DateCreated",
                "UserId",
                "ItemId",
                "ItemType",
                "ItemName",
                "PlayDuration",
            ];
            names.extend(state.reporting_offsets.as_ref().map(|_| "ServerOffset"));
            let columns = if rows.is_empty() {
                json!([])
            } else {
                json!(names)
            };
            let results: Vec<Vec<&str>> = rows
                .iter()
                .enumerate()
                .map(|(at, row)| {
                    let offset = state.reporting_offsets.as_ref().map(|offsets| offsets[at]);
                    row.iter().copied().chain(offset).collect()
                })
                .collect();
            let message = if rows.is_empty() {
                "Query executed, no data returned.</br>Number of rows effected : 0"
            } else {
                ""
            };
            Answer::Json(
                200,
                json!({ "colums": columns, "results": results, "message": message }),
            )
        }
        ("GET", "/Items") if seen.param("Ids").is_some() => {
            let held: Vec<_> = std::iter::once((EPISODE, SERIES))
                .chain(state.episodes.iter().copied())
                .collect();
            let items: Vec<Value> = seen
                .param("Ids")
                .unwrap()
                .split(',')
                .filter_map(|id| held.iter().find(|(episode, _)| *episode == id))
                .map(|(episode, series)| {
                    json!({ "Id": episode, "Name": "An episode", "Type": "Episode", "SeriesId": series })
                })
                .collect();
            Answer::Json(
                200,
                json!({ "Items": items, "TotalRecordCount": items.len() }),
            )
        }
        ("GET", "/Items") if seen.param("IsPlayed") == Some("true") => {
            if state.nothing_played {
                Answer::Json(200, json!({ "Items": [], "TotalRecordCount": 0 }))
            } else {
                Answer::Json(200, fixture("played_items"))
            }
        }
        ("GET", "/Items") if seen.param("Fields") == Some("Genres") => {
            Answer::Json(200, fixture("watched_titles"))
        }
        ("GET", "/Items") if seen.param("HasTmdbId") == Some("true") => {
            Answer::Json(200, of_types(fixture("tmdb_index"), seen))
        }
        ("GET", "/Items") if seen.param("Filters") == Some("IsFavorite") => {
            Answer::Json(200, of_types(fixture("favourites"), seen))
        }
        ("GET", "/Items") => match (seen.param("ParentId"), seen.param("IncludeItemTypes")) {
            (_, Some("Movie")) if seen.param("SearchTerm").is_some() => {
                Answer::Json(200, matching("films", seen))
            }
            (_, Some("Series")) if seen.param("SearchTerm").is_some() => {
                Answer::Json(200, matching("search_series", seen))
            }
            _ if seen.param("PersonIds").is_some() => Answer::Json(200, person_titles(seen)),
            (Some(FILMS_LIBRARY), _) => Answer::Json(200, films(seen, "films")),
            (Some(LETTERS_LIBRARY), _) => Answer::Json(200, films(seen, "letters")),
            (Some(SERIES_LIBRARY), Some("Series")) => Answer::Json(200, films(seen, "series")),
            (None, Some("Episode")) if seen.param("IsPlayed") == Some("false") => {
                Answer::Json(200, new_episodes(state, seen))
            }
            (None, Some("BoxSet")) => Answer::Json(200, fixture("boxsets")),
            (None, Some("Playlist")) => {
                Answer::Json(200, limited(newest_first(fixture("playlists"), seen), seen))
            }
            (None, Some("Movie,Series")) => Answer::Json(200, limited(fixture("featured"), seen)),
            (Some("b0000000000000000000000000000001"), _) => {
                Answer::Json(200, of_types(fixture("boxset_sea_stories"), seen))
            }
            (Some("b0000000000000000000000000000002"), _) => {
                Answer::Json(200, of_types(fixture("boxset_harbour_trilogy"), seen))
            }
            (Some("b0000000000000000000000000000003"), _) => Answer::Json(
                200,
                limited(
                    with_images(of_types(fixture("boxset_lone_wolves"), seen), seen),
                    seen,
                ),
            ),
            (Some("b0000000000000000000000000000005"), _) => Answer::Json(
                200,
                limited(
                    with_images(of_types(fixture("boxset_tide_tales"), seen), seen),
                    seen,
                ),
            ),
            // Collections of collections, and one holding neither a film nor a series. They
            // are not in `boxsets`, so the grid's cards stay as they are.
            (
                Some(
                    b @ ("b0000000000000000000000000000006"
                    | "b0000000000000000000000000000007"
                    | "b0000000000000000000000000000008"),
                ),
                _,
            ) => {
                let mut list = fixture(match b {
                    "b0000000000000000000000000000006" => "boxset_night_shelf",
                    "b0000000000000000000000000000007" => "boxset_reel_odds",
                    _ => "boxset_quiet_rooms",
                });
                // `Recursive` reaches the films of the nested collections too.
                if b == "b0000000000000000000000000000008"
                    && seen.param("Recursive") == Some("true")
                {
                    let nested = fixture("boxset_quiet_rooms_early")["Items"].clone();
                    let items = list["Items"].as_array_mut().unwrap();
                    items.extend(nested.as_array().unwrap().iter().cloned());
                    list["TotalRecordCount"] = json!(items.len());
                }
                Answer::Json(200, limited(with_images(of_types(list, seen), seen), seen))
            }
            _ => Answer::Json(200, json!({ "Items": [], "TotalRecordCount": 0 })),
        },
        ("GET", path) if path == format!("/Items/{SOURCE}/Download") => {
            if state.downloads_refused {
                return Answer::Empty(403);
            }
            let (bytes, etag) = media(state);
            interrupted(state, ranged(state, seen, bytes, etag))
        }
        ("GET", path) if path.starts_with(&format!("/Videos/{FILM}/{SOURCE}/Subtitles/")) => {
            ranged(state, seen, SUBTITLE, "\"5b7e1e5b7e1e\"")
        }
        ("GET", path) if path == format!("/Items/{FILM}") => {
            let item = trailers_of(state, favourite_of(state, FILM, fixture("film_detail")));
            let mut item = downloadable(state, item);
            if state.no_trickplay {
                item.as_object_mut().unwrap().remove("Trickplay");
            }
            Answer::Json(200, item)
        }
        ("GET", path) if path.starts_with(&format!("/Videos/{FILM}/Trickplay/320/")) => {
            Answer::Bytes(TILE.to_vec())
        }
        ("GET", path) if path.starts_with("/Items/b000") => fixture("boxsets")["Items"]
            .as_array()
            .unwrap()
            .iter()
            .find(|boxset| path == format!("/Items/{}", boxset["Id"].as_str().unwrap()))
            .map_or(Answer::Empty(404), |boxset| {
                Answer::Json(200, boxset.clone())
            }),
        ("POST" | "DELETE", path) if path.starts_with("/UserFavoriteItems/") => Answer::Json(
            200,
            json!({ "IsFavorite": seen.method == "POST", "PlaybackPositionTicks": 0 }),
        ),
        ("GET", path) if path == format!("/Items/{FILM}/Similar") => {
            Answer::Json(200, fixture("similar"))
        }
        ("POST", path) if path == format!("/Items/{FILM}/PlaybackInfo") => {
            Answer::Json(200, playback_info(state, seen))
        }
        ("DELETE", "/Videos/ActiveEncodings") => Answer::Empty(204),
        ("POST", path) if path == format!("/Items/{EPISODE}/PlaybackInfo") => {
            let episode = &episodes(state)["Items"][0];
            Answer::Json(
                200,
                json!({ "MediaSources": episode["MediaSources"], "PlaySessionId": PLAY_SESSION }),
            )
        }
        (
            "POST",
            "/Sessions/Playing" | "/Sessions/Playing/Progress" | "/Sessions/Playing/Stopped",
        ) => Answer::Empty(204),
        ("GET", path) if path == format!("/Items/{EPISODE}") => Answer::Json(
            200,
            downloadable(state, episodes(state)["Items"][0].clone()),
        ),
        ("GET", path) if path == format!("/Items/{SERIES}") => {
            let mut series = fixture("series_detail");
            if state.no_tmdb {
                series["ProviderIds"]
                    .as_object_mut()
                    .unwrap()
                    .remove("Tmdb");
            }
            Answer::Json(200, trailers_of(state, favourite_of(state, SERIES, series)))
        }
        ("GET", "/Shows/Upcoming") => {
            let items = match seen.param("ParentId") {
                Some(SERIES) => state.upcoming.clone(),
                _ => Vec::new(),
            };
            let total = items.len();
            Answer::Json(200, json!({ "Items": items, "TotalRecordCount": total }))
        }
        ("GET", path)
            if [FILM, SERIES]
                .iter()
                .any(|id| path == format!("/Items/{id}/LocalTrailers")) =>
        {
            Answer::Json(200, local_trailers(state))
        }
        ("GET", path) if path == format!("/Items/{SERIES}/Similar") => {
            Answer::Json(200, fixture("series_similar"))
        }
        ("GET", path) if path == format!("/Shows/{SERIES}/Seasons") => {
            let mut seasons = fixture("seasons");
            if state.later_season {
                let mut later = seasons["Items"][1].clone();
                later["Id"] = json!(LATER_SEASON);
                later["Name"] = json!("Season 3");
                later["IndexNumber"] = json!(3);
                seasons["Items"].as_array_mut().unwrap().push(later);
            }
            Answer::Json(200, seasons)
        }
        ("GET", path) if path == format!("/Shows/{SERIES}/Episodes") => {
            match seen.param("SeasonId") {
                Some(LATER_SEASON) if state.later_season => {
                    let mut episode = fixture("episodes")["Items"][1].clone();
                    episode["Id"] = json!(LATER_SEASON_EPISODE);
                    episode["Name"] = json!("Slack Tide");
                    episode["IndexNumber"] = json!(1);
                    episode["ParentIndexNumber"] = json!(3);
                    episode["SeasonId"] = json!(LATER_SEASON);
                    Answer::Json(200, json!({ "Items": [episode], "TotalRecordCount": 1 }))
                }
                Some(SEASON) => {
                    let mut episodes = favourites_of(state, episodes(state));
                    if state.later_season {
                        episodes["Items"].as_array_mut().unwrap().truncate(1);
                        episodes["TotalRecordCount"] = json!(1);
                    }
                    if state.unaired && seen.param("IsMissing") != Some("false") {
                        let mut unaired = episodes["Items"][1].clone();
                        unaired["Id"] = json!(UNAIRED);
                        unaired["Name"] = json!("Spring Tide");
                        unaired["IndexNumber"] = json!(3);
                        unaired["LocationType"] = json!("Virtual");
                        unaired["PremiereDate"] = json!("2099-01-14T00:00:00.0000000Z");
                        unaired["MediaSources"] = json!([]);
                        episodes["Items"].as_array_mut().unwrap().push(unaired);
                    }
                    // A list gives what an item can do only when asked.
                    if seen
                        .param("Fields")
                        .is_some_and(|f| f.contains("CanDownload"))
                    {
                        for item in episodes["Items"].as_array_mut().unwrap() {
                            *item = downloadable(state, item.take());
                        }
                    }
                    Answer::Json(200, episodes)
                }
                _ => Answer::Json(200, json!({ "Items": [], "TotalRecordCount": 0 })),
            }
        }
        ("GET", "/Shows/NextUp") => match seen.param("SeriesId") {
            Some(SERIES) if !state.all_watched => {
                Answer::Json(200, favourites_of(state, fixture("next_up")))
            }
            None if !state.all_watched => Answer::Json(
                200,
                limited(favourites_of(state, fixture("next_up_across")), seen),
            ),
            _ => Answer::Json(200, json!({ "Items": [], "TotalRecordCount": 0 })),
        },
        // Not an item list: the newest of a library, as a bare array, `Limit` of them.
        ("GET", path) if path.starts_with("/MediaSegments/") => {
            if path == format!("/MediaSegments/{FILM}") {
                Answer::Json(200, fixture("media_segments"))
            } else {
                Answer::Json(200, json!({ "Items": [], "TotalRecordCount": 0 }))
            }
        }
        ("GET", "/Items/Latest") => {
            let name = match seen.param("ParentId") {
                Some(FILMS_LIBRARY) => "films",
                Some(SERIES_LIBRARY) => "latest_series",
                _ => return Answer::Empty(404),
            };
            let limit: usize = seen
                .param("Limit")
                .map_or(usize::MAX, |s| s.parse().unwrap());
            let items: Vec<Value> = fixture(name)
                .as_array()
                .unwrap()
                .iter()
                .take(limit)
                .cloned()
                .collect();
            Answer::Json(200, Value::Array(items))
        }
        ("POST" | "DELETE", path)
            if [FILM, SERIES, SEASON, EPISODE]
                .iter()
                .any(|id| path == format!("/UserPlayedItems/{id}")) =>
        {
            Answer::Json(
                200,
                json!({ "Played": seen.method == "POST", "PlaybackPositionTicks": 0 }),
            )
        }
        ("GET", path) if path == format!("/UserItems/{FILM}/UserData") => Answer::Json(
            200,
            state.user_data.clone().unwrap_or_else(
                || json!({ "PlaybackPositionTicks": 0, "PlayCount": 0, "Played": false }),
            ),
        ),
        ("POST", path) if path == format!("/UserItems/{FILM}/UserData") => {
            Answer::Json(200, seen.json())
        }
        ("GET", path) if path.starts_with(&images) => Answer::Bytes(IMAGE.to_vec()),
        ("GET", path) if path == format!("/Playlists/{PLAYLIST}/Items") => {
            let mut items = favourites_of(state, limited(fixture("playlist_items"), seen));
            let total = items["TotalRecordCount"].as_u64().unwrap() as usize;
            items["TotalRecordCount"] = json!(total + state.playlist_added);
            Answer::Json(200, items)
        }
        ("GET", path) if path == format!("/Playlists/{NEW_PLAYLIST}/Items") => Answer::Json(
            200,
            json!({ "Items": [], "TotalRecordCount": state.playlist_made }),
        ),
        ("GET", path) if path.starts_with("/Playlists/") && path.ends_with("/Items") => {
            Answer::Json(200, json!({ "Items": [], "TotalRecordCount": 0 }))
        }
        ("POST", "/Playlists") => Answer::Json(200, json!({ "Id": NEW_PLAYLIST })),
        ("GET", path) if path.starts_with(DISPLAY_PREFERENCES) => {
            let id = &path[DISPLAY_PREFERENCES.len()..];
            let client = seen.param("client").unwrap_or_default();
            Answer::Json(200, display_preferences(state, id, client))
        }
        ("POST", path) if path.starts_with(DISPLAY_PREFERENCES) => Answer::Empty(204),
        ("POST", path) if path == format!("/Playlists/{PLAYLIST}/Items") => Answer::Empty(204),
        ("DELETE", path) if path == format!("/Playlists/{PLAYLIST}/Items") => Answer::Empty(204),
        _ => Answer::Empty(404),
    }
}

/// The episodes of `SEASON`, in the versions `State::episode_versions` names: each version's id
/// is made of its episode's and its rank.
fn episodes(state: &State) -> Value {
    let mut episodes = fixture("episodes");
    if state.episode_versions.is_empty() {
        return episodes;
    }
    let first = fixture("episodes")["Items"][0]["MediaSources"][0].clone();
    for item in episodes["Items"].as_array_mut().unwrap() {
        let id = item["Id"].as_str().unwrap().to_owned();
        let sources: Vec<Value> = state
            .episode_versions
            .iter()
            .enumerate()
            .map(|(rank, (name, width, height))| {
                let mut source = first.clone();
                source["Id"] = json!(format!("5a{}{}{rank:02}", &id[2..28], &id[30..]));
                source["Name"] = json!(name);
                source["MediaStreams"][0]["Width"] = json!(width);
                source["MediaStreams"][0]["Height"] = json!(height);
                source
            })
            .collect();
        item["MediaSources"] = json!(sources);
    }
    episodes
}

/// The film's playback info: direct play, unless it is turned off by the request or the
/// version only converts; then the transcoding address, unless the server converts nothing.
fn playback_info(state: &State, seen: &Seen) -> Value {
    let mut info = fixture("playback_info");
    if let Some((protocol, remote)) = state.source_origin {
        info["MediaSources"][0]["Protocol"] = json!(protocol);
        info["MediaSources"][0]["IsRemote"] = json!(remote);
    }
    let direct = seen.json()["EnableDirectPlay"] != false && !state.transcode_only;
    if direct {
        return info;
    }
    info["PlaySessionId"] = json!(TRANSCODE_SESSION);
    let source = &mut info["MediaSources"][0];
    source["SupportsDirectPlay"] = json!(false);
    source["SupportsDirectStream"] = json!(false);
    if !state.no_transcoding {
        let host = if state.transcoding_elsewhere {
            "https://elsewhere.example.test"
        } else {
            ""
        };
        source["TranscodingUrl"] = json!(format!(
            "{host}/videos/{FILM}/master.m3u8?DeviceId=d&MediaSourceId={SOURCE}\
             &VideoCodec=h264&AudioCodec=aac&PlaySessionId={TRANSCODE_SESSION}\
             &SegmentContainer=ts&ApiKey={TOKEN}"
        ));
        source["TranscodingSubProtocol"] = json!("hls");
    }
    // In a conversion, an embedded text subtitle is extracted into a file; a picture one is
    // drawn into the picture.
    for stream in source["MediaStreams"].as_array_mut().unwrap() {
        if stream["Type"] != "Subtitle" || stream["IsExternal"] == true {
            continue;
        }
        if stream["Codec"] == "subrip" {
            let index = stream["Index"].clone();
            stream["DeliveryMethod"] = json!("External");
            stream["DeliveryUrl"] = if state.absolute_delivery {
                json!(format!(
                    "https://subtitles.example.test/{index}.srt?lang=en"
                ))
            } else {
                json!(format!(
                    "/Videos/{FILM}/{SOURCE}/Subtitles/{index}/0/Stream.srt?ApiKey={TOKEN}"
                ))
            };
        } else {
            stream["DeliveryMethod"] = json!("Encode");
        }
    }
    info
}

/// Waits until every held search request has arrived; false if they did not all come in time.
fn wait_at_gate(state: &Mutex<State>) -> bool {
    let started = std::time::Instant::now();
    loop {
        {
            let state = state.lock().unwrap();
            if state.gate_arrivals >= state.search_gate {
                return true;
            }
        }
        if started.elapsed() > GATE_TIMEOUT {
            return false;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
}

fn respond(
    request: tiny_http::Request,
    answer: Answer,
    delay: std::time::Duration,
    date: Option<String>,
) {
    let json = Header::from_bytes("Content-Type", "application/json").unwrap();
    let _ = match answer {
        Answer::Json(code, value) => request.respond(dated(
            Response::from_string(value.to_string())
                .with_status_code(code)
                .with_header(json),
            &date,
        )),
        Answer::Bytes(bytes) => {
            std::thread::sleep(delay);
            request.respond(dated(Response::from_data(bytes), &date))
        }
        Answer::Empty(code) => request.respond(dated(Response::empty(code), &date)),
        Answer::File(code, headers, bytes) => {
            let mut response = Response::from_data(bytes).with_status_code(code);
            for (name, value) in headers {
                response.add_header(Header::from_bytes(name, value).unwrap());
            }
            request.respond(dated(response, &date))
        }
        Answer::Redirect(to) => request.respond(dated(
            Response::empty(302).with_header(Header::from_bytes("Location", to).unwrap()),
            &date,
        )),
    };
}

/// The answer with the `Date` a test chose; without one, tiny_http dates it with the time it is
/// sent.
fn dated<R: Read>(response: Response<R>, date: &Option<String>) -> Response<R> {
    match date {
        Some(date) => response.with_header(Header::from_bytes("Date", date.as_bytes()).unwrap()),
        None => response,
    }
}

impl FakeServer {
    pub fn start() -> Self {
        let server = Arc::new(Server::http("127.0.0.1:0").unwrap());
        let port = server.server_addr().to_ip().unwrap().port();
        let state = Arc::new(Mutex::new(State::default()));
        let thread = {
            let server = Arc::clone(&server);
            let state = Arc::clone(&state);
            std::thread::spawn(move || {
                for mut request in server.incoming_requests() {
                    let (path, query) = split(request.url());
                    let mut body = String::new();
                    request.as_reader().read_to_string(&mut body).unwrap();
                    let header = |name: &'static str| {
                        request
                            .headers()
                            .iter()
                            .find(|h| h.field.equiv(name))
                            .map(|h| h.value.as_str().to_string())
                    };
                    let authorization = header("Authorization");
                    let range = header("Range");
                    let if_range = header("If-Range");
                    let accept_encoding = header("Accept-Encoding");
                    let seen = Seen {
                        method: request.method().as_str().to_string(),
                        path,
                        query,
                        authorization,
                        range,
                        if_range,
                        accept_encoding,
                        body,
                    };
                    let stall;
                    let (answer, delay, gated, date) = {
                        let mut state = state.lock().unwrap();
                        state.seen.push(seen.clone());
                        if let Some(id) = seen.path.strip_prefix("/UserFavoriteItems/") {
                            state.favourites.retain(|f| f != id);
                            if seen.method == "POST" {
                                state.favourites.push(id.to_string());
                            }
                        }
                        let gated = state.search_gate > 0
                            && (seen.path == "/Persons" || seen.param("SearchTerm").is_some());
                        if gated {
                            state.gate_arrivals += 1;
                        }
                        let answer = answer(&state, &seen);
                        if seen.method == "POST"
                            && seen.path == format!("/Playlists/{PLAYLIST}/Items")
                            && matches!(answer, Answer::Empty(204))
                        {
                            state.playlist_added += match seen.param("ids") {
                                Some(SERIES) => SERIES_EPISODES,
                                _ => 1,
                            };
                        }
                        if seen.method == "POST"
                            && seen.path == format!("/UserItems/{FILM}/UserData")
                            && matches!(answer, Answer::Json(200, _))
                        {
                            state.user_data = Some(seen.json());
                        }
                        if seen.method == "POST"
                            && seen.path.starts_with(DISPLAY_PREFERENCES)
                            && matches!(answer, Answer::Empty(204))
                        {
                            let id = seen.path[DISPLAY_PREFERENCES.len()..].to_string();
                            let client = seen.param("client").unwrap_or_default().to_string();
                            state
                                .display_preferences
                                .retain(|(i, c, _)| *i != id || *c != client);
                            state.display_preferences.push((id, client, seen.json()));
                        }
                        if seen.method == "POST" && seen.path == "/Playlists" {
                            state.playlist_made = match seen.json()["Ids"][0].as_str() {
                                Some(SERIES) => SERIES_EPISODES,
                                Some(_) => 1,
                                None => 0,
                            };
                        }
                        stall = if seen.method == "HEAD" && !state.stall_heads.is_zero() {
                            state.stall_heads
                        } else {
                            state.stall_answers
                        };
                        (answer, state.image_delay, gated, state.date.clone())
                    };
                    if !stall.is_zero() {
                        {
                            let mut state = state.lock().unwrap();
                            state.at_once += 1;
                            state.most_at_once = state.most_at_once.max(state.at_once);
                        }
                        let state = Arc::clone(&state);
                        // Off the loop: the next requests are taken, and left as long.
                        std::thread::spawn(move || {
                            std::thread::sleep(stall);
                            // Before the answer: the request it lets the client send next is
                            // not counted beside it.
                            state.lock().unwrap().at_once -= 1;
                            respond(request, answer, delay, date);
                        });
                    } else if gated {
                        let state = Arc::clone(&state);
                        std::thread::spawn(move || {
                            let met = wait_at_gate(&state);
                            state.lock().unwrap().gate_met.push(met);
                            respond(request, answer, delay, date);
                        });
                    } else {
                        respond(request, answer, delay, date);
                    }
                }
            })
        };
        Self {
            url: format!("http://127.0.0.1:{port}"),
            state,
            server,
            thread: Some(thread),
        }
    }

    /// The requests so far, oldest first.
    pub fn seen(&self) -> Vec<Seen> {
        self.state.lock().unwrap().seen.clone()
    }

    /// The last request to this path.
    pub fn last(&self, method: &str, path: &str) -> Seen {
        self.seen()
            .into_iter()
            .rev()
            .find(|s| s.method == method && s.path == path)
            .unwrap_or_else(|| panic!("no {method} {path}"))
    }
}
