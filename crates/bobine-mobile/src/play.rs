//! Playing a film or an episode of the server on the phone (#148): what the app's player opens,
//! and what the server is told of it, by the core's rules (`bobine_core::reports`).
//!
//! The app's player reads mpv and hands [`Playing::update`] what it sees, every second and on each
//! change; the core decides what the server is told and when. The direct play first, and the
//! server's conversion once when the file does not play: the desktop's rule (`src/fallback.rs`),
//! with its limits.
//!
//! The token never rides in a URL the app sees: the core takes it out of the server's addresses
//! and gives it apart, as the `Authorization` header mpv sends ([`Playing::header`]). mpv logs the
//! address it opens; it does not log its header fields.

use std::sync::{Arc, Mutex, MutexGuard, PoisonError, mpsc};
use std::time::{Duration, Instant, SystemTime};

use bobine_core::downloads::{Downloads, Held, Journal, Local, Snapshot};
use bobine_core::images;
use bobine_core::provider::{
    Episode, ImageRef, ItemId, MediaServer, MediaSource, MediaSourceId, PlayMethod, PlaySessionId,
    Playback, PlaybackReport, ProviderError, SegmentKind, StreamUrl, Title, TranscodeRequest,
    Trickplay, following, kept_version,
};
use bobine_core::quality;
use bobine_core::reports::{Playhead, Reporting, To, reached_the_end, wait, watched};

use crate::{Core, MobileError, labels};

/// How long an open file may go without a picture, as on the desktop.
const FIRST_PICTURE_WAIT: Duration = Duration::from_secs(20);
/// The same for the server's conversion, which encodes before it sends a picture.
const FIRST_CONVERTED_PICTURE_WAIT: Duration = Duration::from_secs(60);
/// How long a file may stay without opening.
const OPEN_WAIT: Duration = Duration::from_secs(60);
const OPEN_CONVERTED_WAIT: Duration = Duration::from_secs(90);
/// How long leaving waits for the last reports: a slow server does not keep the player open.
const LAST_REPORTS_WAIT: Duration = Duration::from_secs(3);
/// How long the end of an episode waits for the server to say which one follows.
const NEXT_WAIT: Duration = Duration::from_secs(3);
/// How long the player waits for the server's addresses to land, all of them together.
const LANDING_WAIT: Duration = Duration::from_secs(3);

/// What the app's player sees, as it hands it to [`Playing::update`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlayerTick {
    /// The file is loaded (mpv's `file-loaded`).
    pub loaded: bool,
    /// Where the viewer is, in seconds, once mpv said.
    pub position: Option<f64>,
    pub paused: bool,
    /// How many seeks the viewer asked for.
    pub seeks: u64,
    /// The film's length in seconds, 0 until mpv knows it.
    pub duration: f64,
    /// The film reached its end.
    pub ended: bool,
    /// The file ended before it loaded: it does not play.
    pub failed: bool,
    /// A picture showed.
    pub picture: bool,
    /// mpv listed the file's tracks: the four fields below say what it shows.
    pub tracks_known: bool,
    /// The audio shown: its place among the file's own audio tracks, from 0.
    pub audio: Option<u32>,
    /// The subtitle shown, when it is one of the file's: its place among them, from 0.
    pub subtitle: Option<u32>,
    /// The subtitle shown, when it is a file of the server ([`Playing::subtitles`]): its index.
    pub external_subtitle: Option<i32>,
}

impl Playhead for PlayerTick {
    fn loaded(&self) -> bool {
        self.loaded
    }

    fn position(&self) -> Option<f64> {
        self.position
    }

    fn paused(&self) -> bool {
        self.paused
    }

    fn seeks(&self) -> u64 {
        self.seeks
    }

    fn duration(&self) -> f64 {
        self.duration
    }
}

/// The tracks the player starts with: the server's choice for the viewer, as the desktop plays it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FirstTracks {
    /// mpv's `aid`: the place of the audio among the file's, from 1. None: mpv's own choice.
    pub audio: Option<i64>,
    /// mpv's `sid`: the place of the subtitle among the file's, from 1.
    pub subtitle: Option<i64>,
    /// The subtitle is a file of the server ([`Playing::subtitles`]), by its index: selected
    /// once it is added.
    pub external: Option<i32>,
    /// No subtitle at all.
    pub none: bool,
}

/// What the player does after an update.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum Step {
    /// Nothing changes.
    Plays,
    /// The file did not play, or the viewer chose another quality: the server sends another
    /// stream. The player opens [`Playing::url`] again, from `from` seconds.
    Reload { from: f64 },
    /// Neither the file nor its conversion plays.
    CannotPlay,
    /// The server cannot be reached: the film may play once it answers again.
    Unreachable,
    /// The server no longer accepts the token: the user signs in again.
    SignedOut,
}

/// What a marked stretch of the film is, as the player offers to skip it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Stretch {
    Intro,
    Credits,
    Recap,
    Preview,
}

/// A stretch the server marked, in seconds.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Marked {
    pub kind: Stretch,
    pub start: f64,
    pub end: f64,
}

/// A subtitle file of the server beside the film: its address is [`Playing::subtitle_url`].
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ServerSubtitle {
    /// The server's index of the track.
    pub index: i32,
    pub title: String,
    pub language: Option<String>,
    /// What the player calls it: the film's page's name for it (`Spanish · SRT · external file`).
    pub name: String,
}

/// What the player calls the file's own tracks, in the file's order: the film's page's names, so
/// both say the same. None while the server converts, whose stream holds other tracks.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TrackNames {
    pub audio: Vec<String>,
    /// The subtitles inside the file; those beside it are named by [`ServerSubtitle::name`].
    pub subtitles: Vec<String>,
}

/// The episode that follows the one playing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NextEpisode {
    pub id: String,
    /// `S2 · E2 · Bell Tower`.
    pub label: String,
    /// The version to play ([`kept_version`]); none when the server named none of it.
    pub version: Option<String>,
}

/// How the server cut the version playing into trickplay thumbnails: `columns` by `rows` of them,
/// each `width` by `height` pixels, to a tile; `count` in all, one every `interval` seconds.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Thumbnails {
    pub width: u32,
    pub height: u32,
    pub columns: u32,
    pub rows: u32,
    pub count: u32,
    pub interval: f64,
}

/// What the server said of a download about to play: the session it opened for it, where the
/// viewer stopped as it holds it now, and its versions with the viewer's last tracks.
pub(crate) struct Opened {
    pub session: PlaySessionId,
    pub resume: Option<Duration>,
    pub versions: Vec<MediaSource>,
}

/// What a download's playback is called while no server session holds it.
const OFFLINE_SESSION: &str = "offline";

