//! Downloads on the phone (#149): the desktop's engine (`bobine_core::downloads`: the queue on
//! disk, one download at a time, the free-space check, resume, the offline journal and its sync)
//! behind records the app's screens and workers use. Nothing here is the engine's own logic.
//!
//! The app hands the folder (its `getExternalFilesDir`, data the system never clears) once; each
//! account's downloads live under it as on the desktop. One engine per account for the whole
//! process, whatever session the core holds now: restored again, signed in again, or a core made
//! afresh, the engine goes on with the newest session of its account, so two engines never bring
//! the same file. No record carries an address or the token: a row names a poster by its path in
//! the download's folder.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError, mpsc};
use std::time::{Duration, SystemTime};

use bobine_core::downloads::{
    Disk, Download, DownloadError, Downloads, Halt, Local, OfflinePlay, Ran, Snapshot, State,
    Statvfs, image_name, left,
};
use bobine_core::images;
use bobine_core::provider::{
    Film, ImageRef, ItemId, MediaServer, MediaSourceId, ProviderError, Title,
};

use crate::labels;
use crate::play::Opened;
use crate::{Core, MobileError, Playing};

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
    /// The version downloaded.
    pub version: String,
    /// The version downloaded as the pages name it: `4K HDR10`, `1080p`.
    pub version_name: Option<String>,
    /// Its file is whole on the phone, and plays: also when what comes after it (subtitles,
    /// thumbnails, images) failed, or was cut, and while an update comes.
    pub playable: bool,
}

/// When a watched download goes by itself (#299): `days` left, 0 when it goes at the next check.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Leaving {
    pub id: String,
    pub days: u32,
}

/// The Downloads page: every download in the order of the queue, what they weigh and what is
/// left free on the disk that holds them.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DownloadsPage {
    pub rows: Vec<DownloadRow>,
    pub used: u64,
    pub free: u64,
}

/// A downloaded title's page, from what was kept with it: it opens with no network.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DownloadedTitle {
    pub id: String,
    /// The film's title, or the episode's.
    pub title: String,
    /// `2024 · 1h 50m` for a film; `Tidewater · S2 · E1` for an episode.
    pub caption: String,
    pub overview: Option<String>,
    /// The images kept with the download, as paths in its folder, once they are there.
    pub poster: Option<String>,
    pub backdrop: Option<String>,
    /// A film's logo, kept with it (#373): its page shows it in place of the title. An episode's
    /// page names the episode, never with its series' logo.
    pub logo: Option<String>,
    pub watched: bool,
}

/// How a run of the queue ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RunEnd {
    /// Nothing is left to download, or what is left waits for the viewer (paused, failed).
    Finished,
    /// The network or a failing server cut a download: it is queued again, its part kept, for
    /// when they are back.
    Waiting,
    /// The run was stopped (`RunStop`): the download it brought is queued again, nothing else
    /// started.
    Stopped,
}

/// What stops one run of the queue: the worker stops it when the system stops the work (the
/// Wi-Fi is gone, a time limit), and the transfer ends there, not later over mobile data.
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

/// The phone's downloads, over the core's session: one per process.
#[derive(uniffi::Object)]
pub struct Downloader {
    core: Mutex<Arc<Core>>,
    folder: PathBuf,
    disk: Arc<dyn Disk>,
    /// The engine of the account signed in.
    opened: Mutex<Option<Arc<Downloads>>>,
    /// How far the tests turned the clock forward: nothing in the app does.
    ahead: Mutex<Duration>,
}

fn disk(error: std::io::Error) -> MobileError {
    crate::logged(&format!(
        "the downloads cannot be written: {}",
        error.kind()
    ));
    MobileError::Refused {
        why: crate::said(&ProviderError::Write(error.kind())),
    }
}

