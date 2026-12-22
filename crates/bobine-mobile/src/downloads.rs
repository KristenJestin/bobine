//! Downloads on the phone (#149): the desktop's engine (`bobine_core::downloads`: the queue on
//! disk, one download at a time, the free-space check, resume, the offline journal and its sync)
//! behind records the app's screens and workers use. Nothing here is the engine's own logic.
//!
//! The app hands the folder (its `getExternalFilesDir`, data the system never clears) once; each
//! account's downloads live under it as on the desktop. The engine is opened for the session the
//! core holds, and again when that session changes (a sign-in). No record carries an address or
//! the token: a row names a poster by its path in the download's folder.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::{Duration, SystemTime};

use bobine_core::downloads::{
    Disk, Download, DownloadError, Downloads, Halt, OfflinePlay, Snapshot, State, Statvfs,
    image_name,
};
use bobine_core::images;
use bobine_core::provider::{ItemId, MediaServer, MediaSourceId, ProviderError, Title};

use crate::{Core, MobileError};

/// Where a download is, as its row says it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum DownloadState {
    Queued,
    Downloading,
    /// Paused by the viewer, by a full disk or for lack of room: `why` says which.
    Paused {
        why: String,
    },
    Done,
    Failed {
        why: String,
    },
}

/// One download, as the Downloads page and a title's button show it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DownloadRow {
    /// The film's or the episode's id.
    pub id: String,
    pub title: String,
    /// A film's year; an episode's `S1 · E2`.
    pub caption: Option<String>,
    /// An episode's series and season, to group the page by: none for a film.
    pub series: Option<String>,
    pub series_title: Option<String>,
    pub season: Option<u32>,
    pub episode: Option<u32>,
    pub state: DownloadState,
    /// The bytes on the phone so far.
    pub received: u64,
    /// The file's size, when the server said it.
    pub size: Option<u64>,
    /// The poster kept with the download, as a path in its folder, once it is there.
    pub poster: Option<String>,
    pub watched: bool,
    /// No longer on the server: kept, and it still plays.
    pub gone: bool,
    /// The server holds a newer file.
    pub update: bool,
}

/// The Downloads page: every download in the order of the queue, what they weigh and what is
/// left free on the disk that holds them.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DownloadsPage {
    pub rows: Vec<DownloadRow>,
    pub used: u64,
    pub free: u64,
}

/// How a run of the queue ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RunEnd {
    /// Nothing is left to download, or what is left waits for the viewer (paused, failed).
    Finished,
    /// The server could not be reached: what it cut is queued again, for when the network is back.
    Waiting,
    /// The run was stopped (`RunStop`).
    Stopped,
}

/// What stops one run of the queue.
#[derive(Debug, Default, uniffi::Object)]
pub struct RunStop(AtomicBool);

#[uniffi::export]
impl RunStop {
    #[uniffi::constructor]
    pub fn new() -> Arc<RunStop> {
        Arc::new(RunStop::default())
    }

    pub fn stop(&self) {
        self.0.store(true, Ordering::SeqCst);
    }
}

/// The phone's downloads, over the core's session: one per app.
#[derive(uniffi::Object)]
pub struct Downloader {
    core: Mutex<Arc<Core>>,
    folder: PathBuf,
    disk: Arc<dyn Disk>,
    opened: Mutex<Opened>,
}

/// The engine, and the session it was opened for.
type Opened = Option<(Arc<dyn MediaServer>, Arc<Downloads>)>;

fn disk(error: std::io::Error) -> MobileError {
    MobileError::Refused {
        why: format!("the downloads cannot be written: {}", error.kind()),
    }
}

impl From<DownloadError> for MobileError {
    fn from(error: DownloadError) -> MobileError {
        match error {
            DownloadError::Server(error) => error.into(),
            error => MobileError::Refused {
                why: error.to_string(),
            },
        }
    }
}

fn state(state: &State) -> DownloadState {
    match state {
        State::Queued => DownloadState::Queued,
        State::Downloading => DownloadState::Downloading,
        State::Paused(halt) => DownloadState::Paused {
            why: match halt {
                Halt::Asked => "Paused",
                Halt::DiskFull => "Disk full",
                Halt::NoRoom => "Not enough space",
            }
            .into(),
        },
        State::Done => DownloadState::Done,
        State::Failed(why) => DownloadState::Failed { why: why.clone() },
    }
}