/// Where the film is read, and where what is told of it goes.
enum Reach {
    /// The server's stream; the reports go to the server.
    Server,
    /// A download's file, which no conversion replaces. Online, the server opened a session for
    /// it and is told of the play, the journal keeping what it does not take; offline, the
    /// journal alone, and nothing is asked of the server.
    Download {
        local: Box<Local>,
        /// The downloads it is one of: the next episode, offline, is one of them.
        downloads: Arc<Downloads>,
        journal: Journal,
        online: bool,
        /// Until the viewer leaves, the download is not removed by itself (#299).
        held: Mutex<Option<Held>>,
    },
    /// The trailer file the server holds: not watched, so nothing is told of it, and nothing
    /// replaces it when it does not play.
    Trailer,
}

/// One playback of a film or an episode of the server, or of its download.
#[derive(uniffi::Object)]
pub struct Playing {
    server: Arc<dyn MediaServer>,
    reach: Reach,
    title: String,
    /// The title over the player, and the line under it but for how it plays.
    heading: String,
    line: Vec<String>,
    /// What the phone's media controls show: the film's poster, or the series' for an episode.
    poster: Option<ImageRef>,
    resume: Option<f64>,
    episode: Option<Episode>,
    source: MediaSource,
    state: Mutex<State>,
}

struct State {
    playback: Playback,
    /// Where mpv opens [`State::playback`]'s addresses.
    landed: Landed,
    method: PlayMethod,
    /// The quality the viewer chose, in bits per second: none for Original.
    quality: Option<u64>,
    /// The cap of the conversion playing; none for the file itself or a conversion with none.
    cap: Option<u64>,
    /// The file did not play as it is: the server converts it whatever the quality.
    direct_failed: bool,
    /// The version's body is another host's: only the server's conversion plays.
    remote: bool,
    /// A conversion asked at a quality did not play: only the file itself plays.
    conversion_failed: bool,
    /// The subtitle the conversion playing draws into the picture, which mpv does not list.
    drawn: Option<i32>,
    /// The player said which tracks it shows: they are the viewer's, "off" included.
    tracks_seen: bool,
    /// Where the player was told to start.
    start: Duration,
    reporting: Option<Reporting>,
    opened_at: Instant,
    loaded_at: Option<Instant>,
    /// Neither the file nor its conversion plays: nothing more is tried.
    cannot: bool,
    /// [`Playing::begin`] was called: the player opened the film.
    begun: bool,
    /// [`Playing::finish`] was called: the viewer left, nothing more is asked of the server.
    left: bool,
    /// The last update said the film had ended.
    ended: bool,
    /// The server's indexes of the audio and the subtitle shown.
    shown: (Option<i32>, Option<i32>),
    /// How the thumbnails are cut, once [`Playing::thumbnails`] asked.
    trickplay: Option<Trickplay>,
}

#[uniffi::export]
impl Core {
    /// Opens a playback of the film or the episode `item`, of its version `version` (its first
    /// when none is named), at the quality `quality` in bits per second: the file as it is when
    /// none, or when the file is under it; else the server's conversion under it. Nothing is told
    /// the server until [`Playing::begin`].
    pub fn play(
        &self,
        item: String,
        version: Option<String>,
        quality: Option<u64>,
    ) -> Result<Arc<Playing>, MobileError> {
        let server = self.signed_in()?;
        let id = ItemId(item);
        let (title, resume, versions, episode, year, poster) =
            match server.title(&id).map_err(opening)? {
                Title::Film(_) => {
                    let detail = server.film(&id).map_err(opening)?;
                    let film = detail.film;
                    (
                        film.title,
                        film.resume,
                        detail.versions,
                        None,
                        film.year,
                        film.poster,
                    )
                }
                Title::Episode(episode) => {
                    let poster = episode
                        .series_poster
                        .clone()
                        .or_else(|| episode.item.poster.clone());
                    (
                        episode_title(&episode),
                        episode.item.resume,
                        episode.versions.clone(),
                        Some(episode),
                        None,
                        poster,
                    )
                }
                Title::Series(_) => {
                    return Err(MobileError::Refused {
                        why: "Choose an episode to play.".into(),
                    });
                }
            };
        let source = match &version {
            Some(wanted) => versions.into_iter().find(|v| &v.id.0 == wanted),
            None => versions.into_iter().next(),
        }
        .ok_or_else(|| MobileError::Refused {
            why: "This version is no longer on the server.".into(),
        })?;
        let (heading, line) = heading(&title, year, episode.as_ref(), &source);
        let shown = (source.default_audio, source.default_subtitle.flatten());
        let cap = quality::conversion_cap(quality, source.bitrate);
        let request = |cap| conversion(&id, &source, shown, Duration::ZERO, cap);
        // Above the cap, the server's conversion at once: a server that gives none leaves the
        // file as it is, as on the desktop (`open_first`).
        let capped = cap.and_then(|_| {
            server
                .transcode(&request(cap))
                .inspect_err(|error| {
                    eprintln!("bobine: the server does not give the quality asked: {error}")
                })
                .ok()
        });
        let (playback, method, remote) = match capped {
            Some(converted) => (converted, PlayMethod::Transcode, false),
            None => {
                let opened = server.play(&id, &source.id).map_err(opening)?;
                // A body another host gives may be a playlist naming further hosts, which mpv
                // would ask with the token's header: the server's own conversion plays instead.
                if opened.remote {
                    let converted = server.transcode(&request(quality)).map_err(opening)?;
                    (converted, PlayMethod::Transcode, true)
                } else {
                    (opened, PlayMethod::DirectPlay, false)
                }
            }
        };
        // A conversion is the one asked at the quality chosen.
        let cap = quality.filter(|_| method == PlayMethod::Transcode);
        let drawn = match method {
            PlayMethod::Transcode => drawn(request(cap).subtitle_track, &playback),
            PlayMethod::DirectPlay => None,
        };
        let landed = Landed::of(&*server, &playback);
        Ok(Arc::new(Playing {
            server,
            reach: Reach::Server,
            title,
            heading,
            line,
            poster,
            resume: resume.map(|r| r.as_secs_f64()).filter(|r| *r > 0.),
            episode,
            source,
            state: Mutex::new(State {
                playback,
                landed,
                method,
                quality,
                cap,
                direct_failed: false,
                remote,
                conversion_failed: false,
                drawn,
                tracks_seen: false,
                start: Duration::ZERO,
                reporting: None,
                opened_at: Instant::now(),
                loaded_at: None,
                cannot: false,
                begun: false,
                left: false,
                ended: false,
                shown,
                trickplay: None,
            }),
        }))
    }
}

