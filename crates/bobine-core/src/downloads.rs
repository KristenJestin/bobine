//! Films and episodes kept on disk, to watch away from the server (design #131, section 2).
//!
//! One account's downloads live under `<downloads>/<server id>/<user id>/`, one folder per item:
//!
//! ```text
//! <item id>/
//!   item.json                       the manifest
//!   media.part | media.<container>  the file, while it comes | once complete
//!   subtitles/<index>.<format>
//!   trickplay/<width>/<tile>.jpg
//!   images/<image item id>-<kind>-<width>.jpg
//! ```
//!
//! Every name comes from an id the server gave, never from a title or a URL. The queue is the
//! manifests themselves: one download at a time, in the order queued. `run` does the queued
//! downloads and blocks until none is left; the window calls it on its background executor after
//! each `queue_*` or `resume`, and a call while another runs returns at once.
//!
//! A finished download plays from its folder (`Local`); while the server cannot be reached, its
//! plays go to `<server id>/<user id>/plays.json` (`Journal`) until the server is told.
//!
//! Once the server answers, `sync` tells it those plays and checks each download against it
//! (`sync.rs`, design section 3).

// The Downloads page (#134) and the player (#140) use most of it; what neither calls yet (the
// sync of the plays kept offline, #136) is driven by tests until then.
#![allow(dead_code)]

use std::collections::BTreeMap;
use std::ffi::CString;
use std::fmt;
use std::fs::{self, File};
use std::io::{self, Write};
use std::os::unix::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, TryLockError};
use std::time::{Duration, SystemTime};

use crate::provider::{
    ClockOffset, DownloadKind, DownloadPlan, Episode, ExternalSubtitle, Fetched, Film, FilmDetail,
    ImageKind, ImageRef, ItemId, MediaServer, MediaSourceId, PlaySessionId, Playback,
    ProviderError, Segment, SeriesDetail, Sink, StreamUrl, Trailers, Trickplay,
};
use serde::{Deserialize, Serialize};

use crate::images;

mod removal;
mod sync;

pub use removal::{Held, leaves};
pub use sync::SYNC_EVERY;

/// What must stay free on the disk beyond a download's size.
pub const MARGIN: u64 = 2 << 30;

/// The manifest's format: a change that an older Bobine cannot read raises it.
pub const FORMAT: u32 = 1;

const MANIFEST: &str = "item.json";
const PART: &str = "media.part";
/// The server's new file of a download, while it comes beside the one that plays.
const UPDATE_PART: &str = "update.part";
const JOURNAL: &str = "plays.json";
/// The server's clock against the machine's, at the last sync: what dates the offline plays.
const CLOCK: &str = "clock.json";

/// The free space of a disk.
pub trait Disk: Send + Sync {
    /// The bytes free to a user on the disk that holds `path`.
    fn free(&self, path: &Path) -> io::Result<u64>;

    /// Waits until the bytes of the file at `path` are on the disk.
    fn sync(&self, path: &Path) -> io::Result<()> {
        File::open(path)?.sync_all()
    }
}

/// The real disk, asked through `statvfs`.
pub struct Statvfs;

impl Disk for Statvfs {
    fn free(&self, path: &Path) -> io::Result<u64> {
        // The folder may not exist yet: its nearest parent that does is on the same disk.
        let existing = path
            .ancestors()
            .find(|path| path.exists())
            .unwrap_or(Path::new("/"));
        let path = CString::new(existing.as_os_str().as_bytes())
            .map_err(|_| io::Error::from(io::ErrorKind::InvalidInput))?;
        let mut stat = std::mem::MaybeUninit::<libc::statvfs>::uninit();
        // SAFETY: `path` is a C string and `stat` room for the answer, which is read only when
        // the call succeeded.
        let stat = unsafe {
            if libc::statvfs(path.as_ptr(), stat.as_mut_ptr()) != 0 {
                return Err(io::Error::last_os_error());
            }
            stat.assume_init()
        };
        #[allow(clippy::unnecessary_cast)] // Both are not u64 on every target.
        Ok((stat.f_bavail as u64).saturating_mul(stat.f_frsize as u64))
    }
}

/// What a download keeps of its title: what the pages show of it offline.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub enum Snapshot {
    Film(Box<FilmDetail>),
    /// An episode, and its series as its page shows it.
    Episode(Box<Episode>, Box<SeriesDetail>),
}

impl Snapshot {
    pub fn item(&self) -> &ItemId {
        match self {
            Snapshot::Film(film) => &film.film.id,
            Snapshot::Episode(episode, _) => &episode.item.id,
        }
    }

    /// The images kept with the title, at the width each page draws them.
    fn images(&self) -> Vec<(ImageRef, u32)> {
        let wanted = match self {
            Snapshot::Film(film) => vec![
                (&film.film.poster, images::POSTER),
                (&film.film.backdrop, images::BACKDROP),
                (&film.logo, images::LOGO),
            ],
            Snapshot::Episode(episode, series) => vec![
                (&episode.item.poster, images::CARD),
                (&series.series.poster, images::POSTER),
                (&series.series.backdrop, images::BACKDROP),
                (&series.logo, images::LOGO),
            ],
        };
        wanted
            .into_iter()
            .filter_map(|(image, width)| Some((image.clone()?, width)))
            .collect()
    }
}

/// Where a download is.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum State {
    Queued,
    Downloading,
    Paused(Halt),
    Done,
    /// What went wrong, in words, without an address.
    Failed(String),
}

/// Why a download is paused.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Halt {
    /// The viewer paused it.
    Asked,
    /// A write found the disk full: the part is kept.
    DiskFull,
    /// It no longer had room to start: its size and the margin are not free.
    NoRoom,
}

/// An external subtitle of a download, at `subtitles/<index>.<format>`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SubtitleFile {
    pub index: i32,
    pub format: String,
}

/// `item.json`: what a download is and where it is. Never a URL, a token or a path on the
/// server.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Manifest {
    pub format: u32,
    /// Its place in the queue: the lowest goes first.
    pub order: u64,
    pub title: Snapshot,
    /// The version downloaded.
    pub source: MediaSourceId,
    pub size: Option<u64>,
    /// The server's marker of the file: it changes when the file does.
    pub version: String,
    pub container: Option<String>,
    /// What a resume continues the part with: the server's own marker of the bytes.
    pub validator: Option<String>,
    pub subtitles: Vec<SubtitleFile>,
    pub segments: Vec<Segment>,
    /// The layout of the thumbnails kept, when the server made some.
    pub trickplay: Option<Trickplay>,
    pub state: State,
    /// No longer on the server (set by the sync, #136).
    pub gone: bool,
    /// The server holds a newer file (set by the sync, #136).
    pub update: bool,
    /// The newer file being downloaded beside the kept one, which it replaces once complete.
    #[serde(default)]
    pub next: Option<Next>,
    /// When the phone first saw it watched: queued already watched, or watched with no play
    /// known (#299). A watched download is removed by itself no earlier than this.
    #[serde(default)]
    pub watched_at: Option<SystemTime>,
}

/// The server's new file of a download, while it comes: the version and the marks the
/// manifest takes once it is complete.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Next {
    pub source: MediaSourceId,
    pub size: Option<u64>,
    pub version: String,
    pub container: Option<String>,
    pub validator: Option<String>,
}

impl Manifest {
    pub fn item(&self) -> &ItemId {
        self.title.item()
    }

    /// The complete file's name in the item's folder.
    pub fn media_name(&self) -> String {
        // A container may come as a list (`mov,mp4,m4a`): its first name is the file's.
        let container = self.container.as_deref().and_then(|c| c.split(',').next());
        format!("media.{}", safe(container.unwrap_or("bin")))
    }
}

/// The complete file's name once the newer file being downloaded, if any, took its place.
fn done_name(manifest: &Manifest) -> String {
    let mut done = manifest.clone();
    if let Some(next) = &manifest.next {
        done.container = next.container.clone();
    }
    done.media_name()
}

/// A subtitle's file in the item's folder.
pub fn subtitle_name(subtitle: &SubtitleFile) -> PathBuf {
    Path::new("subtitles").join(format!("{}.{}", subtitle.index, safe(&subtitle.format)))
}

/// A trickplay tile's file in the item's folder.
pub fn tile_name(trickplay: &Trickplay, tile: u32) -> PathBuf {
    Path::new("trickplay")
        .join(trickplay.width.to_string())
        .join(format!("{tile}.jpg"))
}

/// An image's file in the item's folder.
pub fn image_name(image: &ImageRef, width: u32) -> PathBuf {
    let kind = match image.kind {
        ImageKind::Primary => "primary",
        ImageKind::Backdrop => "backdrop",
        ImageKind::Logo => "logo",
    };
    Path::new("images").join(format!("{}-{kind}-{width}.jpg", safe(&image.item.0)))
}

/// A finished download, as the player opens it: the file, its subtitles, its thumbnails and its
/// segments, all from its folder.
#[derive(Debug, Clone)]
pub struct Local {
    folder: PathBuf,
    pub manifest: Manifest,
}

impl Local {
    /// The playback of the file under the playback session `session`: the stream and the
    /// external subtitles are paths in the download's folder, which the player opens as it
    /// opens an address.
    pub fn playback(&self, session: PlaySessionId) -> Playback {
        let path = |name: &Path| StreamUrl::new(self.folder.join(name).to_string_lossy().into());
        Playback {
            session,
            film: self.manifest.item().clone(),
            source: self.manifest.source.clone(),
            stream: path(Path::new(&self.manifest.media_name())),
            external_subtitles: self
                .manifest
                .subtitles
                .iter()
                .map(|subtitle| ExternalSubtitle {
                    index: subtitle.index,
                    url: path(&subtitle_name(subtitle)),
                })
                .collect(),
            converted: false,
            remote: false,
        }
    }