/// A download as its row shows it, its poster looked for in `folder`.
fn row(download: &Download, folder: &Path) -> DownloadRow {
    let manifest = &download.manifest;
    let (film, poster) = match &manifest.title {
        Snapshot::Film(film) => (&film.film, film.film.poster.clone()),
        Snapshot::Episode(episode, series) => (&episode.item, series.series.poster.clone()),
    };
    let poster = poster
        .map(|poster| folder.join(image_name(&poster, images::POSTER)))
        .filter(|path| path.is_file())
        .map(|path| path.to_string_lossy().into_owned());
    let mut row = DownloadRow {
        id: download.item.0.clone(),
        title: film.title.clone(),
        caption: film.year.map(|year| year.to_string()),
        series: None,
        series_title: None,
        season: None,
        episode: None,
        state: state(&manifest.state),
        received: download.received,
        size: manifest.size,
        poster,
        watched: film.watched,
        gone: manifest.gone,
        update: manifest.update,
    };
    if let Snapshot::Episode(episode, _) = &manifest.title {
        row.caption = match (episode.season_number, episode.number) {
            (Some(season), Some(number)) => Some(format!("S{season} · E{number}")),
            (None, Some(number)) => Some(format!("E{number}")),
            _ => None,
        };
        row.series = Some(episode.series.0.clone());
        row.series_title = Some(episode.series_title.clone());
        row.season = episode.season_number;
        row.episode = episode.number;
    }
    row
}

fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Downloader {
    /// The downloads under `folder` on a disk of the tests' choosing.
    pub fn on_disk(core: Arc<Core>, folder: PathBuf, disk: Arc<dyn Disk>) -> Arc<Downloader> {
        Arc::new(Downloader {
            core: Mutex::new(core),
            folder,
            disk,
            opened: Mutex::new(None),
        })
    }

    fn session(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        lock(&self.core).session().ok_or(MobileError::SignedOut {
            why: "no one is signed in".into(),
        })
    }

    /// The engine of the session signed in: the same one while the session is, and while it
    /// downloads for the same account under another session (the app restored it again while
    /// the worker ran), so that two engines never bring the same file.
    fn engine(&self) -> Result<Arc<Downloads>, MobileError> {
        let session = self.session()?;
        let mut opened = lock(&self.opened);
        if let Some((server, engine)) = opened.as_ref() {
            let same_account =
                server.server().id == session.server().id && server.user_id() == session.user_id();
            let busy = engine
                .list()
                .iter()
                .any(|download| download.manifest.state == State::Downloading);
            if Arc::ptr_eq(server, &session) || same_account && busy {
                return Ok(engine.clone());
            }
        }
        let engine = Arc::new(
            Downloads::open(&self.folder, session.clone(), self.disk.clone()).map_err(disk)?,
        );
        *opened = Some((session, engine.clone()));
        Ok(engine)
    }

    fn rows(&self, engine: &Downloads) -> Vec<DownloadRow> {
        engine
            .list()
            .iter()
            .map(|download| row(download, &engine.folder(&download.item)))
            .collect()
    }
}

#[uniffi::export]
impl Downloader {
    /// The downloads of the account signed in on `core`, under `folder`.
    #[uniffi::constructor]
    pub fn new(core: Arc<Core>, folder: String) -> Arc<Downloader> {
        Downloader::on_disk(core, PathBuf::from(folder), Arc::new(Statvfs))
    }

    /// Goes on with `core`, made afresh by the app.
    pub fn attach(&self, core: Arc<Core>) {
        *lock(&self.core) = core;
    }

    /// Every download, what they weigh and the space left. Signed out: none.
    pub fn page(&self) -> Result<DownloadsPage, MobileError> {
        let rows = match self.engine() {
            Ok(engine) => self.rows(&engine),
            Err(MobileError::SignedOut { .. }) => Vec::new(),
            Err(error) => return Err(error),
        };
        Ok(DownloadsPage {
            used: rows.iter().map(|row| row.received).sum(),
            free: self.disk.free(&self.folder).unwrap_or(0),
            rows,
        })
    }

    /// The download of a film or an episode, if there is one.
    pub fn status(&self, id: String) -> Result<Option<DownloadRow>, MobileError> {
        Ok(self
            .rows(&*self.engine()?)
            .into_iter()
            .find(|row| row.id == id))
    }