#[uniffi::export]
impl Core {
    /// Opens the trailer file the server holds for the film or the series `item` (#245): no
    /// resume, no stretches, no next episode, no conversion, and nothing told the server.
    pub fn trailer(&self, item: String) -> Result<Arc<Playing>, MobileError> {
        let server = self.signed_in()?;
        let id = ItemId(item);
        let title = match server.title(&id).map_err(opening)? {
            Title::Film(film) => film.title,
            Title::Series(series) => series.title,
            Title::Episode(episode) => episode.series_title,
        };
        let stream = server.local_trailer(&id).map_err(opening)?;
        let source = MediaSource {
            id: MediaSourceId(String::new()),
            name: String::new(),
            container: None,
            bitrate: None,
            video: None,
            audio: Vec::new(),
            subtitles: Vec::new(),
            default_audio: None,
            default_subtitle: None,
        };
        let playback = Playback {
            session: PlaySessionId(String::new()),
            film: id,
            source: source.id.clone(),
            stream,
            external_subtitles: Vec::new(),
            converted: false,
            remote: false,
        };
        let landed = Landed::of(&*server, &playback);
        Ok(Arc::new(Playing {
            server,
            reach: Reach::Trailer,
            heading: title.clone(),
            title,
            line: vec!["Trailer".into()],
            poster: None,
            resume: None,
            episode: None,
            source,
            state: Mutex::new(State {
                playback,
                landed,
                method: PlayMethod::DirectPlay,
                quality: None,
                cap: None,
                direct_failed: false,
                remote: false,
                conversion_failed: false,
                drawn: None,
                tracks_seen: false,
                start: Duration::ZERO,
                reporting: None,
                opened_at: Instant::now(),
                loaded_at: None,
                cannot: false,
                begun: false,
                left: false,
                ended: false,
                shown: (None, None),
                trickplay: None,
            }),
        }))
    }
}

#[uniffi::export]
impl Playing {
    /// What the player's title says.
    pub fn title(&self) -> String {
        self.title.clone()
    }

    /// Whether it plays a download's file: one that does not play is offered for removal.
    pub fn is_download(&self) -> bool {
        self.downloaded()
    }

    /// The title over the player: the film's, or the series' for an episode.
    pub fn heading(&self) -> String {
        self.heading.clone()
    }

    /// The line under it: `1998 · 4K HDR10 · direct play`, which says `converted by the server`
    /// once the server converts, and `1998 · converted, 8 Mb/s` in place of the version for a
    /// conversion under a cap; `S2 · E1 · Low Water · 1080p` for an episode, as on the desktop.
    pub fn line(&self) -> String {
        let mut line = self.line.clone();
        if self.episode.is_none() && !self.trailer() {
            let state = self.state();
            let how = match (self.downloaded(), state.method, state.cap) {
                (true, ..) => String::from("downloaded"),
                (false, PlayMethod::DirectPlay, _) => String::from("direct play"),
                (false, PlayMethod::Transcode, None) => String::from("converted by the server"),
                (false, PlayMethod::Transcode, Some(cap)) => {
                    // What plays is no longer the version's picture.
                    line.pop();
                    format!("converted, {}", quality::label(Some(cap)))
                }
            };
            line.push(how);
        }
        line.join(" · ")
    }

    /// The quality the viewer chose, in bits per second: none for Original. A cap above the
    /// file's own bitrate plays the file, but stays the one chosen.
    pub fn quality(&self) -> Option<u64> {
        self.state().quality
    }

    /// The qualities offered under Original, in bits per second; none for a download, whose file
    /// always plays.
    pub fn qualities(&self) -> Vec<u64> {
        match self.downloaded() || self.trailer() {
            true => Vec::new(),
            false => quality::CAPS.to_vec(),
        }
    }

    /// The viewer chose the quality `quality` (none: Original), the player showing `tick`.
    /// Blocks while the server is asked for it, from where the film is, with the tracks shown:
    /// [`Step::Reload`] once it answered, the server told the film stopped there and that the
    /// new stream plays from there once it is loaded. [`Step::Plays`] when nothing changes (a
    /// cap above the file's bitrate, a download), or when the server gives no such stream: the
    /// film plays on as it was.
    pub fn choose_quality(&self, quality: Option<u64>, tick: PlayerTick) -> Step {
        let mut state = self.state();
        if self.downloaded() || self.trailer() || !state.begun || state.left || state.cannot {
            return Step::Plays;
        }
        if tick.tracks_known {
            state.shown = self.shown(&state, &tick);
            state.tracks_seen = true;
        }
        // A file that did not play, or another host's, only plays converted; then at the
        // quality chosen, even above the file's bitrate.
        let converts = quality::conversion_cap(quality, self.source.bitrate).is_some()
            || state.direct_failed
            || state.remote;
        let cap = quality.filter(|_| converts);
        let unchanged = match state.method {
            PlayMethod::DirectPlay => !converts,
            PlayMethod::Transcode => converts && state.cap == cap,
        };
        if unchanged {
            state.quality = quality;
            return Step::Plays;
        }
        let from = tick
            .position
            .map(|p| Duration::from_secs_f64(p.max(0.)))
            .unwrap_or(state.start);
        let (film, shown) = (state.playback.film.clone(), state.shown);
        let request = |cap| conversion(&film, &self.source, shown, from, cap);
        let mut remote = false;
        let opened = match converts {
            true => self.server.transcode(&request(cap)),
            false => self.server.play(&film, &self.source.id).and_then(|opened| {
                match opened.remote {
                    // Another host's body: the server's own conversion, at the quality chosen.
                    true => {
                        remote = true;
                        self.server.transcode(&request(quality))
                    }
                    false => Ok(opened),
                }
            }),
        };
        let opened = match opened {
            Ok(opened) => opened,
            Err(error) => {
                eprintln!("bobine: the server does not give the quality asked: {error}");
                return match error {
                    ProviderError::SessionExpired => Step::SignedOut,
                    _ => Step::Plays,
                };
            }
        };
        let (method, cap) = match (converts, remote) {
            (true, _) => (PlayMethod::Transcode, cap),
            (false, true) => (PlayMethod::Transcode, quality),
            (false, false) => (PlayMethod::DirectPlay, None),
        };
        state.drawn = match method {
            PlayMethod::Transcode => drawn(request(cap).subtitle_track, &opened),
            PlayMethod::DirectPlay => None,
        };
        state.method = method;
        state.cap = cap;
        state.remote |= remote;
        state.quality = quality;
        self.swap(&mut state, opened, &tick, from);
        Step::Reload {
            from: from.as_secs_f64(),
        }
    }

    /// Blocks: how the server cut the version playing into thumbnails; none when it made none,
    /// or could not say. A download's are the ones kept with it.
    pub fn thumbnails(&self) -> Option<Thumbnails> {
        let film = self.state().playback.film.clone();
        let trickplay = match &self.reach {
            Reach::Download { local, .. } => local.trickplay(),
            Reach::Server => self.server.trickplay(&film, &self.source.id).ok().flatten(),
            Reach::Trailer => None,
        };
        self.state().trickplay = trickplay;
        trickplay.map(|t| Thumbnails {
            width: t.width,
            height: t.height,
            columns: t.columns,
            rows: t.rows,
            count: t.count,
            interval: t.interval.as_secs_f64(),
        })
    }