    pub fn segments(&self) -> &[Segment] {
        &self.manifest.segments
    }

    /// The layout of the thumbnails downloaded, when the server made some.
    pub fn trickplay(&self) -> Option<Trickplay> {
        self.manifest.trickplay
    }

    /// One downloaded tile of thumbnails, as the server gave it.
    pub fn tile(&self, tile: u32) -> io::Result<Vec<u8>> {
        let trickplay = self.manifest.trickplay.ok_or(io::ErrorKind::NotFound)?;
        fs::read(self.folder.join(tile_name(&trickplay, tile)))
    }

    /// An image kept with the title, at the width it was downloaded at.
    pub fn image(&self, image: &ImageRef, width: u32) -> io::Result<Vec<u8>> {
        fs::read(self.folder.join(image_name(image, width)))
    }
}

/// A title as the viewer left it: the journal's last play over what was downloaded, before the
/// sync tells the server. The desktop's pages and the phone's Downloads page read it alike.
pub fn left(film: &mut Film, play: Option<&OfflinePlay>) {
    if let Some(play) = play {
        film.watched |= play.played;
        film.resume = Some(play.position).filter(|position| !position.is_zero());
    }
}

/// A play while the server could not be reached, for it to be told once it is back.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct OfflinePlay {
    pub item: ItemId,
    /// Where the viewer stopped; zero once watched.
    pub position: Duration,
    /// Watched to its end.
    pub played: bool,
    /// How many plays ended watched, for the server's count to follow (#136).
    #[serde(default)]
    pub play_count: u32,
    /// When, by the machine's clock.
    pub at: SystemTime,
    /// What the sync wrote to the server before its answer came (#136): set before the write,
    /// it says, if the answer is lost, which plays the server may already hold.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sending: Option<Sending>,
}

/// A play written to the server, its answer not come yet.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Sending {
    /// The play's date, to the second, as the server was told it.
    pub at: u64,
    /// The plays the server's count was raised by.
    pub play_count: u32,
}

/// `plays.json`: one account's offline plays, oldest first, the last one of each item.
#[derive(Debug, Clone)]
pub struct Journal {
    path: PathBuf,
}

impl Journal {
    /// The plays kept; none when there is no file yet, an error when it cannot be read.
    pub fn plays(&self) -> io::Result<Vec<OfflinePlay>> {
        match fs::read(&self.path) {
            Ok(text) => serde_json::from_slice(&text)
                .map_err(|error| io::Error::new(io::ErrorKind::InvalidData, error)),
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(Vec::new()),
            Err(error) => Err(error),
        }
    }

    /// Keeps `play` as its item's last, after every other. An item watched stays watched, and
    /// each play that ended watched is counted. A file that cannot be read is moved aside as
    /// `plays.json.bad-<n>`, so that nothing is lost, and a new journal starts.
    pub fn record(&self, mut play: OfflinePlay) -> io::Result<()> {
        // One lock for every Journal of the folder: two reports are never read-modify-written
        // at once.
        let lock = journal_lock(&self.path);
        let _held = lock.lock().unwrap_or_else(PoisonError::into_inner);
        let mut plays = match self.plays() {
            Ok(plays) => plays,
            Err(error) if error.kind() == io::ErrorKind::InvalidData => {
                self.set_aside()?;
                Vec::new()
            }
            Err(error) => return Err(error),
        };
        if let Some(before) = plays.iter().find(|kept| kept.item == play.item) {
            // A partial rewatch does not unwatch.
            play.played |= before.played;
            play.play_count += before.play_count;
            // A play written to the server before stays so: the sync settles it.
            play.sending = before.sending;
        }
        plays.retain(|kept| kept.item != play.item);
        plays.push(play);
        self.write(&plays)
    }

    /// Writes the plays, the lock held.
    fn write(&self, plays: &[OfflinePlay]) -> io::Result<()> {
        let text = serde_json::to_vec_pretty(plays).map_err(io::Error::other)?;
        // Through a temporary file of its own, so a crash leaves the plays as they were.
        static WRITES: AtomicU64 = AtomicU64::new(0);
        let tmp = self.path.with_extension(format!(
            "json.tmp-{}-{}",
            std::process::id(),
            WRITES.fetch_add(1, Ordering::Relaxed)
        ));
        write_file(&tmp, &text)?;
        replace(&tmp, &self.path)
    }

    /// How far the server's clock was from the machine's when it last answered a sync: none
    /// before one did, or when the file cannot be read.
    pub fn clock(&self) -> Option<ClockOffset> {
        let text = fs::read(self.path.with_file_name(CLOCK)).ok()?;
        serde_json::from_slice(&text).ok()
    }

    /// Keeps the server's clock offset for the plays to come.
    pub fn keep_clock(&self, offset: ClockOffset) -> io::Result<()> {
        let text = serde_json::to_vec(&offset).map_err(io::Error::other)?;
        let path = self.path.with_file_name(CLOCK);
        let tmp = path.with_extension("json.tmp");
        write_file(&tmp, &text)?;
        replace(&tmp, &path)
    }

    fn set_aside(&self) -> io::Result<()> {
        let name = self.path.file_name().unwrap_or_default().to_os_string();
        let aside = (1..)
            .map(|n| {
                let mut aside = name.clone();
                aside.push(format!(".bad-{n}"));
                self.path.with_file_name(aside)
            })
            .find(|aside| !aside.exists())
            .expect("an unbounded range");
        fs::rename(&self.path, aside)
    }
}

/// The lock of the journal at `path`, the same for every `Journal` of it in the process.
fn journal_lock(path: &Path) -> Arc<Mutex<()>> {
    static LOCKS: Mutex<BTreeMap<PathBuf, Arc<Mutex<()>>>> = Mutex::new(BTreeMap::new());
    let mut locks = LOCKS.lock().unwrap_or_else(PoisonError::into_inner);
    locks.entry(path.to_path_buf()).or_default().clone()
}

/// A download as the Downloads page lists it.
#[derive(Debug, Clone, PartialEq)]
pub struct Download {
    pub item: ItemId,
    pub manifest: Manifest,
    /// How many bytes of the file are on disk.
    pub received: u64,
}

/// Why a download was not queued.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DownloadError {
    Server(ProviderError),
    /// The disk lacks room: `needed` is the size and the margin.
    NoRoom {
        needed: u64,
        free: u64,
    },
    /// The download's folder could not be written.
    Disk(io::ErrorKind),
}

impl fmt::Display for DownloadError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let gb = |bytes: u64| format!("{:.1} GB", bytes as f64 / 1e9);
        match self {
            Self::Server(error) => error.fmt(f),
            Self::NoRoom { needed, free } => write!(
                f,
                "Not enough space: {} needed, {} free.",
                gb(*needed),
                gb(*free)
            ),
            Self::Disk(kind) => write!(f, "The download cannot be written to disk: {kind}"),
        }
    }
}

/// An id as a file name: letters, digits, `-` and `_` kept, every other byte as `%XX`, so that
/// no id names a folder above it. An empty id is `%`, which no other id gives, so that it never
/// names the folder it sits in.
fn safe(id: &str) -> String {
    if id.is_empty() {
        return "%".to_string();
    }
    id.bytes()
        .map(|byte| match byte {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'-' | b'_' => (byte as char).to_string(),
            _ => format!("%{byte:02X}"),
        })
        .collect()
}

/// The folder's name is one `safe` can give: nothing else in the account folder is ours to remove.
fn looks_like_an_item(folder: &Path) -> bool {
    let is_link = fs::symlink_metadata(folder).is_ok_and(|meta| meta.file_type().is_symlink());
    !is_link
        && folder.file_name().is_some_and(|name| {
            let name = name.as_bytes();
            !name.is_empty()
                && name
                    .iter()
                    .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'%'))
        })
}

/// Writes the manifest through a temporary file, so a crash leaves the old one.
fn save(folder: &Path, manifest: &Manifest) -> io::Result<()> {
    fs::create_dir_all(folder)?;
    let text = serde_json::to_vec_pretty(manifest).map_err(io::Error::other)?;
    let tmp = folder.join("item.json.tmp");
    fs::write(&tmp, text)?;
    replace(&tmp, &folder.join(MANIFEST))
}

/// Renames `from` to `to` so that a power cut leaves one file or the other, whole: the file's
/// bytes reach the disk before the rename, and its folder's new entry after it. Without the first,
/// the rename can outlive the bytes and leave an empty file.
fn replace(from: &Path, to: &Path) -> io::Result<()> {
    File::open(from)?.sync_all()?;
    rename(from, to)
}

/// Renames `from`, whose bytes are on the disk already, to `to`, and waits for the folder's new
/// entry to be on it too.
fn rename(from: &Path, to: &Path) -> io::Result<()> {
    fs::rename(from, to)?;
    let folder = to.parent().ok_or(io::ErrorKind::InvalidInput)?;
    File::open(folder)?.sync_all()
}

fn write_file(path: &Path, bytes: &[u8]) -> io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    fs::write(path, bytes)
}

/// What a write that failed leaves the download in.
fn written(error: io::Error) -> State {
    match error.kind() {
        io::ErrorKind::StorageFull => State::Paused(Halt::DiskFull),
        kind => State::Failed(ProviderError::Write(kind).to_string()),
    }
}

/// The page shows a title offline without what needs the server: not even a trailer's address.
fn offline(mut title: Snapshot) -> Snapshot {
    match &mut title {
        Snapshot::Film(film) => film.trailers = Trailers::default(),
        Snapshot::Episode(_, series) => series.trailers = Trailers::default(),
    }
    title
}

fn subtitles_of(plan: &DownloadPlan) -> Vec<SubtitleFile> {
    plan.files
        .iter()
        .filter_map(|file| match &file.kind {
            DownloadKind::Subtitle { index, format } => Some(SubtitleFile {
                index: *index,
                format: format.clone(),
            }),
            DownloadKind::Media => None,
        })
        .collect()
}