impl From<DownloadError> for MobileError {
    fn from(error: DownloadError) -> MobileError {
        match error {
            DownloadError::Server(error) => error.into(),
            DownloadError::Disk(kind) => disk(kind.into()),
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
        State::Failed(why) => DownloadState::Failed { why: failure(why) },
    }
}

/// A download's failure, kept in the desktop's words in its manifest, as the phone says it.
fn failure(why: &str) -> String {
    let kinds = [
        ProviderError::InvalidAddress,
        ProviderError::NotAMediaServer,
        ProviderError::WrongCredentials,
        ProviderError::AccountDisabled,
        ProviderError::SessionExpired,
        ProviderError::Forbidden,
        ProviderError::NotFound,
        ProviderError::KeyringLocked,
        ProviderError::Write(std::io::ErrorKind::StorageFull),
    ];
    if let Some(kind) = kinds.iter().find(|kind| kind.to_string() == why) {
        return crate::said(kind);
    }
    if let Some(status) = why
        .strip_prefix("the server answered with HTTP status ")
        .and_then(|status| status.parse().ok())
    {
        return crate::said(&ProviderError::Server(status));
    }
    let with_detail = [
        ProviderError::Unreachable(String::new()),
        ProviderError::BadAnswer(String::new()),
        ProviderError::Write(std::io::ErrorKind::Other),
    ];
    for kind in &with_detail {
        let start = kind.to_string();
        let start = start.split(':').next().unwrap_or_default();
        if why.starts_with(start) {
            return crate::said(kind);
        }
    }
    if why.starts_with("the file came with ") {
        return "The file came incomplete. Download it again.".into();
    }
    let mut letters = why.chars();
    let mut said: String = letters
        .next()
        .map(|first| first.to_uppercase().chain(letters).collect())
        .unwrap_or_default();
    if !said.ends_with('.') {
        said.push('.');
    }
    said
}

/// A download as its row shows it, its poster looked for in `folder`, its last offline `play`
/// over it.
fn row(
    download: &Download,
    folder: &Path,
    playable: bool,
    play: Option<&OfflinePlay>,
) -> DownloadRow {
    let manifest = &download.manifest;
    let (film, poster, versions) = match &manifest.title {
        Snapshot::Film(film) => (&film.film, film.film.poster.clone(), &film.versions),
        Snapshot::Episode(episode, series) => (
            &episode.item,
            series.series.poster.clone(),
            &episode.versions,
        ),
    };
    let version_name = versions
        .iter()
        .find(|version| version.id == manifest.source)
        .map(labels::version);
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
        watched: watched(film, play),
        gone: manifest.gone,
        update: manifest.update,
        version: manifest.source.0.clone(),
        version_name,
        playable,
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

/// Watched on the server's last word, or by an offline play the sync has not told yet.
fn watched(film: &Film, play: Option<&OfflinePlay>) -> bool {
    let mut film = film.clone();
    left(&mut film, play);
    film.watched
}

/// A download's page, its images looked for in `folder`, its last offline `play` over it.
fn title(download: &Download, folder: &Path, play: Option<&OfflinePlay>) -> DownloadedTitle {
    let kept = |image: &Option<ImageRef>, width: u32| {
        image
            .as_ref()
            .map(|image| folder.join(image_name(image, width)))
            .filter(|path| path.is_file())
            .map(|path| path.to_string_lossy().into_owned())
    };
    match &download.manifest.title {
        Snapshot::Film(detail) => {
            let film = &detail.film;
            let mut caption: Vec<String> = film.year.iter().map(i32::to_string).collect();
            caption.extend(film.runtime.map(length));
            DownloadedTitle {
                id: film.id.0.clone(),
                title: film.title.clone(),
                caption: caption.join(" · "),
                overview: detail.overview.clone(),
                poster: kept(&film.poster, images::POSTER),
                backdrop: kept(&film.backdrop, images::BACKDROP),
                logo: kept(&detail.logo, images::LOGO),
                watched: watched(film, play),
            }
        }
        Snapshot::Episode(episode, series) => {
            let mut caption = vec![episode.series_title.clone()];
            caption.extend(episode.season_number.map(|season| format!("S{season}")));
            caption.extend(episode.number.map(|number| format!("E{number}")));
            DownloadedTitle {
                id: episode.item.id.0.clone(),
                title: episode.item.title.clone(),
                caption: caption.join(" · "),
                overview: episode.overview.clone(),
                poster: kept(&series.series.poster, images::POSTER),
                backdrop: kept(&series.series.backdrop, images::BACKDROP),
                logo: None,
                watched: watched(&episode.item, play),
            }
        }
    }
}

/// `1h 50m`, `45m`.
fn length(runtime: Duration) -> String {
    let minutes = runtime.as_secs() / 60;
    match minutes / 60 {
        0 => format!("{minutes}m"),
        hours => format!("{hours}h {}m", minutes % 60),
    }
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
            ahead: Mutex::new(Duration::ZERO),
        })
    }

    /// Turns the clock of the watched downloads' removal `ahead` (#299): a test's days pass.
    pub fn turn_clock(&self, ahead: Duration) {
        *lock(&self.ahead) = ahead;
    }

    fn now(&self) -> SystemTime {
        SystemTime::now() + *lock(&self.ahead)
    }

    /// The session of the core, restored from the vault (no request) when the core has none yet:
    /// a worker started with the app closed, or before the app's own restore ended.
    fn session(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        let core = lock(&self.core).clone();
        if let Some(session) = core.session() {
            return Ok(session);
        }
        core.restore()?;
        core.session().ok_or(MobileError::SignedOut {
            why: crate::NO_ONE.into(),
        })
    }

    /// The engine of the account signed in: one for the process, on the newest session of its
    /// account. Another account signed in opens its own; the last one's files stay on disk.
    fn engine(&self) -> Result<Arc<Downloads>, MobileError> {
        let session = self.session()?;
        let mut opened = lock(&self.opened);
        if let Some(engine) = opened.as_ref()
            && engine.serve(session.clone()).is_ok()
        {
            return Ok(engine.clone());
        }
        let engine =
            Arc::new(Downloads::open(&self.folder, session, self.disk.clone()).map_err(disk)?);
        *opened = Some(engine.clone());
        Ok(engine)
    }

    fn rows(&self, engine: &Downloads) -> Vec<DownloadRow> {
        let plays = offline_plays(engine);
        engine
            .list()
            .iter()
            .map(|download| {
                let playable = engine.local(&download.item).is_some();
                let play = plays.iter().find(|play| play.item == download.item);
                row(download, &engine.folder(&download.item), playable, play)
            })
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

    /// Goes on with `core`, made afresh by the app (its account file was damaged, or the first
    /// one was refused): the engine stays, on the session `core` holds.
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

    /// Queues the next `count` episodes of a series not watched and not on the phone, across its
    /// seasons, when the disk has room for them all: how many it queued (#283).
    pub fn download_next(&self, series: String, count: u32) -> Result<u32, MobileError> {
        let queued = self.engine()?.queue_next(&ItemId(series), count as usize)?;
        Ok(u32::try_from(queued).unwrap_or(u32::MAX))
    }

    /// Does the queued downloads, one at a time, until none is left or `stop` is: what the
    /// download worker runs. A download the network or a failing server cut is queued again, and
    /// `Waiting` says to try once they are back; a session the server ended is `SignedOut`, the
    /// download queued for the next sign-in. A run still ending (stopped a moment ago) is waited
    /// for: this one never says the queue finished while another holds it.
    pub fn run(&self, stop: Arc<RunStop>) -> Result<RunEnd, MobileError> {
        loop {
            match self.engine()?.run_until(&stop.0) {
                Ran::Finished => return Ok(RunEnd::Finished),
                Ran::Waiting => return Ok(RunEnd::Waiting),
                Ran::Halted => return Ok(RunEnd::Stopped),
                Ran::SignedOut => return Err(ProviderError::SessionExpired.into()),
                Ran::Busy if stop.0.load(Ordering::SeqCst) => return Ok(RunEnd::Stopped),
                Ran::Busy => std::thread::sleep(Duration::from_millis(200)),
            }
        }
    }

    /// Pauses a download, the one running included: its part and its place are kept.
    pub fn pause(&self, id: String) -> Result<(), MobileError> {
        self.engine()?.pause(&ItemId(id)).map_err(disk)
    }

    /// Queues a paused or failed download again, at its place.
    pub fn resume(&self, id: String) -> Result<(), MobileError> {
        self.engine()?.resume(&ItemId(id)).map_err(disk)
    }

    /// Downloads the server's new file of a download marked `update`, beside the kept one, which
    /// plays on until the new one is whole: queued like a new download, when the disk has room.
    pub fn start_update(&self, id: String) -> Result<(), MobileError> {
        Ok(self.engine()?.start_update(&ItemId(id))?)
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

    /// Plays the download `id` from its file: a finished download only. `offline`: the app knows
    /// the server cannot be reached, and nothing is asked of it; the reports go to the journal,
    /// which the sync tells the server later. Online, the server opens a session for the play
    /// and is told of it, the journal keeping what it does not take.
    pub fn play(&self, id: String, offline: bool) -> Result<Arc<Playing>, MobileError> {
        let engine = self.engine()?;
        let local = engine
            .local(&ItemId(id))
            .ok_or_else(|| MobileError::Refused {
                why: "This title is not downloaded.".into(),
            })?;
        let server = self.session()?;
        let opened = match offline {
            true => None,
            // Asked off this thread, and waited for a moment only: away from home, a server that
            // only the home network reaches would keep the viewer from the file on the phone.
            false => {
                let (said, answer) = mpsc::channel();
                let (engine, server, local) = (engine.clone(), server.clone(), local.clone());
                std::thread::spawn(move || {
                    let _ = said.send(open(&engine, &*server, &local));
                });
                answer.recv_timeout(SERVER_WAIT).ok().flatten()
            }
        };
        let playing = Playing::download(server, local, engine, opened)?;
        Ok(Arc::new(playing))
    }

    /// The page of the download `id`, from its manifest and its images: asks nothing of the
    /// server. None when it is not downloaded.
    pub fn title(&self, id: String) -> Result<Option<DownloadedTitle>, MobileError> {
        let engine = self.engine()?;
        let item = ItemId(id);
        let Some(download) = engine.list().into_iter().find(|d| d.item == item) else {
            return Ok(None);
        };
        let plays = offline_plays(&engine);
        let play = plays.iter().find(|play| play.item == item);
        Ok(Some(title(&download, &engine.folder(&item), play)))
    }

    /// Tells the server the plays made offline (its own progress made since wins), then checks
    /// each download against it: what the sync worker runs. `false` while a play is left to
    /// tell (the server could not be reached, or refused it for now): the worker tries again.
    pub fn sync(&self) -> Result<bool, MobileError> {
        let engine = self.engine()?;
        match engine.sync() {
            Ok(()) => {}
            Err(ProviderError::Unreachable(_)) => return Ok(false),
            Err(error) => return Err(error.into()),
        }
        // A journal that cannot be read is set aside by the next play: nothing left to tell.
        Ok(engine.journal().plays().unwrap_or_default().is_empty())
    }

    /// When each watched download goes by itself, `days` after its last play (#299): what the
    /// Downloads page says under it. Reads only. Signed out: none.
    pub fn leaving(&self, days: u32) -> Result<Vec<Leaving>, MobileError> {
        let engine = match self.engine() {
            Ok(engine) => engine,
            Err(MobileError::SignedOut { .. }) => return Ok(Vec::new()),
            Err(error) => return Err(error),
        };
        let now = self.now();
        Ok(engine
            .leaving(DAY * days)
            .into_iter()
            .map(|(item, at)| Leaving {
                id: item.0,
                days: days_left(now, at),
            })
            .collect())
    }

    /// Removes the watched downloads not played for `days` (#299): how many went. Asks nothing
    /// of the server: what the phone knows counts. Signed out: none.
    pub fn remove_watched(&self, days: u32) -> Result<u32, MobileError> {
        let engine = match self.engine() {
            Ok(engine) => engine,
            Err(MobileError::SignedOut { .. }) => return Ok(0),
            Err(error) => return Err(error),
        };
        let removed = engine
            .remove_watched(DAY * days, self.now())
            .map_err(disk)?;
        Ok(u32::try_from(removed.len()).unwrap_or(u32::MAX))
    }

    /// Whether the server answers: the app opens on the downloads when it does not.
    pub fn server_answers(&self) -> bool {
        match self.session() {
            Ok(session) => !unreachable(session.libraries().err()),
            Err(_) => false,
        }
    }
}

const DAY: Duration = Duration::from_secs(24 * 60 * 60);

/// The days from `now` to `at`, a part of one counted whole: 1 is tomorrow, 0 at once.
fn days_left(now: SystemTime, at: SystemTime) -> u32 {
    let left = at.duration_since(now).unwrap_or_default();
    u32::try_from(left.as_secs().div_ceil(DAY.as_secs())).unwrap_or(u32::MAX)
}

/// How long a download's play waits for the server in all, its offline plays told first: past
/// it, the file plays as an offline play.
const SERVER_WAIT: Duration = Duration::from_secs(3);

/// The server's session for a download about to play, and where the viewer stopped. An offline
/// play of it the server was not told yet is told first: the server would date this play's start
/// after it, and the sync would take that for progress made elsewhere and drop it. While the
/// journal still holds it (no server, or it refused), none: the play is an offline one, which
/// resumes from the journal and goes on in it.
fn open(engine: &Downloads, server: &dyn MediaServer, local: &Local) -> Option<Opened> {
    let item = local.manifest.item();
    let untold = || {
        engine
            .journal()
            .plays()
            .is_ok_and(|plays| plays.iter().any(|play| &play.item == item))
    };
    let waiting = untold();
    if waiting && (engine.tell_plays().is_err() || untold()) {
        return None;
    }
    let fresh = match &local.manifest.title {
        Snapshot::Film(_) => server
            .film(item)
            .map(|detail| (detail.film.resume, detail.versions)),
        Snapshot::Episode(..) => server.title(item).and_then(|title| match title {
            Title::Episode(episode) => Ok((episode.item.resume, episode.versions)),
            _ => Err(ProviderError::NotFound),
        }),
    };
    let (mut resume, versions) = match fresh {
        Ok(fresh) => fresh,
        Err(ProviderError::Unreachable(_)) => return None,
        Err(_) => (resume_of(&local.manifest.title), Vec::new()),
    };
    // Told just now, the download follows what the server holds: the play's position, or a
    // later one made elsewhere, which the server's page may not show yet.
    if waiting && let Some(now) = engine.local(item) {
        resume = resume_of(&now.manifest.title);
    }
    let session = server.play(item, &local.manifest.source).ok()?.session;
    Some(Opened {
        session,
        resume,
        versions,
    })
}

/// Where the viewer stopped, as a download's snapshot holds it.
fn resume_of(title: &Snapshot) -> Option<Duration> {
    match title {
        Snapshot::Film(detail) => detail.film.resume,
        Snapshot::Episode(episode, _) => episode.item.resume,
    }
}

/// The plays the server was not told yet. A journal that cannot be read is set aside by the next
/// play: the rows show the server's last word meanwhile.
fn offline_plays(engine: &Downloads) -> Vec<OfflinePlay> {
    engine.journal().plays().unwrap_or_default()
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

#[cfg(test)]
mod tests {
    use super::*;
    use bobine_core::provider::ProviderError;

    #[test]
    fn a_failed_download_says_why_as_the_phone_says_it() {
        let kept = |error: ProviderError| failure(&error.to_string());
        assert_eq!(
            kept(ProviderError::Server(500)),
            "The server had a problem (500). Try again in a moment."
        );
        assert_eq!(
            kept(ProviderError::NotFound),
            "This is no longer on the server."
        );
        assert_eq!(
            kept(ProviderError::Unreachable("download: timed out".into())),
            "The server cannot be reached. Check the network."
        );
        assert_eq!(
            kept(ProviderError::SessionExpired),
            "Your session has ended. Sign in again."
        );
        assert_eq!(
            kept(ProviderError::Write(std::io::ErrorKind::StorageFull)),
            "The phone is full. Free some space, then try again."
        );
        assert_eq!(
            failure(
                "the file came with 10 bytes, not the 20 the server said: resume to download it again"
            ),
            "The file came incomplete. Download it again."
        );
    }

    #[test]
    fn a_failure_of_another_kind_starts_with_a_capital() {
        assert_eq!(
            failure("something else went wrong"),
            "Something else went wrong."
        );
    }
}