    /// Blocks: the picture of one tile of [`Playing::thumbnails`], a JPEG, fetched with the token
    /// in a header: the app never holds its address. A download's, read from its folder.
    pub fn tile(&self, tile: u32) -> Result<Vec<u8>, MobileError> {
        if let Reach::Download { local, .. } = &self.reach {
            return local.tile(tile).map_err(|error| MobileError::Refused {
                why: {
                    crate::logged(&format!("the thumbnails cannot be read: {}", error.kind()));
                    "The thumbnails cannot be read.".into()
                },
            });
        }
        let (film, trickplay) = {
            let state = self.state();
            (state.playback.film.clone(), state.trickplay)
        };
        let trickplay = trickplay.ok_or_else(|| MobileError::Refused {
            why: "This film has no thumbnails.".into(),
        })?;
        Ok(self
            .server
            .trickplay_tile(&film, &self.source.id, &trickplay, tile)?)
    }

    /// Blocks: the poster, a JPEG, for the phone's media controls (the lock screen, the
    /// notification shade): the server's, fetched with the token in a header, or a download's,
    /// kept in its folder. None when there is none or it cannot be had.
    pub fn poster(&self) -> Option<Vec<u8>> {
        let poster = self.poster.as_ref()?;
        match &self.reach {
            Reach::Download { local, .. } => local.image(poster, images::POSTER).ok(),
            Reach::Server | Reach::Trailer => self.server.image(poster, images::POSTER).ok(),
        }
    }

    /// Where the viewer stopped last time, on any device, in seconds: what Resume offers.
    pub fn resume_at(&self) -> Option<f64> {
        self.resume
    }

    /// The address mpv opens: the server's, without the token, where its own redirects lead.
    pub fn url(&self) -> String {
        self.state().landed.stream.clone()
    }

    /// The header mpv sends with every request to the server (`http-header-fields`): the token
    /// rides there, never in an address. None for a download's file, which asks no server.
    pub fn header(&self) -> Option<String> {
        let state = self.state();
        let token = without_token(state.playback.stream.expose_for_player()).1;
        token.map(|token| format!("Authorization: MediaBrowser Token=\"{token}\""))
    }

    /// The subtitle files the server holds beside the film, or the download's. One on another
    /// host is left out: mpv would send it the header.
    pub fn subtitles(&self) -> Vec<ServerSubtitle> {
        let state = self.state();
        let names = labels::subtitles(&self.source.subtitles);
        state
            .playback
            .external_subtitles
            .iter()
            .filter(|external| self.downloaded() || has_token(&external.url))
            .map(|external| {
                let at = self
                    .source
                    .subtitles
                    .iter()
                    .position(|t| t.index == external.index);
                let track = at.map(|at| &self.source.subtitles[at]);
                let title = track
                    .and_then(|t| t.title.clone().or(t.codec.clone()))
                    .unwrap_or_else(|| format!("Subtitle {}", external.index));
                ServerSubtitle {
                    index: external.index,
                    name: at.map_or_else(|| title.clone(), |at| names[at].clone()),
                    title,
                    language: track.and_then(|t| t.language.clone()),
                }
            })
            .collect()
    }

    /// What the player calls the file's own tracks: the names of the film's page.
    pub fn track_names(&self) -> TrackNames {
        if self.state().method == PlayMethod::Transcode {
            return TrackNames {
                audio: Vec::new(),
                subtitles: Vec::new(),
            };
        }
        let subtitles = labels::subtitles(&self.source.subtitles);
        TrackNames {
            audio: labels::audios(&self.source.audio),
            subtitles: self
                .source
                .subtitles
                .iter()
                .zip(subtitles)
                .filter(|(track, _)| !track.external)
                .map(|(_, name)| name)
                .collect(),
        }
    }

    /// The address of the subtitle file `index`, without the token, where the server's own
    /// redirects lead; a download's, its path.
    pub fn subtitle_url(&self, index: i32) -> Option<String> {
        let state = self.state();
        state
            .playback
            .external_subtitles
            .iter()
            .any(|external| {
                external.index == index && (self.downloaded() || has_token(&external.url))
            })
            .then(|| {
                state
                    .landed
                    .subtitles
                    .iter()
                    .find(|(at, _)| *at == index)
                    .map(|(_, url)| url.clone())
            })
            .flatten()
    }

    /// The tracks to start with: the server's choice for the viewer, which is what it remembers
    /// of their last playback. A conversion holds only the audio asked, and the subtitle files,
    /// the one the server extracted of the embedded subtitle shown included.
    pub fn first_tracks(&self) -> FirstTracks {
        let state = self.state();
        let (audio, subtitle) = state.shown;
        let external = subtitle.filter(|index| {
            self.source
                .subtitles
                .iter()
                .any(|t| t.index == *index && t.external)
        });
        if state.method == PlayMethod::Transcode {
            // An embedded subtitle asked of the conversion comes as the file the server
            // extracted; one it draws into the picture needs nothing of the player.
            let external = subtitle.filter(|index| {
                state
                    .playback
                    .external_subtitles
                    .iter()
                    .any(|e| e.index == *index && has_token(&e.url))
            });
            return FirstTracks {
                audio: None,
                subtitle: None,
                external,
                none: external.is_none(),
            };
        }
        let place = |found: Option<usize>| found.map(|n| n as i64 + 1);
        FirstTracks {
            audio: place(
                audio.and_then(|index| self.source.audio.iter().position(|t| t.index == index)),
            ),
            subtitle: place(subtitle.and_then(|index| {
                self.embedded_subtitles()
                    .position(|track_index| track_index == index)
            })),
            external,
            // Once the player said what it shows, the viewer's "off" stays off.
            none: match state.tracks_seen {
                true => subtitle.is_none(),
                false => self.source.default_subtitle == Some(None),
            },
        }
    }

    /// The stretches the server marked (intro, credits…), by start. None when it knows none. A
    /// download's are the ones kept with it.
    pub fn marked(&self) -> Vec<Marked> {
        let item = self.state().playback.film.clone();
        let segments = match &self.reach {
            Reach::Download { local, .. } => local.segments().to_vec(),
            Reach::Server => self.server.media_segments(&item).unwrap_or_default(),
            Reach::Trailer => Vec::new(),
        };
        let mut marked: Vec<Marked> = segments
            .into_iter()
            .filter(|segment| segment.end > segment.start)
            .map(|segment| Marked {
                kind: match segment.kind {
                    SegmentKind::Intro => Stretch::Intro,
                    SegmentKind::Outro => Stretch::Credits,
                    SegmentKind::Recap => Stretch::Recap,
                    SegmentKind::Preview => Stretch::Preview,
                },
                start: segment.start.as_secs_f64(),
                end: segment.end.as_secs_f64(),
            })
            .collect();
        marked.sort_by(|a, b| a.start.total_cmp(&b.start));
        marked
    }