/// The `.part` file as a fetch's sink: it stops the transfer once the download is stopped, and
/// keeps the validator in the manifest before the first byte.
struct Part<'a> {
    file: File,
    stop: &'a AtomicBool,
    /// The run's own stop: set, the transfer ends and the download stays queued.
    halt: &'a AtomicBool,
    started: &'a dyn Fn(Option<String>) -> io::Result<()>,
}

impl Write for Part<'_> {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if self.stop.load(Ordering::SeqCst) || self.halt.load(Ordering::SeqCst) {
            return Err(io::Error::other("stopped"));
        }
        self.file.write(bytes)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.file.flush()
    }
}

impl Sink for Part<'_> {
    fn start(&mut self, fetched: &Fetched) -> io::Result<()> {
        if !fetched.resumed {
            self.file.set_len(0)?;
        }
        (self.started)(fetched.validator.clone())
    }
}

/// A small file fetched whole into memory.
struct Memory(Vec<u8>);

impl Write for Memory {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.0.write(bytes)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl Sink for Memory {
    fn start(&mut self, _fetched: &Fetched) -> io::Result<()> {
        self.0.clear();
        Ok(())
    }
}

/// How a run of the queue that can be stopped ended (`run_until`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Ran {
    /// Nothing queued is left: what is not done waits for the viewer (paused, failed).
    Finished,
    /// Another run holds the queue: this one did nothing.
    Busy,
    /// The run was halted: the download it brought is queued again, at its place, and no other
    /// started.
    Halted,
    /// The network or a failing server (5xx) cut a download: it is queued again, its part kept,
    /// for a run once they are back.
    Waiting,
    /// The server no longer accepts the session: the download is queued again for the next one.
    SignedOut,
}

/// What a run was asked: when to stop, and whether a cut download is queued again.
struct Run<'a> {
    halt: &'a AtomicBool,
    requeue: bool,
}

/// What a download that did not end is left in.
enum Left {
    State(State),
    /// Queued again, and the run stops: why.
    Again(Ran),
}

impl From<State> for Left {
    fn from(state: State) -> Left {
        Left::State(state)
    }
}

#[derive(Default)]
struct Table {
    /// By item id.
    items: BTreeMap<String, Manifest>,
    /// The item downloading now.
    current: Option<String>,
}

/// One account's downloads, and the queue that brings them.
pub struct Downloads {
    root: PathBuf,
    /// The account's session: another one of the same account takes its place (`serve`).
    server: Mutex<Arc<dyn MediaServer>>,
    disk: Arc<dyn Disk>,
    table: Mutex<Table>,
    /// Held while downloads run: one at a time.
    running: Mutex<()>,
    /// The running download is to stop: paused or removed.
    stop: AtomicBool,
    /// Held while the server is synced, and while an update starts: one at a time.
    syncing: Mutex<()>,
    /// The downloads are being removed: no sync runs any more, it would write into folders gone.
    syncs_ended: AtomicBool,
    /// The items playing now, each with how many plays hold it: never removed by themselves.
    playing: Mutex<BTreeMap<String, usize>>,
}

impl Downloads {
    /// The downloads of the session's account under `downloads` (`config::downloads_path`): a
    /// download cut by a crash is queued again, a part without a manifest removed.
    pub fn open(
        downloads: &Path,
        server: Arc<dyn MediaServer>,
        disk: Arc<dyn Disk>,
    ) -> io::Result<Downloads> {
        let root = downloads
            .join(safe(&server.server().id))
            .join(safe(server.user_id()));
        let mut items = BTreeMap::new();
        for entry in fs::read_dir(&root).into_iter().flatten() {
            let folder = entry?.path();
            if !folder.is_dir() {
                continue;
            }
            let Ok(text) = fs::read(folder.join(MANIFEST)) else {
                // `add` writes the manifest first: a folder without one is what a crash or a
                // removal left, never a download to resume. Only a folder named as ours are.
                if looks_like_an_item(&folder) {
                    let _ = fs::remove_dir_all(&folder);
                }
                continue;
            };
            // One this Bobine cannot read is left as it is.
            let Ok(mut manifest) = serde_json::from_slice::<Manifest>(&text) else {
                continue;
            };
            if manifest.state == State::Downloading {
                manifest.state = State::Queued;
                save(&folder, &manifest)?;
            }
            items.insert(manifest.item().0.clone(), manifest);
        }
        Ok(Downloads {
            root,
            server: Mutex::new(server),
            disk,
            table: Mutex::new(Table {
                items,
                current: None,
            }),
            running: Mutex::new(()),
            stop: AtomicBool::new(false),
            syncing: Mutex::new(()),
            syncs_ended: AtomicBool::new(false),
            playing: Mutex::new(BTreeMap::new()),
        })
    }

    /// The folder of an item's download.
    pub fn folder(&self, item: &ItemId) -> PathBuf {
        self.root.join(safe(&item.0))
    }

    fn server(&self) -> Arc<dyn MediaServer> {
        self.server
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .clone()
    }

    /// Goes on with `session`, a newer session of the same account (signed in again, or restored
    /// by another start of the app): one engine per account, never two on the same folder. A
    /// session of another account is refused: its downloads live in another folder.
    pub fn serve(&self, session: Arc<dyn MediaServer>) -> Result<(), ProviderError> {
        let current = self.server();
        if current.server().id != session.server().id || current.user_id() != session.user_id() {
            return Err(ProviderError::Forbidden);
        }
        *self.server.lock().unwrap_or_else(PoisonError::into_inner) = session;
        Ok(())
    }

    fn table(&self) -> MutexGuard<'_, Table> {
        self.table.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn has(&self, item: &ItemId) -> bool {
        self.table().items.contains_key(&item.0)
    }

    /// Queues one version of a film, when the disk has room for it. Already queued: nothing.
    pub fn queue_film(
        &self,
        film: &FilmDetail,
        source: &MediaSourceId,
    ) -> Result<(), DownloadError> {
        if self.has(&film.film.id) {
            return Ok(());
        }
        let plan = self
            .server()
            .download_plan(&film.film.id, source)
            .map_err(DownloadError::Server)?;
        self.room(plan.size.unwrap_or(0))?;
        self.add(Snapshot::Film(Box::new(film.clone())), source, &plan)
    }

    /// Queues one version of an episode, like a film.
    pub fn queue_episode(
        &self,
        episode: &Episode,
        source: &MediaSourceId,
    ) -> Result<(), DownloadError> {
        if self.has(&episode.item.id) {
            return Ok(());
        }
        let plan = self
            .server()
            .download_plan(&episode.item.id, source)
            .map_err(DownloadError::Server)?;
        self.room(plan.size.unwrap_or(0))?;
        let series = self
            .server()
            .series_detail(&episode.series)
            .map_err(DownloadError::Server)?;
        let title = Snapshot::Episode(Box::new(episode.clone()), Box::new(series));
        self.add(title, source, &plan)
    }

    /// Queues each episode of a season the server lets download, in order, its first version,
    /// when the disk has room for them all: how many it queued.
    pub fn queue_season(&self, series: &ItemId, season: &ItemId) -> Result<usize, DownloadError> {
        let episodes = self
            .server()
            .episodes(series, season)
            .map_err(DownloadError::Server)?;
        self.queue_episodes(series, self.wanted(episodes).collect())
    }

    /// Queues the first `count` episodes of a series not watched and not on the phone yet, in
    /// the order of its seasons (the specials left out) and across them: how many it queued.
    /// Refused whole when the disk has no room for them all.
    pub fn queue_next(&self, series: &ItemId, count: usize) -> Result<usize, DownloadError> {
        let mut wanted = Vec::new();
        let seasons = self
            .server()
            .seasons(series)
            .map_err(DownloadError::Server)?;
        // A season all watched has nothing to give: its episodes are not asked (mobile data).
        for season in seasons
            .iter()
            .filter(|season| season.number != Some(0) && season.unwatched > 0)
        {
            if wanted.len() >= count {
                break;
            }
            let episodes = self
                .server()
                .episodes(series, &season.id)
                .map_err(DownloadError::Server)?;
            let unwatched = episodes.into_iter().filter(|episode| !episode.item.watched);
            wanted.extend(self.wanted(unwatched.collect()).take(count - wanted.len()));
        }
        self.queue_episodes(series, wanted)
    }

