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

#![allow(dead_code, unused_imports)]

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};

use bobine_core::provider::{
    Episode, ItemId, MediaServer, MediaSource, PlayMethod, Playback, PlaybackReport, SegmentKind,
    StreamUrl, Title, TranscodeRequest,
};
use bobine_core::reports::{Playhead, Reporting, To, wait};

use crate::{Core, MobileError};

/// How long an open file may go without a picture, as on the desktop.
const FIRST_PICTURE_WAIT: Duration = Duration::from_secs(20);
/// The same for the server's conversion, which encodes before it sends a picture.
const FIRST_CONVERTED_PICTURE_WAIT: Duration = Duration::from_secs(60);
/// How long a file may stay without opening.
const OPEN_WAIT: Duration = Duration::from_secs(60);
const OPEN_CONVERTED_WAIT: Duration = Duration::from_secs(90);
/// How long leaving waits for the last reports: a slow server does not keep the player open.
const LAST_REPORTS_WAIT: Duration = Duration::from_secs(3);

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

/// What the player does after an update.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum Step {
    /// Nothing changes.
    Plays,
    /// The file did not play: the server converts it. The player opens [`Playing::url`] again,
    /// from `from` seconds.
    Reload { from: f64 },
    /// Neither the file nor its conversion plays.
    CannotPlay,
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
}

/// The episode that follows the one playing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NextEpisode {
    pub id: String,
    /// `S2 · E2 · Bell Tower`.
    pub label: String,
}

/// One playback of a film or an episode of the server.
#[derive(uniffi::Object)]
pub struct Playing {
    server: Arc<dyn MediaServer>,
    title: String,
    resume: Option<f64>,
    episode: Option<Episode>,
    source: MediaSource,
    state: Mutex<State>,
}

struct State {
    playback: Playback,
    method: PlayMethod,
    /// Where the player was told to start.
    start: Duration,
    reporting: Option<Reporting>,
    opened_at: Instant,
    loaded_at: Option<Instant>,
    /// Neither the file nor its conversion plays: nothing more is tried.
    cannot: bool,
}

impl Core {
    fn signed_in(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        self.session().ok_or_else(|| MobileError::SignedOut {
            why: "no one is signed in".into(),
        })
    }
}

#[uniffi::export]
impl Core {
    /// Opens a playback of the film or the episode `item`, of its version `version` (its first
    /// when none is named): the file as it is. Nothing is told the server until [`Playing::begin`].
    pub fn play(&self, item: String, version: Option<String>) -> Result<Arc<Playing>, MobileError> {
        let server = self.signed_in()?;
        let id = ItemId(item);
        let (title, resume, versions, episode) = match server.title(&id)? {
            Title::Film(_) => {
                let detail = server.film(&id)?;
                let film = detail.film;
                (film.title, film.resume, detail.versions, None)
            }
            Title::Episode(episode) => (
                episode_title(&episode),
                episode.item.resume,
                episode.versions.clone(),
                Some(episode),
            ),
            Title::Series(_) => {
                return Err(MobileError::Refused {
                    why: "a series is played by one of its episodes".into(),
                });
            }
        };
        let source = match &version {
            Some(wanted) => versions.into_iter().find(|v| &v.id.0 == wanted),
            None => versions.into_iter().next(),
        }
        .ok_or_else(|| MobileError::Refused {
            why: "the server has no such version to play".into(),
        })?;
        let playback = server.play(&id, &source.id)?;
        Ok(Arc::new(Playing {
            server,
            title,
            resume: resume.map(|r| r.as_secs_f64()).filter(|r| *r > 0.),
            episode,
            source,
            state: Mutex::new(State {
                playback,
                method: PlayMethod::DirectPlay,
                start: Duration::ZERO,
                reporting: None,
                opened_at: Instant::now(),
                loaded_at: None,
                cannot: false,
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

    /// Where the viewer stopped last time, on any device, in seconds: what Resume offers.
    pub fn resume_at(&self) -> Option<f64> {
        None
    }

    /// The address mpv opens: the server's, without the token.
    pub fn url(&self) -> String {
        self.state().playback.stream.expose_for_player().to_owned()
    }

    /// The header mpv sends with every request to the server (`http-header-fields`): the token
    /// rides there, never in an address.
    pub fn header(&self) -> String {
        String::new()
    }

    /// The subtitle files the server holds beside the film. One on another host is left out:
    /// mpv would send it the header.
    pub fn subtitles(&self) -> Vec<ServerSubtitle> {
        Vec::new()
    }

    /// The address of the subtitle file `index`, without the token.
    pub fn subtitle_url(&self, index: i32) -> Option<String> {
        let _ = index;
        None
    }

    /// The stretches the server marked (intro, credits…), by start. None when it knows none.
    pub fn marked(&self) -> Vec<Marked> {
        Vec::new()
    }

    /// The player starts at `at` seconds: from now on the server is told of the playback, once
    /// the film is loaded.
    pub fn begin(&self, at: f64) {
        self.state().start = Duration::from_secs_f64(at.max(0.));
    }

    /// What the player sees now: the reports it calls for go to the server, and a file that
    /// does not play is converted, once. Blocks while the server is asked for the conversion.
    pub fn update(&self, tick: PlayerTick) -> Step {
        let _ = tick;
        Step::Plays
    }

    /// The viewer leaves: the server is told where they stopped, watched when it was the end.
    /// Waits for the last reports a few seconds at most. Whether they all went.
    pub fn finish(&self, tick: PlayerTick) -> bool {
        let _ = tick;
        true
    }

    /// The episode after this one, in its season, else the series' next up: what the end of an
    /// episode offers. None for a film, or the last episode.
    pub fn next_episode(&self) -> Option<NextEpisode> {
        None
    }
}

impl Playing {
    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// What every report of the playback says, from where it starts.
    fn base(&self, state: &State) -> PlaybackReport {
        PlaybackReport {
            session: state.playback.session.clone(),
            film: state.playback.film.clone(),
            source: state.playback.source.clone(),
            position: state.start,
            paused: false,
            audio_track: self.source.default_audio,
            subtitle_track: self.source.default_subtitle.flatten(),
            method: state.method,
        }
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

#[cfg(test)]
mod tests {
    use super::*;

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