    /// The player starts at `at` seconds: from now on the server is told of the playback, once
    /// the film is loaded.
    pub fn begin(&self, at: f64) {
        let mut state = self.state();
        state.start = Duration::from_secs_f64(at.max(0.));
        state.opened_at = Instant::now();
        state.begun = true;
        // A trailer is not watched: the server is told nothing of it.
        if self.trailer() {
            return;
        }
        let base = self.base(&state);
        state.reporting = Some(Reporting::to(self.to(), base));
    }

    /// What the player sees now: the reports it calls for go to the server, and a file that
    /// does not play is converted, once. Blocks while the server is asked for the conversion.
    pub fn update(&self, tick: PlayerTick) -> Step {
        let now = Instant::now();
        let mut state = self.state();
        // Before the player opened the film, nothing it says is about it; after the viewer left,
        // an update the screen sent before is answered by nothing.
        if !state.begun || state.left {
            return Step::Plays;
        }
        if tick.loaded && state.loaded_at.is_none() {
            state.loaded_at = Some(now);
        }
        if tick.tracks_known {
            state.shown = self.shown(&state, &tick);
            state.tracks_seen = true;
        }
        // mpv says the end at a stream cut short too, and plays on once the viewer seeks back:
        // the server, told it stopped, is told it plays again, from there.
        if state.ended && !tick.ended && tick.loaded && state.reporting.is_some() {
            let previous = state.reporting.take().map(|r| r.finish(&tick));
            if let Some(position) = tick.position {
                state.start = Duration::from_secs_f64(position.max(0.));
            }
            let base = self.base(&state);
            state.reporting = Some(Reporting::to_after(self.to(), base, previous));
        }
        state.ended = tick.ended;
        let shown = state.shown;
        if let Some(reporting) = state.reporting.as_mut() {
            reporting.shows(shown.0, shown.1);
            reporting.tick(now, &tick, tick.ended);
        }
        if state.cannot {
            return Step::CannotPlay;
        }
        // A file that showed a picture plays: an error later is not one a conversion mends.
        if tick.picture {
            return Step::Plays;
        }
        let (picture_wait, open_wait) = match state.method {
            PlayMethod::DirectPlay => (FIRST_PICTURE_WAIT, OPEN_WAIT),
            PlayMethod::Transcode => (FIRST_CONVERTED_PICTURE_WAIT, OPEN_CONVERTED_WAIT),
        };
        let late = match state.loaded_at {
            Some(loaded) => now.duration_since(loaded) >= picture_wait,
            None => now.duration_since(state.opened_at) >= open_wait,
        };
        if !(tick.failed || late) {
            return Step::Plays;
        }
        // No conversion is asked for a download: its file is the one the viewer kept.
        if self.downloaded() || self.trailer() {
            state.cannot = true;
            return Step::CannotPlay;
        }
        let from = tick
            .position
            .map(|p| Duration::from_secs_f64(p.max(0.)))
            .unwrap_or(state.start);
        match state.method {
            PlayMethod::Transcode => self.direct_after_conversion(&mut state, &tick, from),
            PlayMethod::DirectPlay => self.conversion_after_direct(&mut state, &tick, from),
        }
    }

    /// The viewer leaves: the server is told where they stopped, watched when it was the end.
    /// Waits for the last reports a few seconds at most. Whether they all went. A download's play
    /// whose server did not take its end in time leaves it to the journal, as the desktop does on
    /// quitting: the app may be gone before the server answers.
    pub fn finish(&self, tick: PlayerTick) -> bool {
        let (reporting, begun) = {
            let mut state = self.state();
            state.left = true;
            (state.reporting.take(), state.begun)
        };
        let sent = match reporting {
            None => true,
            Some(reporting) => {
                let unsent = reporting.unsent();
                let sent = wait(reporting.finish(&tick), LAST_REPORTS_WAIT);
                if !sent {
                    unsent.keep();
                }
                sent
            }
        };
        if let Reach::Download {
            downloads,
            local,
            held,
            ..
        } = &self.reach
        {
            // The download knows where the viewer left it before it may go: online, the server
            // was told, and a run without it would decide on the play before (#299).
            if begun && let Some(position) = tick.position {
                let ended = tick.ended || watched(position, tick.duration);
                let _ = downloads.played(
                    local.manifest.item(),
                    Duration::from_secs_f64(position.max(0.)),
                    ended,
                    SystemTime::now(),
                );
            }
            held.lock().unwrap_or_else(PoisonError::into_inner).take();
        }
        sent
    }

    /// The episode after this one, in its season, else the first of the next season, as the
    /// desktop's series page has it: what the end of an episode offers, when the player stopped at `position` of `duration` seconds. None for a
    /// film, the last episode, or a stream cut short before the end. A download's, offline or when
    /// the server does not answer in time, is the next downloaded one (`Downloads::next_episode`).
    pub fn next_episode(&self, position: f64, duration: f64) -> Option<NextEpisode> {
        if !reached_the_end(position, duration) {
            return None;
        }
        let episode = self.episode.as_ref()?;
        let offered = |next: Episode| NextEpisode {
            id: next.item.id.0.clone(),
            label: episode_label(&next),
            version: kept_version(&self.source, &next.versions).map(|v| v.id.0.clone()),
        };
        let downloaded = match &self.reach {
            // Offline, nothing is asked of the server: the next one is a download.
            Reach::Download {
                downloads,
                online: false,
                ..
            } => return downloads.next_episode(episode).map(offered),
            Reach::Download { downloads, .. } => Some(downloads),
            Reach::Server | Reach::Trailer => None,
        };
        // Not Next Up, which the server may not have updated yet, the stop being reported now.
        // Asked off this thread and waited for a moment only: a server that stopped answering
        // is as good as none, and a download's next one is then a download.
        let (said, answer) = mpsc::channel();
        let (server, asked) = (self.server.clone(), episode.clone());
        std::thread::spawn(move || {
            let _ = said.send(following(&*server, &asked));
        });
        match answer.recv_timeout(NEXT_WAIT) {
            Ok(Ok(next)) => next
                .filter(|next| next.item.id != episode.item.id)
                .map(offered),
            _ => downloaded?.next_episode(episode).map(offered),
        }
    }
}

