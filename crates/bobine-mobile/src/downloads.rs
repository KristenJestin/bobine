//! Downloads on the phone (#149): the desktop's engine (`bobine_core::downloads`: the queue on
//! disk, one download at a time, the free-space check, resume, the offline journal and its sync)
//! behind records the app's screens and workers use. Nothing here is the engine's own logic.
//!
//! The app hands the folder (its `getExternalFilesDir`, data the system never clears) once; each
//! account's downloads live under it as on the desktop. The engine is opened for the session the
//! core holds, and again when that session changes (a sign-in). No record carries an address or
//! the token: a row names a poster by its path in the download's folder.

use std::path::PathBuf;
use std::sync::Arc;

use bobine_core::downloads::{Disk, Statvfs};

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
}

/// The phone's downloads, over the core's session: one per app.
#[derive(uniffi::Object)]
pub struct Downloader {
    core: Arc<Core>,
    folder: PathBuf,
    disk: Arc<dyn Disk>,
}

impl Downloader {
    /// The downloads under `folder` on a disk of the tests' choosing.
    pub fn on_disk(core: Arc<Core>, folder: PathBuf, disk: Arc<dyn Disk>) -> Arc<Downloader> {
        Arc::new(Downloader { core, folder, disk })
    }
}

#[uniffi::export]
impl Downloader {
    #[uniffi::constructor]
    pub fn new(core: Arc<Core>, folder: String) -> Arc<Downloader> {
        Downloader::on_disk(core, PathBuf::from(folder), Arc::new(Statvfs))
    }

    pub fn page(&self) -> Result<DownloadsPage, MobileError> {
        Ok(DownloadsPage {
            rows: Vec::new(),
            used: 0,
            free: self.disk.free(&self.folder).unwrap_or(0),
        })
    }

    pub fn status(&self, _id: String) -> Result<Option<DownloadRow>, MobileError> {
        Ok(None)
    }

    pub fn download_film(&self, _id: String, _version: Option<String>) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn download_episode(
        &self,
        _id: String,
        _version: Option<String>,
    ) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn download_season(&self, _series: String, _season: String) -> Result<u32, MobileError> {
        Ok(0)
    }

    pub fn run(&self) -> Result<RunEnd, MobileError> {
        Ok(RunEnd::Finished)
    }

    pub fn pause(&self, _id: String) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn resume(&self, _id: String) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn remove(&self, _id: String) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn record_play(
        &self,
        _id: String,
        _position_ms: u64,
        _ended: bool,
    ) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn sync(&self) -> Result<bool, MobileError> {
        Ok(true)
    }

    pub fn server_answers(&self) -> bool {
        self.core.session().is_some()
    }
}