    /// Queues a film, `version` or its first one, when the server lets it be downloaded and the
    /// disk has room for it and the margin: else the refusal says how much is missing.
    pub fn download_film(&self, id: String, version: Option<String>) -> Result<(), MobileError> {
        let engine = self.engine()?;
        let film = self.session()?.film(&ItemId(id))?;
        let source = chosen(version, film.versions.first().map(|v| &v.id))?;
        if !film.downloadable {
            return Err(ProviderError::Forbidden.into());
        }
        Ok(engine.queue_film(&film, &source)?)
    }

    /// Queues an episode, like a film.
    pub fn download_episode(&self, id: String, version: Option<String>) -> Result<(), MobileError> {
        let engine = self.engine()?;
        let Title::Episode(episode) = self.session()?.title(&ItemId(id))? else {
            return Err(ProviderError::NotFound.into());
        };
        let source = chosen(version, episode.versions.first().map(|v| &v.id))?;
        if !episode.downloadable {
            return Err(ProviderError::Forbidden.into());
        }
        Ok(engine.queue_episode(&episode, &source)?)
    }

    /// Queues each episode of a season that can be downloaded, when the disk has room for them
    /// all: how many it queued.
    pub fn download_season(&self, series: String, season: String) -> Result<u32, MobileError> {
        let queued = self
            .engine()?
            .queue_season(&ItemId(series), &ItemId(season))?;
        Ok(u32::try_from(queued).unwrap_or(u32::MAX))
    }

    /// Does the queued downloads, one at a time, until none is left: what the download worker
    /// runs. A download the network cut is queued again, and `Waiting` says to try once the
    /// network is back.
    pub fn run(&self, stop: Arc<RunStop>) -> Result<RunEnd, MobileError> {
        let _ = stop;
        let engine = self.engine()?;
        engine.run();
        let failed: Vec<ItemId> = engine
            .list()
            .into_iter()
            .filter(|download| matches!(download.manifest.state, State::Failed(_)))
            .map(|download| download.item)
            .collect();
        if failed.is_empty() || !unreachable(self.session()?.libraries().err()) {
            return Ok(RunEnd::Finished);
        }
        for item in &failed {
            engine.resume(item).map_err(disk)?;
        }
        Ok(RunEnd::Waiting)
    }

    /// Pauses a download, the one running included: its part and its place are kept.
    pub fn pause(&self, id: String) -> Result<(), MobileError> {
        self.engine()?.pause(&ItemId(id)).map_err(disk)
    }

    /// Queues a paused or failed download again, at its place.
    pub fn resume(&self, id: String) -> Result<(), MobileError> {
        self.engine()?.resume(&ItemId(id)).map_err(disk)
    }

    /// Stops a download if it runs and deletes its folder.
    pub fn remove(&self, id: String) -> Result<(), MobileError> {
        self.engine()?.remove(&ItemId(id)).map_err(disk)
    }

    /// Keeps a play made while the server could not be reached, for the next sync to tell it:
    /// where the viewer stopped, or watched when they reached the end.
    pub fn record_play(
        &self,
        id: String,
        position_ms: u64,
        ended: bool,
    ) -> Result<(), MobileError> {
        let play = OfflinePlay {
            item: ItemId(id),
            // As the server keeps it: a title watched has no resume point.
            position: if ended {
                Duration::ZERO
            } else {
                Duration::from_millis(position_ms)
            },
            played: ended,
            play_count: u32::from(ended),
            at: SystemTime::now(),
            sending: None,
        };
        self.engine()?.journal().record(play).map_err(disk)
    }

    /// Tells the server the plays made offline (its own progress made since wins), then checks
    /// each download against it: what the sync worker runs. `false` when the server cannot be
    /// reached: what was not told waits for the next one.
    pub fn sync(&self) -> Result<bool, MobileError> {
        match self.engine()?.sync() {
            Ok(()) => Ok(true),
            Err(ProviderError::Unreachable(_)) => Ok(false),
            Err(error) => Err(error.into()),
        }
    }

    /// Whether the server answers: the app opens on the downloads when it does not.
    pub fn server_answers(&self) -> bool {
        match self.session() {
            Ok(session) => !unreachable(session.libraries().err()),
            Err(_) => false,
        }
    }
}

fn unreachable(error: Option<ProviderError>) -> bool {
    matches!(error, Some(ProviderError::Unreachable(_)))
}

/// The version asked for, else the title's first.
fn chosen(
    asked: Option<String>,
    first: Option<&MediaSourceId>,
) -> Result<MediaSourceId, MobileError> {
    asked
        .map(MediaSourceId)
        .or_else(|| first.cloned())
        .ok_or_else(|| ProviderError::NotFound.into())
}