impl Playing {
    /// The playback of the download `local`: its file, its subtitles and its segments, from its
    /// folder. `opened`: the server opened a session for it and said where the viewer stopped,
    /// and it is told of the play; none, the play is an offline one, which asks nothing of it.
    /// Offline, the viewer resumes where the last offline play left them, else as downloaded.
    pub(crate) fn download(
        server: Arc<dyn MediaServer>,
        local: Local,
        downloads: Arc<Downloads>,
        opened: Option<Opened>,
    ) -> Result<Playing, MobileError> {
        let journal = downloads.journal();
        let item = local.manifest.item().clone();
        // The poster kept with the download: the film's, or the series'.
        let (title, mut resume, versions, episode, year, poster) = match &local.manifest.title {
            Snapshot::Film(detail) => (
                detail.film.title.clone(),
                detail.film.resume,
                detail.versions.clone(),
                None,
                detail.film.year,
                detail.film.poster.clone(),
            ),
            Snapshot::Episode(episode, series) => (
                episode_title(episode),
                episode.item.resume,
                episode.versions.clone(),
                Some((**episode).clone()),
                None,
                series.series.poster.clone(),
            ),
        };
        let mut source = versions
            .into_iter()
            .find(|version| version.id == local.manifest.source)
            .ok_or_else(|| MobileError::Refused {
                why: "This download cannot be played. Download it again.".into(),
            })?;
        let session = match opened {
            Some(opened) => {
                resume = opened.resume;
                // The server's tracks are the viewer's last ones, from any device.
                if let Some(now) = opened.versions.iter().find(|v| v.id == source.id) {
                    source.default_audio = now.default_audio;
                    source.default_subtitle = now.default_subtitle;
                }
                Some(opened.session)
            }
            None => {
                // A journal that cannot be read gives no position: the file plays all the same.
                let journaled = journal
                    .plays()
                    .ok()
                    .and_then(|plays| plays.into_iter().find(|play| play.item == item));
                if let Some(play) = journaled {
                    resume = Some(play.position).filter(|position| !position.is_zero());
                }
                None
            }
        };
        let online = session.is_some();
        let (heading, line) = heading(&title, year, episode.as_ref(), &source);
        let playback =
            local.playback(session.unwrap_or_else(|| PlaySessionId(OFFLINE_SESSION.into())));
        let shown = (source.default_audio, source.default_subtitle.flatten());
        // A download's file and subtitles are paths on the phone: nothing to ask.
        let landed = Landed::as_given(&playback);
        Ok(Playing {
            server,
            reach: Reach::Download {
                held: Mutex::new(Some(downloads.hold(&item))),
                local: Box::new(local),
                downloads,
                journal,
                online,
            },
            title,
            heading,
            line,
            poster,
            resume: resume.map(|r| r.as_secs_f64()).filter(|r| *r > 0.),
            episode,
            source,
            state: Mutex::new(State {
                playback,
                landed,
                method: PlayMethod::DirectPlay,
                quality: None,
                cap: None,
                direct_failed: false,
                remote: false,
                conversion_failed: false,
                drawn: None,
                tracks_seen: false,
                start: Duration::ZERO,
                reporting: None,
                opened_at: Instant::now(),
                loaded_at: None,
                cannot: false,
                begun: false,
                left: false,
                ended: false,
                shown,
                trickplay: None,
            }),
        })
    }

    /// The conversion of a quality chosen did not play: the file itself, unless it did not play
    /// either, or is another host's. Each time: a quality chosen after one that failed is the
    /// viewer's, and the file played meanwhile.
    fn direct_after_conversion(
        &self,
        state: &mut State,
        tick: &PlayerTick,
        from: Duration,
    ) -> Step {
        state.cannot = true;
        if state.direct_failed || state.remote {
            return Step::CannotPlay;
        }
        let opened = match self.server.play(&state.playback.film, &self.source.id) {
            Ok(opened) if !opened.remote => opened,
            Ok(_) => return Step::CannotPlay,
            Err(error) => {
                eprintln!("bobine: the server does not give the film: {error}");
                return failing(error);
            }
        };
        state.cannot = false;
        state.conversion_failed = true;
        state.method = PlayMethod::DirectPlay;
        state.quality = None;
        state.cap = None;
        state.drawn = None;
        self.swap(state, opened, tick, from);
        Step::Reload {
            from: from.as_secs_f64(),
        }
    }

    /// The file did not play: the server's conversion, under the cap chosen if one was; once.
    fn conversion_after_direct(
        &self,
        state: &mut State,
        tick: &PlayerTick,
        from: Duration,
    ) -> Step {
        state.cannot = true;
        if state.conversion_failed {
            return Step::CannotPlay;
        }
        let request = conversion(
            &state.playback.film,
            &self.source,
            state.shown,
            from,
            state.quality,
        );
        match self.server.transcode(&request) {
            Ok(converted) => {
                state.cannot = false;
                state.drawn = drawn(request.subtitle_track, &converted);
                state.method = PlayMethod::Transcode;
                state.cap = state.quality;
                state.direct_failed = true;
                self.swap(state, converted, tick, from);
                Step::Reload {
                    from: from.as_secs_f64(),
                }
            }
            Err(error) => {
                eprintln!("bobine: the server does not convert the film: {error}");
                // The file may well play: the server is what failed.
                failing(error)
            }
        }
    }

    /// The player opens `opened` from `from`: its addresses land first, then the reports of the
    /// stream it leaves end (the server stopping its conversion), and the new one's follow.
    fn swap(&self, state: &mut State, opened: Playback, tick: &PlayerTick, from: Duration) {
        let landed = Landed::of(&*self.server, &opened);
        let previous = state.reporting.take().map(|r| r.finish(tick));
        state.landed = landed;
        state.playback = opened;
        state.start = from;
        state.ended = false;
        // After the landing, which the wait for the server does not count.
        state.opened_at = Instant::now();
        state.loaded_at = None;
        let base = self.base(state);
        state.reporting = Some(Reporting::to_after(self.to(), base, previous));
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn downloaded(&self) -> bool {
        matches!(self.reach, Reach::Download { .. })
    }

    fn trailer(&self) -> bool {
        matches!(self.reach, Reach::Trailer)
    }

    /// Where the reports go.
    fn to(&self) -> To {
        match &self.reach {
            // A trailer's playback starts no reports ([`Playing::begin`]): nothing reaches here.
            Reach::Server | Reach::Trailer => To::Server(self.server.clone()),
            Reach::Download {
                journal,
                online: true,
                ..
            } => To::ServerOrJournal(self.server.clone(), journal.clone()),
            Reach::Download { journal, .. } => To::Journal(journal.clone()),
        }
    }

    /// What every report of the playback says, from where it starts.
    fn base(&self, state: &State) -> PlaybackReport {
        PlaybackReport {
            session: state.playback.session.clone(),
            film: state.playback.film.clone(),
            source: state.playback.source.clone(),
            position: state.start,
            paused: false,
            audio_track: state.shown.0,
            subtitle_track: state.shown.1,
            method: state.method,
        }
    }

    /// The server's indexes of the file's own subtitles, in the file's order.
    fn embedded_subtitles(&self) -> impl Iterator<Item = i32> + '_ {
        self.source
            .subtitles
            .iter()
            .filter(|t| !t.external)
            .map(|t| t.index)
    }

    /// The server's indexes of the tracks `tick` says mpv shows. A conversion holds only the
    /// audio asked, and none of the file's subtitles.
    fn shown(&self, state: &State, tick: &PlayerTick) -> (Option<i32>, Option<i32>) {
        let converted = state.method == PlayMethod::Transcode;
        let audio = match tick.audio {
            Some(n) if !converted => self.source.audio.get(n as usize).map(|t| t.index),
            _ => None,
        }
        .or(state.shown.0);
        let subtitle = match (tick.external_subtitle, tick.subtitle) {
            (Some(index), _) => Some(index),
            (None, Some(n)) if !converted => self.embedded_subtitles().nth(n as usize),
            // Drawn into the picture by the server, it is shown until the viewer picks another.
            (None, None) if converted => state.drawn,
            _ => None,
        };
        (audio, subtitle)
    }
}