    /// Of `episodes`, those that can be downloaded and are not on the phone, with their first version.
    fn wanted(
        &self,
        episodes: Vec<Episode>,
    ) -> impl Iterator<Item = (Episode, MediaSourceId)> + '_ {
        episodes
            .into_iter()
            .filter(|episode| episode.downloadable && !self.has(&episode.item.id))
            .filter_map(|episode| {
                let source = episode.versions.first()?.id.clone();
                Some((episode, source))
            })
    }

    /// Queues `wanted`, episodes of `series`, when the disk has room for them all: how many.
    fn queue_episodes(
        &self,
        series: &ItemId,
        wanted: Vec<(Episode, MediaSourceId)>,
    ) -> Result<usize, DownloadError> {
        if wanted.is_empty() {
            return Ok(0);
        }
        let plans = wanted
            .iter()
            .map(|(episode, source)| self.server().download_plan(&episode.item.id, source))
            .collect::<Result<Vec<_>, _>>()
            .map_err(DownloadError::Server)?;
        self.room(plans.iter().map(|plan| plan.size.unwrap_or(0)).sum())?;
        let detail = self
            .server()
            .series_detail(series)
            .map_err(DownloadError::Server)?;
        let queued = wanted.len();
        for ((episode, source), plan) in wanted.into_iter().zip(plans) {
            let title = Snapshot::Episode(Box::new(episode), Box::new(detail.clone()));
            self.add(title, &source, &plan)?;
        }
        Ok(queued)
    }

    /// The disk holds `size` and the margin.
    fn room(&self, size: u64) -> Result<(), DownloadError> {
        let free = self
            .disk
            .free(&self.root)
            .map_err(|e| DownloadError::Disk(e.kind()))?;
        let needed = size.saturating_add(MARGIN);
        if free < needed {
            return Err(DownloadError::NoRoom { needed, free });
        }
        Ok(())
    }

    /// Writes the manifest of a new download, last in the queue.
    fn add(
        &self,
        title: Snapshot,
        source: &MediaSourceId,
        plan: &DownloadPlan,
    ) -> Result<(), DownloadError> {
        let mut table = self.table();
        let id = title.item().0.clone();
        if table.items.contains_key(&id) {
            return Ok(());
        }
        let order = table.items.values().map(|m| m.order + 1).max().unwrap_or(0);
        // Queued already watched, it is to be watched again: its time counts from now (#299).
        let watched_at = title.film().watched.then(SystemTime::now);
        let manifest = Manifest {
            format: FORMAT,
            order,
            title: offline(title),
            source: source.clone(),
            size: plan.size,
            version: plan.version.clone(),
            container: plan.container.clone(),
            validator: None,
            // Listed once their files are there.
            subtitles: Vec::new(),
            segments: Vec::new(),
            trickplay: None,
            state: State::Queued,
            gone: false,
            update: false,
            next: None,
            watched_at,
        };
        save(&self.folder(manifest.item()), &manifest)
            .map_err(|e| DownloadError::Disk(e.kind()))?;
        table.items.insert(id, manifest);
        Ok(())
    }

    /// Changes a download's manifest and writes it; nothing when it was removed.
    fn update(&self, id: &str, change: impl FnOnce(&mut Manifest)) -> io::Result<()> {
        let mut table = self.table();
        let Some(manifest) = table.items.get_mut(id) else {
            return Ok(());
        };
        let before = manifest.title.film();
        let (watched, last) = (before.watched, before.last_played);
        change(manifest);
        removal::saw(manifest, watched, last, SystemTime::now());
        save(&self.folder(manifest.item()), manifest)
    }

    /// Does the queued downloads, one at a time, in order, until none is left.
    pub fn run(&self) {
        let never = AtomicBool::new(false);
        self.run_with(&Run {
            halt: &never,
            requeue: false,
        });
    }

    /// Does the queued downloads like `run`, for a caller that runs it again by itself (the
    /// phone's worker): it stops once `halt` is set, a download the network or a failing server
    /// cut is queued again and the run waits for it, and a session the server ended stops it.
    /// None of these marks a download failed.
    pub fn run_until(&self, halt: &AtomicBool) -> Ran {
        self.run_with(&Run {
            halt,
            requeue: true,
        })
    }

    fn run_with(&self, run: &Run) -> Ran {
        loop {
            let running = match self.running.try_lock() {
                Ok(running) => running,
                Err(TryLockError::Poisoned(running)) => running.into_inner(),
                Err(TryLockError::WouldBlock) => return Ran::Busy,
            };
            while let Some(id) = self.next() {
                if run.halt.load(Ordering::SeqCst) {
                    return Ran::Halted;
                }
                if let Some(stopped) = self.download(&id, run) {
                    return stopped;
                }
            }
            drop(running);
            // One queued as this run ended found it still running.
            if self.next().is_none() {
                return Ran::Finished;
            }
        }
    }

    fn next(&self) -> Option<String> {
        let table = self.table();
        table
            .items
            .iter()
            .filter(|(_, manifest)| manifest.state == State::Queued)
            .min_by_key(|(_, manifest)| manifest.order)
            .map(|(id, _)| id.clone())
    }

    /// Brings one download: why the run stops, when it does.
    fn download(&self, id: &str, run: &Run) -> Option<Ran> {
        let outcome = self.bring(id, run);
        let mut table = self.table();
        table.current = None;
        let Some(manifest) = table.items.get_mut(id) else {
            // Removed while it ran: what it wrote since goes too.
            let _ = fs::remove_dir_all(self.root.join(safe(id)));
            return None;
        };
        let (state, stopped) = match outcome {
            Ok(()) => (State::Done, None),
            Err(Left::State(state)) => (state, None),
            Err(Left::Again(stopped)) => (State::Queued, Some(stopped)),
        };
        // Paused or queued again meanwhile, it stays so.
        if manifest.state == State::Downloading {
            manifest.state = state;
        }
        let _ = save(&self.folder(manifest.item()), manifest);
        stopped
    }

    /// Brings the file, its subtitles and its extras: what the download is left in otherwise.
    fn bring(&self, id: &str, run: &Run) -> Result<(), Left> {
        let manifest = {
            let mut table = self.table();
            let manifest = table.items.get_mut(id).ok_or(State::Done)?;
            // Paused or removed since `next` picked it: not ours to start.
            if manifest.state != State::Queued {
                return Err(State::Done.into());
            }
            manifest.state = State::Downloading;
            let kept = manifest.clone();
            save(&self.folder(kept.item()), &kept).map_err(written)?;
            table.current = Some(id.to_string());
            self.stop.store(false, Ordering::SeqCst);
            kept
        };
        let item = manifest.item().clone();
        let folder = self.folder(&item);
        let failed = |error: ProviderError| -> Left {
            if run.halt.load(Ordering::SeqCst) {
                return Left::Again(Ran::Halted);
            }
            match error {
                _ if self.stop.load(Ordering::SeqCst) => State::Paused(Halt::Asked).into(),
                ProviderError::Write(io::ErrorKind::StorageFull) => {
                    State::Paused(Halt::DiskFull).into()
                }
                // From the download's own error, not from a later look at the server: the network
                // or a server restarting cut it, and it goes on from its part once they are back.
                // Another 5xx is the server failing on this file: waiting would block the queue.
                ProviderError::Unreachable(_) | ProviderError::Server(502..=504) if run.requeue => {
                    Left::Again(Ran::Waiting)
                }
                ProviderError::SessionExpired if run.requeue => Left::Again(Ran::SignedOut),
                error => State::Failed(error.to_string()).into(),
            }
        };
        self.halted(run)?;
        // An update brings the new file beside the kept one, which plays until it is complete.
        let updating = manifest.next.is_some();
        let source = manifest
            .next
            .as_ref()
            .map_or(&manifest.source, |next| &next.source)
            .clone();
        let plan = self
            .server()
            .download_plan(&item, &source)
            .map_err(failed)?;
        let media = folder.join(manifest.media_name());
        if updating || !media.exists() {
            let part = folder.join(if updating { UPDATE_PART } else { PART });
            let (version, mut validator) = match &manifest.next {
                Some(next) => (&next.version, next.validator.clone()),
                None => (&manifest.version, manifest.validator.clone()),
            };
            // Another file than the part's: start again.
            let stale = plan.version != *version;
            if stale {
                validator = None;
            }
            // The update's part was started (its validator kept) and is gone: only the swap takes
            // it, which a crash cut before the manifest followed. The new file is in place, which
            // only its size tells from the old one in the same container.
            let swapped = manifest.next.as_ref().is_some_and(|next| {
                !stale
                    && next.validator.is_some()
                    && !part.exists()
                    && fs::metadata(folder.join(done_name(&manifest)))
                        .is_ok_and(|file| next.size.is_some_and(|size| file.len() == size))
            });
            // Forgotten in the manifest before the part goes, so that a validator kept always
            // names a part there or a file swapped in.
            self.update(id, |kept| match kept.next.as_mut() {
                Some(next) => {
                    next.size = plan.size;
                    next.version = plan.version.clone();
                    next.container = plan.container.clone();
                    next.validator = validator.clone();
                }
                None => {
                    kept.size = plan.size;
                    kept.version = plan.version.clone();
                    kept.container = plan.container.clone();
                    kept.validator = validator.clone();
                }
            })
            .map_err(written)?;
            if stale {
                let _ = fs::remove_file(&part);
            }
            let have = fs::metadata(&part).map_or(0, |part| part.len());
            if !swapped {
                if self
                    .room(plan.size.unwrap_or(0).saturating_sub(have))
                    .is_err()
                {
                    return Err(State::Paused(Halt::NoRoom).into());
                }
                let file = fs::OpenOptions::new()
                    .create(true)
                    .append(true)
                    .open(&part)
                    .map_err(written)?;
                let started = |validator: Option<String>| {
                    self.update(id, |kept| match kept.next.as_mut() {
                        Some(next) => next.validator = validator,
                        None => kept.validator = validator,
                    })
                };
                let mut sink = Part {
                    file,
                    stop: &self.stop,
                    halt: run.halt,
                    started: &started,
                };
                let file = plan
                    .files
                    .iter()
                    .find(|file| file.kind == DownloadKind::Media)
                    .ok_or(State::Failed(ProviderError::NotFound.to_string()))?;
                let fetched = self
                    .server()
                    .fetch(file, have, validator.as_deref(), &mut sink)
                    .map_err(failed)?;
                // Flushed here, off the table's lock, which the window reads on every frame: a
                // large file on a slow disk takes long.
                self.disk.sync(&part).map_err(written)?;
                // What the server sent, not what its library said at the last scan: a file
                // rewritten since is kept, with its own length.
                let size = fetched.length.or(plan.size);
                self.whole(id, &part, size)?;
                if size != plan.size {
                    self.update(id, |kept| match kept.next.as_mut() {
                        Some(next) => next.size = size,
                        None => kept.size = size,
                    })
                    .map_err(written)?;
                }
            }
            self.complete(id, &folder, (!swapped).then_some(part.as_path()))?;
        }
        for file in &plan.files {
            let DownloadKind::Subtitle { index, format } = &file.kind else {
                continue;
            };
            self.halted(run)?;
            let mut sink = Memory(Vec::new());
            self.server()
                .fetch(file, 0, None, &mut sink)
                .map_err(failed)?;
            let name = subtitle_name(&SubtitleFile {
                index: *index,
                format: format.clone(),
            });
            write_file(&folder.join(name), &sink.0).map_err(written)?;
        }
        // Every subtitle is there: the player may now look for them.
        self.update(id, |kept| kept.subtitles = subtitles_of(&plan))
            .map_err(written)?;
        self.halted(run)?;
        let segments = self.server().media_segments(&item).map_err(failed)?;
        let trickplay = self.server().trickplay(&item, &source).map_err(failed)?;
        for tile in trickplay.iter().flat_map(|trickplay| 0..trickplay.tiles()) {
            self.halted(run)?;
            let trickplay = trickplay.as_ref().expect("tiles come from a layout");
            let bytes = self
                .server()
                .trickplay_tile(&item, &source, trickplay, tile)
                .map_err(failed)?;
            write_file(&folder.join(tile_name(trickplay, tile)), &bytes).map_err(written)?;
        }
        for (image, width) in manifest.title.images() {
            self.halted(run)?;
            let bytes = self.server().image(&image, width).map_err(failed)?;
            write_file(&folder.join(image_name(&image, width)), &bytes).map_err(written)?;
        }
        self.update(id, |kept| {
            kept.segments = segments;
            kept.trickplay = trickplay;
        })
        .map_err(written)?;
        Ok(())
    }

    /// The part holds the file whole: as many bytes as the server sent, when it said. Else its
    /// bytes came from two writers or from a file other than the one planned: never shown as
    /// downloaded, the part goes (its validator first) and a resume brings the file again.
    fn whole(&self, id: &str, part: &Path, size: Option<u64>) -> Result<(), State> {
        let Some(size) = size else {
            return Ok(());
        };
        let have = fs::metadata(part).map_err(written)?.len();
        if have == size {
            return Ok(());
        }
        self.update(id, |kept| match kept.next.as_mut() {
            Some(next) => next.validator = None,
            None => kept.validator = None,
        })
        .map_err(written)?;
        let _ = fs::remove_file(part);
        Err(State::Failed(format!(
            "the file came with {have} bytes, not the {size} the server said: resume to download it again"
        )))
    }

    /// The file of a download is complete in `part`, its bytes on the disk: it takes its name,
    /// and the new file of an update takes the old one's place, the manifest its marks. No part:
    /// the new file already took its name, before a crash.
    fn complete(&self, id: &str, folder: &Path, part: Option<&Path>) -> Result<(), State> {
        let mut table = self.table();
        let kept = table.items.get_mut(id).ok_or(State::Done)?;
        let mut done = kept.clone();
        if let Some(next) = done.next.take() {
            done.source = next.source;
            done.size = next.size;
            done.version = next.version;
            done.container = next.container;
            done.validator = next.validator;
            // The new file's subtitles are listed once they come; the old one's segments and
            // thumbnails do not mark the new one, and the next sync fetches them if what comes
            // after the file fails.
            done.subtitles = Vec::new();
            done.segments = Vec::new();
            done.trickplay = None;
            done.update = false;
        }
        let (old, new) = (
            folder.join(kept.media_name()),
            folder.join(done.media_name()),
        );
        // The new file is in place, then the manifest names it, then the old one goes: a crash
        // at any point leaves the manifest naming a file there.
        if let Some(part) = part {
            rename(part, &new).map_err(written)?;
        }
        if *kept != done {
            save(folder, &done).map_err(written)?;
            *kept = done;
        }
        if old != new {
            let _ = fs::remove_file(old);
        }
        Ok(())
    }

    /// The download was stopped between two files: paused or removed, or the run halted.
    fn halted(&self, run: &Run) -> Result<(), Left> {
        if run.halt.load(Ordering::SeqCst) {
            return Err(Left::Again(Ran::Halted));
        }
        match self.stop.load(Ordering::SeqCst) {
            true => Err(State::Paused(Halt::Asked).into()),
            false => Ok(()),
        }
    }

    /// Pauses a download, the one running included: its part and its place are kept.
    pub fn pause(&self, item: &ItemId) -> io::Result<()> {
        let mut table = self.table();
        if table.current.as_deref() == Some(item.0.as_str()) {
            self.stop.store(true, Ordering::SeqCst);
        }
        let Some(manifest) = table.items.get_mut(&item.0) else {
            return Ok(());
        };
        if matches!(manifest.state, State::Queued | State::Downloading) {
            manifest.state = State::Paused(Halt::Asked);
            save(&self.folder(item), manifest)?;
        }
        Ok(())
    }

    /// Queues a paused or failed download again, at its place.
    pub fn resume(&self, item: &ItemId) -> io::Result<()> {
        let mut table = self.table();
        let Some(manifest) = table.items.get_mut(&item.0) else {
            return Ok(());
        };
        if matches!(manifest.state, State::Paused(_) | State::Failed(_)) {
            manifest.state = State::Queued;
            save(&self.folder(item), manifest)?;
        }
        Ok(())
    }

    /// Stops a download if it runs and deletes its folder.
    pub fn remove(&self, item: &ItemId) -> io::Result<()> {
        let mut table = self.table();
        table.items.remove(&item.0);
        let running = table.current.as_deref() == Some(item.0.as_str());
        if running {
            self.stop.store(true, Ordering::SeqCst);
        }
        match fs::remove_dir_all(self.folder(item)) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
            // The run, still writing, removes what is left once it stops.
            Err(_) if running => Ok(()),
            removed => removed,
        }
    }

    /// A finished download of `item`, to play.
    pub fn local(&self, item: &ItemId) -> Option<Local> {
        let manifest = self.table().items.get(&item.0)?.clone();
        let folder = self.folder(item);
        // A file takes its name only once complete: it plays while an update comes, and when
        // what comes after it (subtitles, thumbnails, images) failed.
        folder
            .join(manifest.media_name())
            .is_file()
            .then_some(Local { folder, manifest })
    }

    /// The episode after `episode` whose download plays, from the downloads alone: what the end
    /// of an episode offers offline. The next number of its season, else, once none of its season
    /// after it is downloaded, the first of the next season: the downloads do not know how many
    /// episodes a season has. None when that one is not downloaded whole, even if a later one is:
    /// an episode is never skipped silently.
    pub fn next_episode(&self, episode: &Episode) -> Option<Episode> {
        let (season, number) = (episode.season_number?, episode.number?);
        let downloaded: Vec<Episode> = self
            .list()
            .into_iter()
            .filter_map(|download| match download.manifest.title {
                Snapshot::Episode(other, _) if other.series == episode.series => Some(*other),
                _ => None,
            })
            .collect();
        let at = |season: u32, number: u32| {
            downloaded
                .iter()
                .find(|other| other.season_number == Some(season) && other.number == Some(number))
        };
        let later_in_season = downloaded.iter().any(|other| {
            other.season_number == Some(season) && other.number.is_some_and(|n| n > number)
        });
        let next = match later_in_season {
            true => at(season, number + 1),
            false => at(season + 1, 1),
        }?;
        self.local(&next.item.id).map(|_| next.clone())
    }

    /// Waits for a sync running now to end, and runs none after it: removing the downloads, a
    /// sync would write into folders gone.
    pub fn end_syncs(&self) {
        let _one = self.syncing.lock().unwrap_or_else(PoisonError::into_inner);
        self.syncs_ended.store(true, Ordering::SeqCst);
    }

    /// The account's offline plays.
    pub fn journal(&self) -> Journal {
        Journal {
            path: self.root.join(JOURNAL),
        }
    }

    /// Every download, in the order of the queue.
    pub fn list(&self) -> Vec<Download> {
        let table = self.table();
        let mut all: Vec<&Manifest> = table.items.values().collect();
        all.sort_by_key(|manifest| manifest.order);
        all.into_iter()
            .map(|manifest| {
                let folder = self.folder(manifest.item());
                let files = match manifest.next {
                    Some(_) => vec![folder.join(UPDATE_PART)],
                    None => vec![folder.join(PART), folder.join(manifest.media_name())],
                };
                let received = files
                    .iter()
                    .find_map(|file| fs::metadata(file).ok())
                    .map_or(0, |file| file.len());
                Download {
                    item: manifest.item().clone(),
                    manifest: manifest.clone(),
                    received,
                }
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::{FILM, FakeServer, SERIES, download_bytes};
    use crate::provider::{SegmentKind, Trickplay};
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::sync::mpsc;
    use std::time::Duration;

    /// A disk with as many bytes free as a test says.
    struct FakeDisk(AtomicU64);

    impl Disk for FakeDisk {
        fn free(&self, _path: &Path) -> io::Result<u64> {
            Ok(self.0.load(Ordering::SeqCst))
        }
    }

    /// A roomy disk on which flushing a file says it began, then waits until the test ends it.
    struct SlowSync {
        began: Mutex<mpsc::Sender<()>>,
        end: Mutex<mpsc::Receiver<()>>,
    }

    impl Disk for SlowSync {
        fn free(&self, _path: &Path) -> io::Result<u64> {
            Ok(1 << 40)
        }

        fn sync(&self, path: &Path) -> io::Result<()> {
            let _ = self.began.lock().unwrap().send(());
            let _ = self.end.lock().unwrap().recv();
            File::open(path)?.sync_all()
        }
    }

    fn roomy() -> Arc<FakeDisk> {
        Arc::new(FakeDisk(AtomicU64::new(1 << 40)))
    }

    fn fake() -> FakeServer {
        FakeServer::new(10, true)
    }

    fn open(dir: &Path, server: &FakeServer, disk: Arc<FakeDisk>) -> Downloads {
        Downloads::open(dir, Arc::new(server.clone()), disk).unwrap()
    }

    fn film(server: &FakeServer, id: &str) -> FilmDetail {
        server.film(&ItemId(id.into())).unwrap()
    }

    fn episode(server: &FakeServer, id: &str) -> Episode {
        match server.title(&ItemId(id.into())).unwrap() {
            crate::provider::Title::Episode(episode) => episode,
            _ => panic!("an episode"),
        }
    }

    fn source(id: &str) -> MediaSourceId {
        MediaSourceId(id.into())
    }

    fn item(id: &str) -> ItemId {
        ItemId(id.into())
    }

    /// The account folder of the fake server's user.
    fn account(dir: &Path) -> PathBuf {
        dir.join("server-1").join("user-1")
    }

    fn manifest(dir: &Path, id: &str) -> Manifest {
        let text = std::fs::read_to_string(account(dir).join(id).join("item.json")).unwrap();
        serde_json::from_str(&text).unwrap()
    }

    fn copy_dir(from: &Path, to: &Path) {
        std::fs::create_dir_all(to).unwrap();
        for entry in std::fs::read_dir(from).unwrap() {
            let entry = entry.unwrap();
            let target = to.join(entry.file_name());
            if entry.file_type().unwrap().is_dir() {
                copy_dir(&entry.path(), &target);
            } else {
                std::fs::copy(entry.path(), target).unwrap();
            }
        }
    }

    fn files_under(dir: &Path) -> Vec<PathBuf> {
        let mut found = Vec::new();
        for entry in std::fs::read_dir(dir).unwrap() {
            let path = entry.unwrap().path();
            if path.is_dir() {
                found.extend(files_under(&path));
            } else {
                found.push(path);
            }
        }
        found
    }

    #[test]
    fn the_free_space_of_a_folder_not_made_yet_is_its_disk_s() {
        let dir = tempfile::tempdir().unwrap();
        let free = Statvfs.free(&dir.path().join("server-1/user-1")).unwrap();
        assert!(free > 0);
    }

    #[test]
    fn downloads_go_under_the_data_dir_by_server_and_user() {
        let data = tempfile::tempdir().unwrap();
        // Where the desktop puts them (`config::downloads_path`).
        let root = data.path().join("bobine").join("downloads");
        let server = fake();
        let downloads = open(&root, &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        assert!(
            root.join("server-1/user-1")
                .join(FILM)
                .join("item.json")
                .is_file()
        );
        assert_eq!(downloads.folder(&item(FILM)), account(&root).join(FILM));
        // Another server's account sees none of them.
        let other = open(&root, &server.clone().on_server("server-2"), roomy());
        assert!(other.list().is_empty());
    }

    #[test]
    fn a_download_needs_room_for_its_size_and_a_margin() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let size = 64;
        let disk = Arc::new(FakeDisk(AtomicU64::new(size + MARGIN - 1)));
        let downloads = open(dir.path(), &server, disk.clone());
        let refused = downloads.queue_film(&film(&server, FILM), &source("source-4k"));
        assert_eq!(
            refused,
            Err(DownloadError::NoRoom {
                needed: size + MARGIN,
                free: size + MARGIN - 1,
            })
        );
        assert!(downloads.list().is_empty());
        assert!(!account(dir.path()).join(FILM).exists());

        disk.0.store(size + MARGIN, Ordering::SeqCst);
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        assert_eq!(downloads.list().len(), 1);

        let said = DownloadError::NoRoom {
            needed: 18_400_000_000,
            free: 9_100_000_000,
        };
        assert_eq!(
            said.to_string(),
            "Not enough space: 18.4 GB needed, 9.1 GB free."
        );
    }

    #[test]
    fn the_list_answers_while_a_finished_file_reaches_the_disk() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let (began, flushing) = mpsc::channel();
        let (release, end) = mpsc::channel();
        let disk = Arc::new(SlowSync {
            began: Mutex::new(began),
            end: Mutex::new(end),
        });
        let downloads = Downloads::open(dir.path(), Arc::new(server.clone()), disk).unwrap();
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        let downloads = &downloads;
        std::thread::scope(|scope| {
            scope.spawn(|| downloads.run());
            flushing
                .recv_timeout(Duration::from_secs(10))
                .expect("the file is flushed");
            // The window reads the list on every frame: a slow disk must not hold it.
            let (listed, answered) = mpsc::channel();
            scope.spawn(move || {
                let _ = listed.send(downloads.list().len());
            });
            let answer = answered.recv_timeout(Duration::from_secs(2));
            release.send(()).unwrap();
            assert_eq!(answer, Ok(1), "the list waited for the disk");
        });
        assert_eq!(downloads.list()[0].manifest.state, State::Done);
    }

    #[test]
    fn a_full_disk_pauses_the_download_and_keeps_the_part() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        server.state.lock().unwrap().disk_full_after = Some(20);
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        downloads.run();
        assert_eq!(
            manifest(dir.path(), FILM).state,
            State::Paused(Halt::DiskFull)
        );
        let part = account(dir.path()).join(FILM).join("media.part");
        assert_eq!(std::fs::read(&part).unwrap().len(), 20);
        assert_eq!(downloads.list()[0].received, 20);

        // Room again: the download goes on from where it stopped.
        downloads.resume(&item(FILM)).unwrap();
        downloads.run();
        let fetches = server.state.lock().unwrap().record.fetches.clone();
        assert_eq!(fetches[1].1, 20);
        assert_eq!(manifest(dir.path(), FILM).state, State::Done);
        assert_eq!(
            std::fs::read(account(dir.path()).join(FILM).join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 64)
        );
    }

    #[test]
    fn a_part_file_resumes_after_a_restart() {
        let dir = tempfile::tempdir().unwrap();
        let crashed = tempfile::tempdir().unwrap();
        let server = fake();
        // Halfway, the disk is copied as a crash would leave it.
        let (from, to) = (dir.path().to_path_buf(), crashed.path().to_path_buf());
        server.state.lock().unwrap().mid_download =
            Some((24, Box::new(move || copy_dir(&from, &to))));
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        downloads.run();
        assert_eq!(manifest(crashed.path(), FILM).state, State::Downloading);

        let again = fake();
        let restarted = open(crashed.path(), &again, roomy());
        assert_eq!(restarted.list()[0].manifest.state, State::Queued);
        assert_eq!(restarted.list()[0].received, 24);
        restarted.run();
        let fetches = again.state.lock().unwrap().record.fetches.clone();
        assert_eq!(fetches[0].1, 24);
        assert_eq!(fetches[0].2.as_deref(), Some("\"v1\""));
        assert_eq!(restarted.list()[0].manifest.state, State::Done);
        assert_eq!(
            std::fs::read(account(crashed.path()).join(FILM).join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 64)
        );
        assert!(
            !account(crashed.path())
                .join(FILM)
                .join("media.part")
                .exists()
        );
    }

    #[test]
    fn an_orphan_part_file_is_removed_at_start() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        let kept = account(dir.path()).join(FILM).join("media.part");
        std::fs::write(&kept, b"half").unwrap();
        let orphan = account(dir.path()).join("film-3");
        std::fs::create_dir_all(&orphan).unwrap();
        std::fs::write(orphan.join("media.part"), b"half").unwrap();

        let reopened = open(dir.path(), &server, roomy());
        assert!(!orphan.join("media.part").exists());
        assert!(kept.exists());
        assert_eq!(reopened.list().len(), 1);
    }

    #[test]
    fn a_folder_left_without_its_manifest_is_removed_at_start() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        // A crash after the file was complete, before anything else was kept.
        let left = account(dir.path()).join("film-3");
        std::fs::create_dir_all(left.join("subtitles")).unwrap();
        std::fs::write(left.join("media.mkv"), b"whole").unwrap();
        std::fs::write(left.join("subtitles/5.srt"), b"text").unwrap();
        // Not an item folder: left alone.
        let foreign = account(dir.path()).join("not an item");
        std::fs::create_dir_all(&foreign).unwrap();
        std::fs::write(foreign.join("media.mkv"), b"mine").unwrap();

        let reopened = open(dir.path(), &server, roomy());
        assert!(!left.exists());
        assert!(foreign.join("media.mkv").exists());
        assert!(account(dir.path()).join(FILM).join("item.json").exists());
        assert_eq!(reopened.list().len(), 1);
    }

    #[test]
    fn an_empty_id_never_names_the_account_folder() {
        assert!(!safe("").is_empty());
        assert_ne!(safe(""), safe("a"));
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        assert_ne!(downloads.folder(&item("")), account(dir.path()));
        assert!(downloads.folder(&item("")).starts_with(account(dir.path())));
        downloads.remove(&item("")).unwrap();
        assert!(account(dir.path()).join(FILM).join("item.json").exists());
        assert_eq!(downloads.list().len(), 1);

        // An empty server id is not the downloads folder itself either.
        let nameless = open(dir.path(), &server.clone().on_server(""), roomy());
        assert_ne!(
            nameless.folder(&item(FILM)),
            dir.path().join("user-1").join(FILM)
        );
        assert!(
            nameless
                .folder(&item(FILM))
                .starts_with(dir.path().join("%"))
        );
    }

    #[test]
    fn a_pause_between_picking_and_starting_keeps_the_download_paused() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        // `run` picked it, then the viewer paused it before it started.
        let picked = downloads.next().unwrap();
        downloads.pause(&item(FILM)).unwrap();
        let never = AtomicBool::new(false);
        downloads.download(
            &picked,
            &Run {
                halt: &never,
                requeue: false,
            },
        );
        assert_eq!(manifest(dir.path(), FILM).state, State::Paused(Halt::Asked));
        assert_eq!(
            downloads.list()[0].manifest.state,
            State::Paused(Halt::Asked)
        );
        assert!(server.state.lock().unwrap().record.fetches.is_empty());
    }

    #[test]
    fn downloads_run_one_at_a_time_in_order() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        server.state.lock().unwrap().fetch_delay = Duration::from_millis(2);
        let downloads = Arc::new(open(dir.path(), &server, roomy()));
        for id in ["film-2", "film-1", "film-3"] {
            downloads
                .queue_film(&film(&server, id), &source("source-1080"))
                .unwrap();
        }
        let runs: Vec<_> = (0..3)
            .map(|_| {
                let downloads = downloads.clone();
                std::thread::spawn(move || downloads.run())
            })
            .collect();
        for run in runs {
            run.join().unwrap();
        }
        let record = &server.state.lock().unwrap().record;
        let handles: Vec<&str> = record.fetches.iter().map(|f| f.0.handle.as_str()).collect();
        assert_eq!(
            handles,
            [
                "film-2/source-1080",
                "film-1/source-1080",
                "film-3/source-1080"
            ]
        );
        assert_eq!(record.most_fetches_at_once, 1);
        assert!(
            downloads
                .list()
                .iter()
                .all(|d| d.manifest.state == State::Done)
        );
    }

    #[test]
    fn a_finished_download_has_its_subtitles_segments_thumbnails_and_posters() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let trickplay = Trickplay {
            width: 320,
            height: 180,
            columns: 2,
            rows: 2,
            count: 6,
            interval: Duration::from_secs(10),
        };
        let segments = vec![Segment {
            kind: SegmentKind::Intro,
            start: Duration::from_secs(5),
            end: Duration::from_secs(65),
        }];
        {
            let mut state = server.state.lock().unwrap();
            state.trickplay = Some(trickplay);
            state.tiles = vec![b"tile-a".to_vec(), b"tile-b".to_vec()];
            state.segments = segments.clone();
        }
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        downloads.run();

        let folder = account(dir.path()).join(FILM);
        let kept = manifest(dir.path(), FILM);
        assert_eq!(kept.state, State::Done);
        assert!(folder.join("media.mkv").is_file());
        // The 4K version has one subtitle file beside it, its fifth track.
        assert_eq!(
            kept.subtitles,
            [SubtitleFile {
                index: 5,
                format: "srt".into()
            }]
        );
        assert!(
            std::fs::read_to_string(folder.join("subtitles/5.srt"))
                .unwrap()
                .contains("Bonjour")
        );
        assert_eq!(kept.segments, segments);
        assert_eq!(kept.trickplay, Some(trickplay));
        assert_eq!(
            std::fs::read(folder.join("trickplay/320/0.jpg")).unwrap(),
            b"tile-a"
        );
        assert_eq!(
            std::fs::read(folder.join("trickplay/320/1.jpg")).unwrap(),
            b"tile-b"
        );
        assert!(folder.join("images/film-0-primary-300.jpg").is_file());
        assert!(folder.join("images/film-0-backdrop-1920.jpg").is_file());
        assert!(folder.join("images/film-0-logo-600.jpg").is_file());
        let Snapshot::Film(detail) = kept.title else {
            panic!("a film")
        };
        assert_eq!(*detail, film(&server, FILM));
    }

    #[test]
    fn a_subtitle_is_listed_only_once_its_file_is_there() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        // No subtitle can be written: a file stands where their folder goes.
        let folder = account(dir.path()).join(FILM);
        std::fs::write(folder.join("subtitles"), b"").unwrap();
        downloads.run();

        let kept = manifest(dir.path(), FILM);
        assert!(matches!(kept.state, State::Failed(_)));
        for subtitle in &kept.subtitles {
            assert!(
                folder.join(subtitle_name(subtitle)).is_file(),
                "{subtitle:?} listed without its file"
            );
        }
    }

    #[test]
    fn a_container_list_names_the_file_by_its_first_entry() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        let mut kept = manifest(dir.path(), FILM);
        kept.container = Some("mov,mp4,m4a".into());
        assert_eq!(kept.media_name(), "media.mov");
    }

    #[test]
    fn a_season_queues_each_of_its_episodes() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let season = item("series-0-s1");
        // Room for two episodes, not three: the season is refused whole.
        let disk = Arc::new(FakeDisk(AtomicU64::new(2 * 64 + MARGIN)));
        let downloads = open(dir.path(), &server, disk.clone());
        assert_eq!(
            downloads.queue_season(&item(SERIES), &season),
            Err(DownloadError::NoRoom {
                needed: 3 * 64 + MARGIN,
                free: 2 * 64 + MARGIN,
            })
        );
        assert!(downloads.list().is_empty());

        disk.0.store(3 * 64 + MARGIN, Ordering::SeqCst);
        assert_eq!(downloads.queue_season(&item(SERIES), &season), Ok(3));
        let queued: Vec<String> = downloads.list().into_iter().map(|d| d.item.0).collect();
        assert_eq!(
            queued,
            ["series-0-s1-e1", "series-0-s1-e2", "series-0-s1-e3"]
        );
        downloads.run();
        for id in &queued {
            let kept = manifest(dir.path(), id);
            assert_eq!(kept.state, State::Done);
            let Snapshot::Episode(episode, series) = kept.title else {
                panic!("an episode")
            };
            assert_eq!(&episode.item.id.0, id);
            assert_eq!(series.series.id, item(SERIES));
        }
        // Queued again, nothing is downloaded twice.
        assert_eq!(downloads.queue_season(&item(SERIES), &season), Ok(0));
    }

    #[test]
    fn the_next_episodes_download_together() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        // Room for two episodes, not three: the three are refused whole.
        let disk = Arc::new(FakeDisk(AtomicU64::new(2 * 64 + MARGIN)));
        let downloads = open(dir.path(), &server, disk.clone());
        assert_eq!(
            downloads.queue_next(&item(SERIES), 3),
            Err(DownloadError::NoRoom {
                needed: 3 * 64 + MARGIN,
                free: 2 * 64 + MARGIN,
            })
        );
        assert!(downloads.list().is_empty());

        disk.0.store(1 << 40, Ordering::SeqCst);
        // The fifth of season 2 is already on the phone: passed over.
        let fifth = episode(&server, "series-0-s2-e5");
        downloads
            .queue_episode(&fifth, &fifth.versions[0].id)
            .unwrap();
        // Season 1 and the first three of season 2 are watched; the fourth is started, not
        // watched: it comes first, then across the end of season 2.
        let before = server.asked().len();
        assert_eq!(downloads.queue_next(&item(SERIES), 3), Ok(3));
        let asked = server.asked()[before..].to_vec();
        assert_eq!(
            asked.iter().filter(|call| **call == "episodes").count(),
            2,
            "season 1, all watched, is not asked: {asked:?}"
        );
        let queued: Vec<String> = downloads.list().into_iter().map(|d| d.item.0).collect();
        assert_eq!(
            queued,
            [
                "series-0-s2-e5",
                "series-0-s2-e4",
                "series-0-s2-e6",
                "series-0-s3-e1"
            ]
        );
        // Asked again, the three after them.
        assert_eq!(downloads.queue_next(&item(SERIES), 3), Ok(3));
        assert_eq!(downloads.list().len(), 7);
    }

    #[test]
    fn the_next_downloaded_episode_follows_by_season_and_number() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        let queue = |id: &str| {
            let episode = episode(&server, id);
            let source = episode.versions[0].id.clone();
            downloads.queue_episode(&episode, &source).unwrap();
        };
        for id in [
            "series-0-s1-e1",
            "series-0-s1-e2",
            "series-0-s1-e3",
            "series-0-s2-e1",
            "series-0-s2-e3",
        ] {
            queue(id);
        }
        downloads.run();
        let next = |id: &str| {
            downloads
                .next_episode(&episode(&server, id))
                .map(|next| next.item.id.0)
        };
        assert_eq!(next("series-0-s1-e1").as_deref(), Some("series-0-s1-e2"));
        // Across the end of its season.
        assert_eq!(next("series-0-s1-e3").as_deref(), Some("series-0-s2-e1"));
        // The very next one is not downloaded: the one after it is not offered in its place.
        assert_eq!(next("series-0-s2-e1"), None);
        // Queued, not finished: it does not play yet.
        queue("series-0-s2-e2");
        assert_eq!(next("series-0-s2-e1"), None);
        downloads.run();
        assert_eq!(next("series-0-s2-e1").as_deref(), Some("series-0-s2-e2"));
        // The last one downloaded.
        assert_eq!(next("series-0-s2-e3"), None);
    }

    #[test]
    fn the_manifest_holds_no_url_and_no_token() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        server.state.lock().unwrap().trickplay = Some(Trickplay {
            width: 320,
            height: 180,
            columns: 2,
            rows: 2,
            count: 4,
            interval: Duration::from_secs(10),
        });
        server.state.lock().unwrap().tiles = vec![b"tile".to_vec()];
        // A trailer hosted elsewhere is an address too: the offline page shows none.
        server.state.lock().unwrap().trailers = crate::provider::Trailers {
            local: true,
            remote: Some("https://video.example.org/watch?v=tide".into()),
        };
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        downloads
            .queue_episode(&episode(&server, "series-0-s1-e1"), &source("source-1080"))
            .unwrap();
        downloads.run();
        let files = files_under(dir.path());
        assert!(files.iter().any(|f| f.ends_with("item.json")));
        for file in files {
            let bytes = std::fs::read(&file).unwrap();
            let text = String::from_utf8_lossy(&bytes);
            for secret in [
                "://",
                "example.org",
                "nowhere",
                "ApiKey",
                crate::fake::PASSWORD,
            ] {
                assert!(!text.contains(secret), "{} holds {secret}", file.display());
            }
        }
    }

    #[test]
    fn removing_a_download_deletes_its_folder() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        downloads
            .queue_film(&film(&server, "film-1"), &source("source-1080"))
            .unwrap();
        downloads.run();
        downloads.remove(&item(FILM)).unwrap();
        assert!(!account(dir.path()).join(FILM).exists());
        assert!(account(dir.path()).join("film-1").exists());
        let left: Vec<ItemId> = downloads.list().into_iter().map(|d| d.item).collect();
        assert_eq!(left, [item("film-1")]);
        assert_eq!(open(dir.path(), &server, roomy()).list().len(), 1);
    }

    fn play(id: &str, position: u64, played: bool) -> OfflinePlay {
        OfflinePlay {
            item: item(id),
            position: Duration::from_secs(position),
            played,
            play_count: u32::from(played),
            at: SystemTime::now(),
            sending: None,
        }
    }

    #[test]
    fn a_partial_rewatch_keeps_an_offline_watch() {
        let dir = tempfile::tempdir().unwrap();
        let journal = open(dir.path(), &fake(), roomy()).journal();
        std::fs::create_dir_all(account(dir.path())).unwrap();
        journal.record(play(FILM, 0, true)).unwrap();
        journal.record(play(FILM, 1200, false)).unwrap();
        let plays = journal.plays().unwrap();
        assert_eq!(plays.len(), 1);
        assert!(plays[0].played, "a rewatch does not unwatch");
        assert_eq!(plays[0].position, Duration::from_secs(1200));
        assert_eq!(plays[0].play_count, 1);
        // A second watch counts too.
        journal.record(play(FILM, 0, true)).unwrap();
        assert_eq!(journal.plays().unwrap()[0].play_count, 2);
    }

    #[test]
    fn two_plays_recorded_at_once_are_both_kept() {
        let server = fake();
        for round in 0..20 {
            let dir = tempfile::tempdir().unwrap();
            std::fs::create_dir_all(account(dir.path())).unwrap();
            let barrier = Arc::new(std::sync::Barrier::new(8));
            // Each Journal comes from its own Downloads, as two playbacks of one account do.
            let threads: Vec<_> = (0..8)
                .map(|n| {
                    let journal = open(dir.path(), &server, roomy()).journal();
                    let barrier = barrier.clone();
                    std::thread::spawn(move || {
                        barrier.wait();
                        journal
                            .record(play(&format!("item-{n}"), n, false))
                            .unwrap();
                    })
                })
                .collect();
            for thread in threads {
                thread.join().unwrap();
            }
            let kept = open(dir.path(), &server, roomy())
                .journal()
                .plays()
                .unwrap();
            assert_eq!(kept.len(), 8, "round {round}: {kept:?}");
        }
    }

    #[test]
    fn an_unreadable_journal_is_never_overwritten() {
        let dir = tempfile::tempdir().unwrap();
        let journal = open(dir.path(), &fake(), roomy()).journal();
        std::fs::create_dir_all(account(dir.path())).unwrap();
        let path = account(dir.path()).join("plays.json");
        std::fs::write(&path, b"{ not json").unwrap();
        assert!(journal.plays().is_err());
        // The new play is kept, and the file that could not be read is kept aside.
        journal.record(play(FILM, 600, false)).unwrap();
        assert_eq!(journal.plays().unwrap().len(), 1);
        let aside: Vec<_> = files_under(&account(dir.path()))
            .into_iter()
            .filter(|file| {
                file.file_name()
                    .unwrap()
                    .to_string_lossy()
                    .starts_with("plays.json.bad-")
            })
            .collect();
        assert_eq!(aside.len(), 1, "{aside:?}");
        assert_eq!(std::fs::read(&aside[0]).unwrap(), b"{ not json");
    }

    #[test]
    fn removing_a_running_download_stops_it() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        server.state.lock().unwrap().fetch_delay = Duration::from_millis(5);
        let downloads = Arc::new(open(dir.path(), &server, roomy()));
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        let running = {
            let downloads = downloads.clone();
            std::thread::spawn(move || downloads.run())
        };
        while downloads.list()[0].received == 0 {
            std::thread::sleep(Duration::from_millis(1));
        }
        downloads.remove(&item(FILM)).unwrap();
        running.join().unwrap();
        assert!(!account(dir.path()).join(FILM).exists());
        assert!(downloads.list().is_empty());
    }

    #[test]
    fn a_halted_run_stops_the_transfer_and_starts_no_other_download() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        for id in ["film-1", "film-2"] {
            downloads
                .queue_film(&film(&server, id), &source("source-1080"))
                .unwrap();
        }
        // Halfway through the first file, the phone's worker is stopped: the Wi-Fi is gone.
        let halt = Arc::new(AtomicBool::new(false));
        let halting = halt.clone();
        server.state.lock().unwrap().mid_download =
            Some((24, Box::new(move || halting.store(true, Ordering::SeqCst))));
        assert_eq!(downloads.run_until(&halt), Ran::Halted);
        let list = downloads.list();
        // Queued, not paused: it goes on by itself once a run is allowed again.
        assert_eq!(list[0].manifest.state, State::Queued);
        assert!(
            (24..64).contains(&list[0].received),
            "the part is kept: {}",
            list[0].received
        );
        assert_eq!(list[1].manifest.state, State::Queued);
        let fetches = server.state.lock().unwrap().record.fetches.clone();
        assert!(
            fetches
                .iter()
                .all(|fetch| fetch.0.handle == "film-1/source-1080"),
            "nothing else was fetched: {fetches:?}"
        );
    }

    #[test]
    fn a_download_the_network_cut_is_queued_again_and_the_run_waits() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        let never = AtomicBool::new(false);
        server.state.lock().unwrap().down = true;
        assert_eq!(downloads.run_until(&never), Ran::Waiting);
        assert_eq!(downloads.list()[0].manifest.state, State::Queued);

        // The network is back: the same run goes on with it, to the end.
        server.state.lock().unwrap().down = false;
        assert_eq!(downloads.run_until(&never), Ran::Finished);
        assert_eq!(downloads.list()[0].manifest.state, State::Done);
        assert_eq!(
            std::fs::read(account(dir.path()).join(FILM).join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 64)
        );
    }

    #[test]
    fn a_file_the_server_cannot_give_does_not_block_the_queue() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        for id in ["film-1", "film-2"] {
            downloads
                .queue_film(&film(&server, id), &source("source-1080"))
                .unwrap();
        }
        // The first file always fails on the server's side: no wait makes it come.
        server
            .state
            .lock()
            .unwrap()
            .media_fails
            .push((item("film-1"), 500));
        let never = AtomicBool::new(false);
        assert_eq!(downloads.run_until(&never), Ran::Finished);
        let state = |id: &str| {
            downloads
                .list()
                .into_iter()
                .find(|kept| kept.manifest.item() == &item(id))
                .unwrap()
                .manifest
                .state
        };
        assert_eq!(
            state("film-1"),
            State::Failed(ProviderError::Server(500).to_string())
        );
        assert_eq!(state("film-2"), State::Done);
    }

    #[test]
    fn a_file_larger_than_the_library_says_is_kept() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        // Rewritten since the library's last scan: the server sends 64 bytes, the library says 40.
        server.state.lock().unwrap().library_size = Some(40);
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        downloads.run();
        let kept = downloads.list()[0].clone();
        assert_eq!(kept.manifest.state, State::Done);
        assert_eq!(kept.manifest.size, Some(64));
        assert_eq!(
            std::fs::read(account(dir.path()).join(FILM).join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 64)
        );
        // Kept: no later run fetches it again.
        downloads.run();
        let record = &server.state.lock().unwrap().record;
        let media = record.fetches.iter();
        let media = media.filter(|fetch| fetch.0.kind == DownloadKind::Media);
        assert_eq!(media.count(), 1);
    }

    #[test]
    fn a_file_with_bytes_from_two_writers_is_never_shown_downloaded() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        // Halfway, another writer appends to the same part, as a second engine on the folder
        // would.
        let part = account(dir.path()).join(FILM).join("media.part");
        server.state.lock().unwrap().mid_download = Some((
            24,
            Box::new(move || {
                let mut file = std::fs::OpenOptions::new()
                    .append(true)
                    .open(&part)
                    .unwrap();
                file.write_all(b"another").unwrap();
            }),
        ));
        downloads.run();
        let kept = downloads.list()[0].clone();
        assert!(
            matches!(kept.manifest.state, State::Failed(_)),
            "{:?}",
            kept.manifest.state
        );
        let folder = account(dir.path()).join(FILM);
        assert!(!folder.join("media.mkv").exists());
        assert!(
            !folder.join("media.part").exists(),
            "the mixed part is kept"
        );
        assert_eq!(kept.manifest.validator, None);

        // Resumed, it comes again from its first byte, whole.
        downloads.resume(&item(FILM)).unwrap();
        downloads.run();
        assert_eq!(downloads.list()[0].manifest.state, State::Done);
        assert_eq!(
            std::fs::read(folder.join("media.mkv")).unwrap(),
            download_bytes("film-0/source-4k", 64)
        );
    }

    #[test]
    fn a_new_session_of_the_same_account_goes_on_with_the_same_queue() {
        let dir = tempfile::tempdir().unwrap();
        let server = fake();
        let downloads = open(dir.path(), &server, roomy());
        downloads
            .queue_film(&film(&server, FILM), &source("source-4k"))
            .unwrap();
        // Signed in again: the same account, another session.
        let again = fake();
        downloads.serve(Arc::new(again.clone())).unwrap();
        downloads.run();
        assert_eq!(downloads.list()[0].manifest.state, State::Done);
        assert!(
            server.state.lock().unwrap().record.fetches.is_empty(),
            "the old session was asked"
        );
        assert!(!again.state.lock().unwrap().record.fetches.is_empty());
        // Another account's session is refused: its downloads live in another folder.
        assert_eq!(
            downloads.serve(Arc::new(fake().on_server("server-2"))),
            Err(ProviderError::Forbidden)
        );
    }
}