/// Where mpv opens a playback's addresses, the token taken out: the stream's, and each subtitle
/// file's by its index.
struct Landed {
    stream: String,
    subtitles: Vec<(i32, String)>,
}

impl Landed {
    /// A playback of the server: each address where the server's own redirects lead (mpv follows
    /// none, as it would take the token's header to another host). All asked at once, the player
    /// waiting [`LANDING_WAIT`] at most: an address with no answer by then stays as it is.
    fn of(server: &dyn MediaServer, playback: &Playback) -> Landed {
        let until = Instant::now() + LANDING_WAIT;
        let subtitles: Vec<_> = playback
            .external_subtitles
            .iter()
            .filter(|external| has_token(&external.url))
            .collect();
        let addresses: Vec<String> = std::iter::once(&playback.stream)
            .chain(subtitles.iter().map(|external| &external.url))
            .map(|url| without_token(url.expose_for_player()).0)
            .collect();
        let mut landed = std::thread::scope(|scope| {
            let asked: Vec<_> = addresses
                .iter()
                .map(|address| scope.spawn(move || server.landing(address, until)))
                .collect();
            asked
                .into_iter()
                .zip(&addresses)
                .map(|(asked, address)| asked.join().unwrap_or_else(|_| address.clone()))
                .collect::<Vec<_>>()
        })
        .into_iter();
        Landed {
            stream: landed.next().unwrap_or_default(),
            subtitles: subtitles
                .iter()
                .map(|external| external.index)
                .zip(landed)
                .collect(),
        }
    }

    /// A download's: its paths as they are.
    fn as_given(playback: &Playback) -> Landed {
        let given = |url: &StreamUrl| without_token(url.expose_for_player()).0;
        Landed {
            stream: given(&playback.stream),
            subtitles: playback
                .external_subtitles
                .iter()
                .map(|external| (external.index, given(&external.url)))
                .collect(),
        }
    }
}

/// What a step is when the server failed to answer `error`.
fn failing(error: ProviderError) -> Step {
    match error {
        ProviderError::Unreachable(_) => Step::Unreachable,
        ProviderError::SessionExpired => Step::SignedOut,
        _ => Step::CannotPlay,
    }
}

/// The subtitle `asked` of the conversion `playback`, when it comes as no file: the server draws
/// it into the picture.
fn drawn(asked: Option<i32>, playback: &Playback) -> Option<i32> {
    asked.filter(|index| {
        !playback
            .external_subtitles
            .iter()
            .any(|e| e.index == *index)
    })
}

/// What the server is asked to convert: `source` of `film` from `start`, with the audio and the
/// subtitle `shown`, under `cap`. The subtitle only when it is one of the file's own, which the
/// server extracts or draws, as the desktop asks it (`transcode_request`): a subtitle file stays
/// beside the conversion.
fn conversion(
    film: &ItemId,
    source: &MediaSource,
    shown: (Option<i32>, Option<i32>),
    start: Duration,
    cap: Option<u64>,
) -> TranscodeRequest {
    TranscodeRequest {
        film: film.clone(),
        source: source.id.clone(),
        start,
        audio_track: shown.0,
        subtitle_track: shown.1.filter(|index| {
            source
                .subtitles
                .iter()
                .any(|t| t.index == *index && !t.external)
        }),
        max_bitrate: cap,
    }
}

/// The title over the player and the line under it but for how it plays, as the desktop's:
/// `1998 · 4K HDR10` for a film, `S2 · E1 · Low Water · 1080p` under the series for an episode.
fn heading(
    title: &str,
    year: Option<i32>,
    episode: Option<&Episode>,
    source: &MediaSource,
) -> (String, Vec<String>) {
    let (heading, mut line) = match episode {
        Some(episode) => (episode.series_title.clone(), vec![episode_label(episode)]),
        None => (
            title.to_owned(),
            year.map(|y| y.to_string()).into_iter().collect(),
        ),
    };
    line.push(labels::version(source));
    (heading, line)
}

/// Why a playback did not open: a server out of reach said apart from a refusal, since trying
/// again may do.
fn opening(error: ProviderError) -> MobileError {
    match error {
        ProviderError::Unreachable(_) => {
            if let Some(detail) = crate::detail(&error) {
                crate::logged(&detail);
            }
            MobileError::Unreachable {
                why: crate::said(&error),
            }
        }
        error => error.into(),
    }
}

/// `S2 · E2 · Bell Tower`.
fn episode_label(episode: &Episode) -> String {
    let mut parts = Vec::new();
    if let Some(season) = episode.season_number {
        parts.push(format!("S{season}"));
    }
    if let Some(number) = episode.number {
        parts.push(format!("E{number}"));
    }
    parts.push(episode.item.title.clone());
    parts.join(" · ")
}

/// `Tidewater · S2 · E1 · Low Water`.
fn episode_title(episode: &Episode) -> String {
    format!("{} · {}", episode.series_title, episode_label(episode))
}

fn is_token_key(key: &str) -> bool {
    key.eq_ignore_ascii_case("ApiKey") || key.eq_ignore_ascii_case("api_key")
}

/// Whether the address carries our token: the server's own.
fn has_token(url: &StreamUrl) -> bool {
    without_token(url.expose_for_player()).1.is_some()
}

/// The address without its token, and the token it carried.
fn without_token(url: &str) -> (String, Option<String>) {
    let Some((path, query)) = url.split_once('?') else {
        return (url.to_owned(), None);
    };
    let mut token = None;
    let kept: Vec<&str> = query
        .split('&')
        .filter(|pair| {
            let (key, value) = pair.split_once('=').unwrap_or((pair, ""));
            if is_token_key(key) {
                token = Some(percent_decoded(value));
                false
            } else {
                true
            }
        })
        .collect();
    let url = match kept.is_empty() {
        true => path.to_owned(),
        false => format!("{path}?{}", kept.join("&")),
    };
    (url, token)
}

fn percent_decoded(value: &str) -> String {
    let bytes = value.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        let hex = |b: u8| (b as char).to_digit(16);
        match bytes[i] {
            b'%' if i + 2 < bytes.len() => match (hex(bytes[i + 1]), hex(bytes[i + 2])) {
                (Some(high), Some(low)) => {
                    out.push((high * 16 + low) as u8);
                    i += 3;
                    continue;
                }
                _ => out.push(b'%'),
            },
            byte => out.push(byte),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// The qualities a film of the server can start at under Original, in bits per second: what the
/// Settings page offers for Wi-Fi and for mobile data (#241), the player's own list.
#[uniffi::export]
pub fn quality_caps() -> Vec<u64> {
    quality::CAPS.to_vec()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_settings_offer_the_players_qualities() {
        assert_eq!(quality_caps(), quality::CAPS.to_vec());
        assert!(quality_caps().contains(&8_000_000));
    }
    use bobine_core::downloads::Disk;
    use bobine_core::fake::FakeServer;
    use std::path::Path;

    struct Roomy;

    impl Disk for Roomy {
        fn free(&self, _path: &Path) -> std::io::Result<u64> {
            Ok(1 << 40)
        }
    }

    /// The episodes `ids` of the fake server's first series, downloaded whole.
    fn downloaded(dir: &Path, server: &FakeServer, ids: &[&str]) -> Arc<Downloads> {
        let downloads =
            Arc::new(Downloads::open(dir, Arc::new(server.clone()), Arc::new(Roomy)).unwrap());
        for id in ids {
            let Title::Episode(episode) = server.title(&ItemId((*id).into())).unwrap() else {
                panic!("an episode");
            };
            let source = episode.versions[0].id.clone();
            downloads.queue_episode(&episode, &source).unwrap();
        }
        downloads.run();
        downloads
    }

    /// The download of `id` playing, offline, or online in a session the server opened.
    fn play_download(
        server: &FakeServer,
        downloads: &Arc<Downloads>,
        id: &str,
        online: bool,
    ) -> Playing {
        let local = downloads.local(&ItemId(id.into())).unwrap();
        let opened = online.then(|| Opened {
            session: PlaySessionId("session-1".into()),
            resume: None,
            versions: Vec::new(),
        });
        Playing::download(Arc::new(server.clone()), local, downloads.clone(), opened).unwrap()
    }

    /// The end of an episode of 48 minutes.
    const END: (f64, f64) = (2879., 2880.);

    #[test]
    fn a_download_left_midway_online_stays_on_a_run_without_the_server() {
        let dir = tempfile::tempdir().unwrap();
        let server = FakeServer::new(1, true);
        let id = "series-0-s1-e1";
        let item = ItemId(id.into());
        let downloads = downloaded(dir.path(), &server, &[id]);
        let day = Duration::from_secs(24 * 60 * 60);
        // Watched a month ago.
        server
            .set_user_data(
                &item,
                &bobine_core::provider::UserData {
                    position: Duration::ZERO,
                    played: true,
                    play_count: 1,
                    last_played: Some(SystemTime::now() - 30 * day),
                },
            )
            .unwrap();
        downloads.sync().unwrap();

        // Started again from its file, the server there, and left at 20 minutes.
        let playing = play_download(&server, &downloads, id, true);
        playing.begin(0.);
        assert!(playing.finish(PlayerTick {
            loaded: true,
            position: Some(1200.),
            paused: true,
            seeks: 0,
            duration: END.1,
            ended: false,
            failed: false,
            picture: true,
            tracks_known: false,
            audio: None,
            subtitle: None,
            external_subtitle: None,
        }));
        // The next run finds no server.
        server.state.lock().unwrap().unreachable = true;
        assert!(
            downloads
                .remove_watched(7 * day, SystemTime::now())
                .unwrap()
                .is_empty()
        );
        assert!(downloads.local(&item).is_some());
    }

    #[test]
    fn the_next_downloaded_episode_is_offered_offline() {
        let dir = tempfile::tempdir().unwrap();
        let server = FakeServer::new(1, true);
        let downloads = downloaded(
            dir.path(),
            &server,
            &["series-0-s1-e2", "series-0-s1-e3", "series-0-s2-e1"],
        );
        let asked = server.asked().len();
        let playing = play_download(&server, &downloads, "series-0-s1-e3", false);
        assert_eq!(playing.next_episode(1200., END.1), None, "before the end");
        // Across the end of its season.
        let next = playing
            .next_episode(END.0, END.1)
            .expect("the next one offered");
        assert_eq!(next.id, "series-0-s2-e1");
        assert!(next.label.starts_with("S2 · E1 · "), "{}", next.label);
        assert_eq!(
            play_download(&server, &downloads, "series-0-s1-e2", false)
                .next_episode(END.0, END.1)
                .map(|next| next.id)
                .as_deref(),
            Some("series-0-s1-e3")
        );
        assert_eq!(server.asked().len(), asked, "the server was asked");
        // The last one on the phone: nothing follows it.
        let last = play_download(&server, &downloads, "series-0-s2-e1", false);
        assert_eq!(last.next_episode(END.0, END.1), None);
    }

    #[test]
    fn a_silent_server_at_the_end_of_an_episode_offers_the_downloaded_next() {
        let dir = tempfile::tempdir().unwrap();
        let server = FakeServer::new(1, true);
        let downloads = downloaded(dir.path(), &server, &["series-0-s1-e1", "series-0-s1-e2"]);
        let playing = play_download(&server, &downloads, "series-0-s1-e1", true);
        // Online, the server says which episode follows.
        assert_eq!(
            playing
                .next_episode(END.0, END.1)
                .map(|next| next.id)
                .as_deref(),
            Some("series-0-s1-e2")
        );
        // Then it stops answering: every call waits for it, a while.
        let state = server.state.clone();
        let (holding, held) = std::sync::mpsc::channel();
        let silence = std::thread::spawn(move || {
            let _silent = state.lock().unwrap();
            holding.send(()).unwrap();
            std::thread::sleep(Duration::from_secs(8));
        });
        held.recv().unwrap();
        let asked = Instant::now();
        let next = playing.next_episode(END.0, END.1);
        let waited = asked.elapsed();
        assert!(waited < Duration::from_millis(4_500), "waited {waited:?}");
        assert_eq!(next.map(|next| next.id).as_deref(), Some("series-0-s1-e2"));
        silence.join().unwrap();
    }

    #[test]
    fn a_download_shows_the_poster_kept_with_it_offline() {
        let dir = tempfile::tempdir().unwrap();
        let server = FakeServer::new(1, true);
        let downloads = downloaded(dir.path(), &server, &["series-0-s1-e1"]);
        let asked = server.asked().len();
        let playing = play_download(&server, &downloads, "series-0-s1-e1", false);
        let poster = playing.poster().expect("the download has no poster");
        assert!(!poster.is_empty());
        assert_eq!(server.asked().len(), asked, "the server was asked");
    }

    #[test]
    fn the_token_is_taken_out_of_an_address() {
        let (url, token) =
            without_token("http://media.invalid/Videos/1/stream?static=true&ApiKey=tok%2D1&x=2");
        assert_eq!(url, "http://media.invalid/Videos/1/stream?static=true&x=2");
        assert_eq!(token.as_deref(), Some("tok-1"));
        let (url, token) = without_token("http://media.invalid/Sub/3/Stream.srt?api_key=t");
        assert_eq!(url, "http://media.invalid/Sub/3/Stream.srt");
        assert_eq!(token.as_deref(), Some("t"));
        assert_eq!(without_token("https://other.invalid/s.srt").1, None);
    }
}
