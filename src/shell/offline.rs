//! Bobine with no server (design #131, section 4). The first Home load that fails as unreachable
//! switches the window offline: the Home and the pages come from the downloads, the pill bar says
//! "Offline", and the server is tried again every `RETRY`, with one call and nothing else. Once it
//! answers, what was played offline is told (`Downloads::sync`), then the online Home comes back.
//! The session stays meanwhile: it was restored without a request, and none is made with it.

use std::path::PathBuf;
use std::rc::Rc;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, SystemTime};

use bobine::provider::{
    Episode, FilmDetail, ItemId, MediaServer, MediaSourceId, ProviderError, Season, SeriesDetail,
    Title, Trailers,
};
use gpui_kit::{Context, Task, Window};

use super::Shell;
use super::pages::Loadable;
use crate::downloads::{Download, Downloads, OfflinePlay, SYNC_EVERY, Snapshot, State, left};
use crate::film_page::Choices;
use crate::home_page::Reach;

/// How often the server is tried again while offline.
pub const RETRY: Duration = Duration::from_secs(30);

/// What a page says of a title that is not downloaded, offline.
pub const NOT_DOWNLOADED: &str = "This title is not downloaded: it needs the server.";

/// The window offline: the retry, which ends with it.
pub struct Offline {
    _retry: Task<()>,
    /// The server is being tried: a retry does not start another meanwhile.
    trying: bool,
    /// Set once the window is no longer offline: a retry still asking leaves the downloads alone.
    left: Arc<AtomicBool>,
}

/// A handle that ends once `reports` has and the journal was told to the server: a play begun
/// offline that ends once the server is back is told now, not at the next sync hours later, and
/// before the pages read the server again; so is one whose reports went to the journal after a
/// blip. `journaled`, asked once the reports are in, says whether the journal holds the play. The
/// downloads are not checked: that waits for the next sync.
pub(super) fn told_after(
    reports: std::thread::JoinHandle<()>,
    store: Arc<Downloads>,
    journaled: impl FnOnce() -> bool + Send + 'static,
) -> std::thread::JoinHandle<()> {
    std::thread::spawn(move || {
        let _ = reports.join();
        if !journaled() {
            return;
        }
        if let Err(error) = store.tell_plays() {
            eprintln!("bobine: the offline plays could not be told: {error}");
        }
    })
}

impl Drop for Offline {
    fn drop(&mut self) {
        self.left.store(true, Ordering::SeqCst);
    }
}

/// One try of the server: one call, then, once it answers, the offline plays told. Nothing is
/// synced once `left` is set: the account signed out meanwhile.
fn reconnect(
    server: &dyn MediaServer,
    store: Option<&Downloads>,
    left: &AtomicBool,
) -> Result<(), ProviderError> {
    server.libraries()?;
    if left.load(Ordering::SeqCst) {
        return Ok(());
    }
    if let Some(store) = store
        && let Err(error) = store.sync()
    {
        eprintln!("bobine: the downloads could not be synced: {error}");
    }
    Ok(())
}

/// The Home offline: what is downloaded, and where the viewer stopped in it.
pub struct OfflineHome {
    /// The films and episodes started, the last played first.
    pub resume: Rc<[Title]>,
    pub films: Rc<[Title]>,
    /// The series of the episodes downloaded.
    pub series: Rc<[Title]>,
}

/// A series page from its downloaded episodes.
pub struct OfflineSeries {
    pub detail: SeriesDetail,
    pub seasons: Vec<Season>,
    /// The episodes of each season, in order.
    pub episodes: Vec<(ItemId, Vec<Episode>)>,
    /// The first not watched, else the first.
    pub next: Option<Episode>,
}

/// The finished downloads.
fn finished(listed: &[Download]) -> impl Iterator<Item = &Download> {
    listed.iter().filter(|d| d.manifest.state == State::Done)
}

fn play_of<'a>(plays: &'a [OfflinePlay], item: &ItemId) -> Option<&'a OfflinePlay> {
    plays.iter().find(|play| &play.item == item)
}

/// The Home from the downloads: "Continue watching" from the plays and the resume points kept,
/// then the films and the series downloaded.
pub fn offline_home(listed: &[Download], plays: &[OfflinePlay]) -> OfflineHome {
    let mut started: Vec<(Option<SystemTime>, Title)> = Vec::new();
    let mut films: Vec<Title> = Vec::new();
    let mut series: Vec<Title> = Vec::new();
    for download in finished(listed) {
        let play = play_of(plays, &download.item);
        match &download.manifest.title {
            Snapshot::Film(detail) => {
                let mut film = detail.film.clone();
                left(&mut film, play);
                if film.resume.is_some() {
                    started.push((play.map(|p| p.at), Title::Film(film.clone())));
                }
                films.push(Title::Film(film));
            }
            Snapshot::Episode(episode, detail) => {
                let mut episode = (**episode).clone();
                left(&mut episode.item, play);
                if episode.item.resume.is_some() {
                    started.push((play.map(|p| p.at), Title::Episode(episode)));
                }
                if !series.iter().any(|s| s.id() == &detail.series.id) {
                    series.push(Title::Series(detail.series.clone()));
                }
            }
        }
    }
    // The last played first; what the journal does not know after, in the order of the queue.
    started.sort_by_key(|started| std::cmp::Reverse(started.0));
    OfflineHome {
        resume: started.into_iter().map(|(_, title)| title).collect(),
        films: films.into(),
        series: series.into(),
    }
}

/// A film's page from its download, and the version downloaded. What needs the server (the cast's
/// pages, similar titles, the collection, the trailer) is left out.
pub fn offline_film(
    listed: &[Download],
    plays: &[OfflinePlay],
    id: &ItemId,
) -> Option<(FilmDetail, MediaSourceId)> {
    finished(listed).find_map(|download| match &download.manifest.title {
        Snapshot::Film(detail) if &download.item == id => {
            let mut detail = (**detail).clone();
            left(&mut detail.film, play_of(plays, id));
            detail.cast.clear();
            detail.similar.clear();
            detail.tmdb = None;
            detail.tmdb_collection = None;
            detail.trailers = Trailers::default();
            Some((detail, download.manifest.source.clone()))
        }
        _ => None,
    })
}

/// A series' page from its downloaded episodes, by season.
pub fn offline_series(
    listed: &[Download],
    plays: &[OfflinePlay],
    id: &ItemId,
) -> Option<OfflineSeries> {
    let mut detail: Option<SeriesDetail> = None;
    let mut episodes: Vec<Episode> = Vec::new();
    for download in finished(listed) {
        if let Snapshot::Episode(episode, series) = &download.manifest.title
            && &episode.series == id
        {
            let mut episode = (**episode).clone();
            left(&mut episode.item, play_of(plays, &download.item));
            episodes.push(episode);
            detail.get_or_insert_with(|| (**series).clone());
        }
    }
    let mut detail = detail?;
    detail.cast.clear();
    detail.similar.clear();
    detail.tmdb = None;
    detail.trailers = Trailers::default();
    episodes.sort_by_key(|episode| (episode.season_number, episode.number));
    let mut seasons: Vec<Season> = Vec::new();
    let mut by_season: Vec<(ItemId, Vec<Episode>)> = Vec::new();
    for episode in &episodes {
        if !seasons.iter().any(|season| season.id == episode.season) {
            seasons.push(Season {
                id: episode.season.clone(),
                name: episode
                    .season_number
                    .map_or("Specials".into(), |number| format!("Season {number}")),
                number: episode.season_number,
                unwatched: 0,
                episodes: None,
            });
            by_season.push((episode.season.clone(), Vec::new()));
        }
        if let Some((_, shown)) = by_season.iter_mut().find(|(s, _)| s == &episode.season) {
            shown.push(episode.clone());
        }
    }
    for season in &mut seasons {
        let unwatched = episodes
            .iter()
            .filter(|e| e.season == season.id && !e.item.watched)
            .count();
        season.unwatched = u32::try_from(unwatched).unwrap_or(u32::MAX);
    }
    let next = episodes
        .iter()
        .find(|episode| !episode.item.watched)
        .or(episodes.first())
        .cloned();
    Some(OfflineSeries {
        detail,
        seasons,
        episodes: by_season,
        next,
    })
}

/// The downloaded episode after `episode` in its series, in the order of its seasons: what the
/// card offers at the end of an episode offline, where the server cannot say what comes next.
pub fn next_downloaded(listed: &[Download], episode: &Episode) -> Option<Episode> {
    let order = |e: &Episode| (e.season_number, e.number);
    finished(listed)
        .filter_map(|download| match &download.manifest.title {
            Snapshot::Episode(after, _)
                if after.series == episode.series && order(after) > order(episode) =>
            {
                Some((**after).clone())
            }
            _ => None,
        })
        .min_by_key(order)
}

/// A downloaded image, at the width asked when it was kept at it, else at the width it was kept
/// at: the pages draw some at another width than the download keeps.
pub fn downloaded_image(
    folders: &[PathBuf],
    image: &bobine::provider::ImageRef,
    width: u32,
) -> Option<Vec<u8>> {
    let exact = crate::downloads::image_name(image, width);
    if let Some(bytes) = folders
        .iter()
        .find_map(|folder| std::fs::read(folder.join(&exact)).ok())
    {
        return Some(bytes);
    }
    // The same name at any width: `<item>-<kind>-<width>.jpg`.
    let any = crate::downloads::image_name(image, 0);
    let dir = any.parent()?;
    let name = any.file_name()?.to_str()?;
    let prefix = name.strip_suffix("0.jpg")?;
    folders.iter().find_map(|folder| {
        let found = std::fs::read_dir(folder.join(dir))
            .ok()?
            .filter_map(Result::ok)
            .find(|entry| {
                entry
                    .file_name()
                    .to_str()
                    .is_some_and(|file| file.starts_with(prefix) && file.ends_with(".jpg"))
            })?;
        std::fs::read(found.path()).ok()
    })
}

impl Shell {
    /// The server could not be reached: the window runs on the downloads.
    pub fn is_offline(&self) -> bool {
        self.offline.is_some()
    }

    /// The server is being tried again: the page's mark climbs back while it is asked.
    pub fn asking_server(&self) -> bool {
        self.offline.as_ref().is_some_and(|offline| offline.trying)
    }

    /// Try again: the server is tried now, not at the next retry.
    pub fn try_server_again(&mut self, cx: &mut Context<Self>) {
        self.retry(cx);
        cx.notify();
    }

    /// The session's server, unless it cannot be reached: nothing is asked of it then.
    pub(super) fn reachable(&self) -> Option<Arc<dyn MediaServer>> {
        self.server.clone().filter(|_| self.offline.is_none())
    }

    /// Whether a download's play may ask the server; `None` with no session.
    pub(super) fn reach(&self) -> Option<Reach> {
        let server = self.server.clone()?;
        Some(match self.offline {
            Some(_) => Reach::Offline,
            None => Reach::Online(server),
        })
    }

    /// A load of the Home failed: when the server cannot be reached, the window goes offline.
    pub(super) fn home_failed(&mut self, error: &ProviderError, cx: &mut Context<Self>) {
        if matches!(error, ProviderError::Unreachable(_))
            && self.offline.is_none()
            && self.server.is_some()
        {
            self.go_offline(cx);
        }
    }

    fn go_offline(&mut self, cx: &mut Context<Self>) {
        let retry = cx.spawn(async move |this, cx| {
            loop {
                cx.background_executor().timer(RETRY).await;
                if this.update(cx, |shell, cx| shell.retry(cx)).is_err() {
                    break;
                }
            }
        });
        self.offline = Some(Offline {
            _retry: retry,
            trying: false,
            left: Arc::default(),
        });
        self.hero_ticker = None;
        // The page stays: the Home's rows cross-fade to the downloads'.
        self.cross_fade_home(cx);
        self.load_offline_home(cx);
        cx.notify();
    }

    /// One call, the cheapest the session has; once it answers, the offline plays are told before
    /// anything else is asked.
    fn retry(&mut self, cx: &mut Context<Self>) {
        let Some(server) = self.server.clone() else {
            return;
        };
        let Some(offline) = &mut self.offline else {
            return;
        };
        if offline.trying {
            return;
        }
        offline.trying = true;
        let store = self.downloads.store.clone();
        let asked = server.clone();
        let left = offline.left.clone();
        let task = cx
            .background_executor()
            .spawn(async move { reconnect(&*asked, store.as_deref(), &left) });
        cx.spawn(async move |this, cx| {
            let back = task.await;
            this.update(cx, |shell, cx| shell.retried(&server, back, cx))
                .ok();
        })
        .detach();
    }

    fn retried(
        &mut self,
        session: &Arc<dyn MediaServer>,
        back: Result<(), ProviderError>,
        cx: &mut Context<Self>,
    ) {
        // Signed out, or another account signed in, meanwhile.
        if !self
            .server
            .as_ref()
            .is_some_and(|now| Arc::ptr_eq(now, session))
        {
            return;
        }
        let Some(offline) = &mut self.offline else {
            return;
        };
        offline.trying = false;
        match back {
            Ok(()) => self.go_online(cx),
            Err(error @ ProviderError::SessionExpired) => {
                self.failed(error, cx);
            }
            Err(_) => {}
        }
        cx.notify();
    }

    /// The server answers again, and was told what was played: the online Home comes back.
    fn go_online(&mut self, cx: &mut Context<Self>) {
        self.offline = None;
        if !self.synced {
            self.synced = true;
            self.sync_every(cx);
        }
        self.cross_fade_home(cx);
        self.home.offline = None;
        self.load_home(cx);
        self.load_stats(cx);
        self.refresh_downloads(cx);
        self.run_downloads(cx);
        // The pictures read from the downloads go: the server's, at the width drawn, come.
        for key in std::mem::take(&mut self.read_offline) {
            if let Some(gone) = self.images.cache.remove(&key) {
                cx.drop_image(gone, None);
            }
        }
        // The pages open were built from the downloads: the server's whole ones replace them.
        for depth in 0..self.details.len() {
            self.load_detail(depth, true, cx);
        }
        for depth in 0..self.series_pages.len() {
            self.load_series(depth, false, None, cx);
        }
    }

    /// The rows the Home shows now fade out under those that come: the page is not drawn
    /// again from nothing.
    fn cross_fade_home(&mut self, cx: &mut Context<Self>) {
        let now = cx.background_executor().now();
        self.home.leaving = crate::screens::Leaving::of(self, now);
    }

    /// The downloads are told to the server and checked against it: at a start online, then
    /// every `SYNC_EVERY` while the server answers.
    pub(super) fn sync_downloads(&mut self, cx: &mut Context<Self>) {
        if self.offline.is_some() {
            return;
        }
        let Some(store) = self.downloads.store.clone() else {
            return;
        };
        self.work(
            cx,
            move || {
                if let Err(error) = store.sync() {
                    eprintln!("bobine: the downloads could not be synced: {error}");
                }
            },
            |shell, (), cx| shell.refresh_downloads(cx),
        );
    }

    /// The first sync of the session, once the server answered; then one every `SYNC_EVERY`.
    /// The queue of downloads and the history are read then too.
    pub(super) fn sync_once(&mut self, cx: &mut Context<Self>) {
        if self.synced {
            return;
        }
        self.synced = true;
        self.sync_downloads(cx);
        self.sync_every(cx);
        self.run_downloads(cx);
        self.load_stats(cx);
    }

    /// The syncs after the first, every `SYNC_EVERY` (none while offline).
    fn sync_every(&mut self, cx: &mut Context<Self>) {
        self.sync_timer = Some(cx.spawn(async move |this, cx| {
            loop {
                cx.background_executor().timer(SYNC_EVERY).await;
                if this
                    .update(cx, |shell, cx| shell.sync_downloads(cx))
                    .is_err()
                {
                    break;
                }
            }
        }));
    }

    /// The offline plays kept, read again: what the Home and the pages resume from.
    fn journal_plays(&self) -> Vec<OfflinePlay> {
        let store = self.downloads.store.as_ref();
        store
            .and_then(|store| store.journal().plays().ok())
            .unwrap_or_default()
    }

    /// The Home from the downloads.
    pub(super) fn load_offline_home(&mut self, cx: &mut Context<Self>) {
        self.refresh_downloads(cx);
        let home = offline_home(&self.downloads.listed, &self.journal_plays());
        self.home.go_offline(home);
        cx.notify();
    }

    /// The folders of the downloads: where the pictures are found offline.
    pub(super) fn downloaded_folders(&self) -> Vec<PathBuf> {
        let Some(store) = &self.downloads.store else {
            return Vec::new();
        };
        let listed = self.downloads.listed.iter();
        listed
            .map(|download| store.folder(&download.item))
            .collect()
    }

    /// The film page at `depth` from its download.
    pub(super) fn load_detail_offline(&mut self, depth: usize) {
        let plays = self.journal_plays();
        let Some(page) = self.details.get_mut(depth) else {
            return;
        };
        match offline_film(&self.downloads.listed, &plays, &page.id) {
            Some((detail, source)) => {
                let mut choices = Choices::new(&detail.versions);
                if let Some(at) = detail.versions.iter().position(|v| v.id == source) {
                    choices.set_version(&detail.versions, at);
                }
                page.choices = Some(choices);
                page.detail = Loadable::Ready(detail);
            }
            None if !matches!(page.detail, Loadable::Ready(_)) => {
                page.detail = Loadable::Failed(NOT_DOWNLOADED);
            }
            None => {}
        }
    }

    /// Back from an offline play: the Home and the pages open read the journal again.
    pub(super) fn after_offline_playback(&mut self, cx: &mut Context<Self>) {
        self.load_offline_home(cx);
        for depth in 0..self.details.len() {
            self.load_detail_offline(depth);
        }
        for depth in 0..self.series_pages.len() {
            self.load_series_offline(depth);
        }
    }

    /// The server stopped answering (`--screen home-offline`): the window goes offline as a
    /// failed load of the Home would make it.
    #[cfg(feature = "harness")]
    pub fn harness_offline(&mut self, cx: &mut Context<Self>) {
        self.go_offline(cx);
    }

    /// Signs out and removes the account's downloads.
    pub fn sign_out_removing(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.sign_out_and(true, window, cx);
    }
}

#[cfg(test)]
mod tests {
    use std::cell::RefCell;
    use std::path::Path;
    use std::sync::Arc;
    use std::time::SystemTime;

    use bobine::provider::{Connector, ItemId, MediaServer, Trickplay};
    use gpui_kit::{TestAppContext, VisualTestContext, WindowHandle};

    use super::*;
    use crate::downloads::{Disk, Downloads, Journal, OfflinePlay};
    use crate::fake::{FILM, FakeDisk, FakeServer, MemoryKeyring, Record, SERIES};
    use crate::home_page::PlayTarget;
    use crate::instance::Request;
    use crate::navigation::Screen;
    use crate::player::PlayerEvent;
    use crate::player::fake::{Call, FakePlayer};

    const ROOMY: u64 = 1 << 40;
    /// The episode of the series that is downloaded: the next one to watch.
    const EPISODE: &str = "series-0-s2-e5";

    /// A 1 x 1 picture: a tile of thumbnails the size of its single thumbnail.
    const TILE: &[u8] = &[
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0xF8,
        0xCF, 0xC0, 0xF0, 0x1F, 0x00, 0x05, 0x00, 0x01, 0xFF, 0x89, 0x99, 0x3D, 0x1D, 0x00, 0x00,
        0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];

    type Calls = std::rc::Rc<RefCell<Vec<Call>>>;

    fn item(id: &str) -> ItemId {
        ItemId(id.into())
    }

    fn disk() -> Arc<dyn Disk> {
        FakeDisk::with(ROOMY)
    }

    /// The account's downloads under `dir`, as Bobine opens them.
    fn downloads_in(server: &FakeServer, dir: &Path) -> Downloads {
        Downloads::open(dir, Arc::new(server.clone()), disk()).unwrap()
    }

    /// A film, with its thumbnails, and the next episode of a series, downloaded whole under
    /// `dir` while the server answered.
    fn downloaded(server: &FakeServer, dir: &Path) {
        {
            let mut state = server.state.lock().unwrap();
            state.trickplay = Some(Trickplay {
                width: 1,
                height: 1,
                columns: 1,
                rows: 1,
                count: 2,
                interval: Duration::from_secs(10),
            });
            state.tiles = vec![TILE.to_vec()];
        }
        let downloads = downloads_in(server, dir);
        let film = server.film(&item(FILM)).unwrap();
        downloads.queue_film(&film, &film.versions[0].id).unwrap();
        let Title::Episode(episode) = server.title(&item(EPISODE)).unwrap() else {
            panic!("an episode");
        };
        downloads
            .queue_episode(&episode, &episode.versions[0].id)
            .unwrap();
        downloads.run();
    }

    /// The journal of the account's downloads under `dir`.
    fn journal(server: &FakeServer, dir: &Path) -> Journal {
        downloads_in(server, dir).journal()
    }

    /// The film played offline up to ten minutes, before this start.
    fn played_ten_minutes(server: &FakeServer, dir: &Path) {
        journal(server, dir)
            .record(OfflinePlay {
                item: item(FILM),
                position: Duration::from_secs(600),
                played: false,
                play_count: 0,
                at: SystemTime::now(),
                sending: None,
            })
            .unwrap();
    }

    /// The server goes down, and forgets what it was asked.
    fn down(server: &FakeServer) {
        let mut state = server.state.lock().unwrap();
        state.down = true;
        state.record = Record::default();
    }

    /// Bobine started on the kept session of `server`, its downloads under `dir`.
    fn window_on(server: &FakeServer, dir: &Path, cx: &mut TestAppContext) -> WindowHandle<Shell> {
        let root = dir.to_path_buf();
        let connector: Arc<dyn Connector> = Arc::new(server.clone());
        let window = cx.add_window(|_, cx| {
            crate::keys::bind(cx);
            let mut shell = Shell::new(
                None,
                Box::new(move || Ok(connector)),
                None,
                Arc::new(MemoryKeyring::default()),
                cx,
            );
            shell.downloads_at(root, disk());
            shell
        });
        cx.run_until_parked();
        window
    }

    /// What was downloaded, then Bobine started again with the server down.
    fn offline_start(
        cx: &mut TestAppContext,
    ) -> (FakeServer, WindowHandle<Shell>, tempfile::TempDir) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        down(&server);
        let window = window_on(&server, dir.path(), cx);
        (server, window, dir)
    }

    fn drawn(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> VisualTestContext {
        let visual = VisualTestContext::from_window((*window).into(), cx);
        visual.run_until_parked();
        visual
    }

    fn ids(titles: &[Title]) -> Vec<String> {
        titles.iter().map(|title| title.id().0.clone()).collect()
    }

    /// Where the file of the download of `id` is: what the player is given to open.
    fn file_of(server: &FakeServer, dir: &Path, id: &str) -> String {
        let downloads = downloads_in(server, dir);
        let local = downloads.local(&item(id)).expect("downloaded");
        downloads
            .folder(&item(id))
            .join(local.manifest.media_name())
            .to_string_lossy()
            .into_owned()
    }

    /// What the player was given to open, in order.
    fn opened(calls: &Calls) -> Vec<String> {
        calls
            .borrow()
            .iter()
            .filter_map(|call| match call {
                Call::Load { url, .. } => Some(url.clone()),
                _ => None,
            })
            .collect()
    }

    /// A fake player for the next play, which the window will drive, and what it will be given.
    fn player_in(
        window: &WindowHandle<Shell>,
        events: Vec<PlayerEvent>,
        cx: &mut TestAppContext,
    ) -> Calls {
        let player = FakePlayer::default();
        let calls = player.calls.clone();
        player.queued.borrow_mut().extend(events);
        window
            .update(cx, |shell, _, _| shell.fake_player = Some(player))
            .unwrap();
        calls
    }

    /// The film page's Play, pressed.
    fn play_the_film(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| shell.open_film(item(FILM), cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, window, cx| {
                shell.play_film(crate::film_page::From::Resume, window, cx)
            })
            .unwrap();
        cx.run_until_parked();
    }

    /// What was asked of the server since it had been asked `before` requests.
    fn asked_since(server: &FakeServer, before: usize) -> Vec<&'static str> {
        server.asked()[before..].to_vec()
    }

    /// Reports end on a thread of their own: waits for `done`, up to two seconds.
    fn eventually(done: impl Fn() -> bool) {
        for _ in 0..200 {
            if done() {
                return;
            }
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    #[gpui_kit::test]
    fn a_start_with_no_server_opens_the_offline_home(cx: &mut TestAppContext) {
        let (_server, window, _dir) = offline_start(cx);
        window
            .update(cx, |shell, _, _| {
                assert!(shell.is_offline());
                assert_eq!(shell.navigator.current(), Screen::Home);
                assert!(shell.login.is_none(), "the kept session stays");
            })
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("offline-pill").is_some());
        assert!(visual.debug_bounds("home-row Movies").is_some());
        assert!(visual.debug_bounds("home-row Series").is_some());
    }

    #[gpui_kit::test]
    fn offline_shows_first_in_the_tools(cx: &mut TestAppContext) {
        let (_server, window, _dir) = offline_start(cx);
        let mut visual = drawn(&window, cx);
        let tools = visual.debug_bounds("tool-bar").expect("the tools' capsule");
        let pill = visual.debug_bounds("offline-pill").expect("the pill");
        let search = visual.debug_bounds("nav-search").expect("the magnifier");
        assert!(
            tools.contains(&pill.origin) && tools.contains(&pill.bottom_right()),
            "{pill:?} in {tools:?}"
        );
        assert!(pill.right() <= search.left(), "{pill:?} before {search:?}");
    }

    #[gpui_kit::test]
    fn a_start_with_no_server_asks_nothing_before_the_switch(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        // One more episode waits in the queue.
        let Title::Episode(queued) = server.title(&item("series-0-s2-e6")).unwrap() else {
            panic!("an episode");
        };
        downloads_in(&server, dir.path())
            .queue_episode(&queued, &queued.versions[0].id)
            .unwrap();
        down(&server);
        let window = window_on(&server, dir.path(), cx);
        window
            .update(cx, |shell, _, _| assert!(shell.is_offline()))
            .unwrap();
        let asked = server.asked();
        for call in ["watch_history", "download_plan", "fetch"] {
            assert!(!asked.contains(&call), "{call} asked: {asked:?}");
        }
    }

    #[gpui_kit::test]
    fn the_offline_home_shows_only_downloaded_titles(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        played_ten_minutes(&server, dir.path());
        down(&server);
        let window = window_on(&server, dir.path(), cx);
        window
            .update(cx, |shell, _, _| {
                let home = shell.home.offline.as_ref().expect("the offline Home");
                assert_eq!(ids(&home.films), [FILM]);
                assert_eq!(ids(&home.series), [SERIES]);
                assert_eq!(ids(&home.resume), [FILM]);
                assert!(
                    matches!(&home.resume[0], Title::Film(film)
                        if film.resume == Some(Duration::from_secs(600))),
                    "where the offline play stopped"
                );
                assert!(shell.home.featured().is_empty(), "no header");
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn nothing_is_asked_of_the_server_while_offline_but_the_retry(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        let before = server.asked().len();
        // The pages and their pictures come from the download folder.
        window
            .update(cx, |shell, _, cx| shell.open_film(item(FILM), cx))
            .unwrap();
        drawn(&window, cx);
        window
            .update(cx, |shell, _, cx| {
                shell.go_back(cx);
                shell.open_series(item(SERIES), cx);
            })
            .unwrap();
        drawn(&window, cx);
        cx.executor().advance_clock(RETRY - Duration::from_secs(1));
        cx.run_until_parked();
        assert_eq!(asked_since(&server, before), [] as [&str; 0]);
        cx.executor().advance_clock(Duration::from_secs(1));
        cx.run_until_parked();
        assert_eq!(asked_since(&server, before), ["libraries"]);
    }

    #[gpui_kit::test]
    fn reconnecting_syncs_then_brings_the_online_home_back(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        played_ten_minutes(&server, dir.path());
        down(&server);
        let window = window_on(&server, dir.path(), cx);
        let before = server.asked().len();
        server.state.lock().unwrap().down = false;
        cx.executor().advance_clock(RETRY);
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.is_offline());
                assert!(shell.home.offline.is_none());
                assert!(!shell.home.featured().is_empty(), "the online Home is back");
            })
            .unwrap();
        let asked = asked_since(&server, before);
        assert_eq!(asked.first(), Some(&"libraries"), "{asked:?}");
        let told = asked.iter().position(|call| *call == "set_user_data");
        let home = asked.iter().position(|call| *call == "featured");
        assert!(
            matches!((told, home), (Some(told), Some(home)) if told < home),
            "the offline play is told, then the Home asked: {asked:?}"
        );
    }

    #[gpui_kit::test]
    fn offline_pages_hide_my_list_and_watched(cx: &mut TestAppContext) {
        let (_server, window, _dir) = offline_start(cx);
        window
            .update(cx, |shell, _, cx| shell.open_film(item(FILM), cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-play").is_some());
        assert!(visual.debug_bounds("film-watched").is_none());
        assert!(visual.debug_bounds("film-list").is_none());
        window
            .update(cx, |shell, _, cx| {
                shell.go_back(cx);
                shell.open_series(item(SERIES), cx);
            })
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("episode 0").is_some());
        assert!(visual.debug_bounds("series-list").is_none());
        assert!(visual.debug_bounds("season-watched").is_none());
        assert!(
            visual.debug_bounds("episode-watched 0").is_none(),
            "an episode's check needs the server too"
        );
    }

    #[gpui_kit::test]
    fn offline_a_series_page_asks_no_episodes_to_come(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        server.state.lock().unwrap().upcoming = vec![bobine_core::upcoming::Dated {
            season: Some(2),
            number: Some(7),
            title: Some("Slack Water".into()),
            day: bobine_core::upcoming::Day::parse("2026-10-20"),
            held: false,
        }];
        window
            .update(cx, |shell, _, cx| shell.open_series(item(SERIES), cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("episode 0").is_some());
        assert!(visual.debug_bounds("upcoming").is_none());
        assert!(
            !server.asked().contains(&"upcoming"),
            "nothing asked: {:?}",
            server.asked()
        );
    }

    #[gpui_kit::test]
    fn offline_the_end_of_an_episode_offers_the_next_downloaded_one(cx: &mut TestAppContext) {
        const NEXT: &str = "series-0-s3-e1";
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        // The first episode of the next season is downloaded too; the rest of this one is not.
        let downloads = downloads_in(&server, dir.path());
        let Title::Episode(next) = server.title(&item(NEXT)).unwrap() else {
            panic!("an episode");
        };
        downloads
            .queue_episode(&next, &next.versions[0].id)
            .unwrap();
        downloads.run();
        let Title::Episode(episode) = server.title(&item(EPISODE)).unwrap() else {
            panic!("an episode");
        };
        down(&server);
        let window = window_on(&server, dir.path(), cx);
        player_in(
            &window,
            vec![
                PlayerEvent::Loaded,
                PlayerEvent::Duration(2880.),
                PlayerEvent::Position(2879.),
                PlayerEvent::EndOfFile,
            ],
            cx,
        );
        window
            .update(cx, |shell, _, cx| shell.open_series(item(SERIES), cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, window, cx| {
                shell.play_episode(episode, window, cx)
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, window, cx| shell.tick(window, cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                let offered = match shell.up_next.episode() {
                    Some(crate::series_page::Next::Episode(episode)) => {
                        Some(episode.item.id.0.clone())
                    }
                    _ => None,
                };
                assert_eq!(offered.as_deref(), Some(NEXT));
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn offline_a_playlist_says_it_needs_the_server(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        let window = window_on(&server, dir.path(), cx);
        window
            .update(cx, |shell, _, cx| {
                shell.open_playlist(item("playlist-watchlist"), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let entry = window
            .read_with(cx, |shell, _| {
                match &shell.playlist_pages.last().expect("the page").entries {
                    Loadable::Ready(entries) => entries[0].clone(),
                    _ => panic!("the playlist is not shown"),
                }
            })
            .unwrap();
        down(&server);
        window
            .update(cx, |shell, _, cx| shell.go_offline(cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, window, cx| {
                shell.play_entry(entry, true, window, cx)
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, window, cx| {
                assert_eq!(shell.notice, Some("This needs the server."), "its Play");
                shell.notice = None;
                // `bobine open episode <id>`, of an episode not downloaded.
                shell.asked(
                    Request::Open(crate::instance::Kind::Episode, item("series-0-s1-e1")),
                    window,
                    cx,
                );
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.notice, Some("This needs the server."), "the launcher");
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn pages_built_from_downloads_are_read_again_once_online(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        window
            .update(cx, |shell, _, cx| {
                shell.open_film(item(FILM), cx);
                shell.open_series(item(SERIES), cx);
            })
            .unwrap();
        drawn(&window, cx);
        server.state.lock().unwrap().down = false;
        cx.executor().advance_clock(RETRY);
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.is_offline());
                let Loadable::Ready(film) = &shell.details[0].detail else {
                    panic!("the film page");
                };
                assert!(!film.cast.is_empty(), "the server's page, with its cast");
                let Loadable::Ready(series) = &shell.series_pages[0].detail else {
                    panic!("the series page");
                };
                assert!(!series.cast.is_empty(), "the server's page, with its cast");
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn a_picture_read_offline_is_read_again_once_online(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        let backdrop = (server.state.lock().unwrap().films.iter())
            .find(|film| film.id.0 == FILM)
            .and_then(|film| film.backdrop.clone())
            .expect("a backdrop");
        window
            .update(cx, |shell, _, cx| shell.open_film(item(FILM), cx))
            .unwrap();
        drawn(&window, cx);
        window
            .update(cx, |shell, _, _| {
                let key = crate::images::Key::new(&backdrop, crate::images::BACKDROP);
                assert!(
                    shell.images.cache.peek(&key).is_some(),
                    "read from the download"
                );
            })
            .unwrap();
        server.state.lock().unwrap().down = false;
        cx.executor().advance_clock(RETRY);
        cx.run_until_parked();
        drawn(&window, cx);
        let asked = server.state.lock().unwrap().record.images.clone();
        assert!(
            asked.iter().any(|(image, _)| image == &backdrop),
            "the server's picture takes its place: {asked:?}"
        );
    }

    #[gpui_kit::test]
    fn nothing_is_asked_of_seerr_offline(cx: &mut TestAppContext) {
        let (_server, window, _dir) = offline_start(cx);
        let poster = bobine::requests::TmdbImage("/poster-offline".into());
        window
            .update(cx, |shell, _, cx| {
                shell.seerr.client = Some(Arc::new(crate::fake_seerr::FakeSeerr::default()));
                shell.tmdb_image(Some(&poster), 300, cx);
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                let key = crate::images::Key::tmdb(&poster, 300);
                assert!(
                    shell.images.cache.peek(&key).is_none(),
                    "no picture from Seerr"
                );
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn the_dimmed_entries_open_as_soon_as_the_fade_back_online_starts(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        // The pill fades slowly here: it is still fading out whatever the machine's load.
        window
            .update(cx, |shell, _, _| {
                shell.offline_pill =
                    crate::motion::Fade::starting_at(Duration::from_secs(600), true)
            })
            .unwrap();
        drawn(&window, cx);
        server.state.lock().unwrap().down = false;
        cx.executor().advance_clock(RETRY);
        cx.run_until_parked();
        let mut visual = drawn(&window, cx);
        assert!(
            visual.debug_bounds("offline-pill").is_some(),
            "the pill is still fading out"
        );
        let at = visual
            .debug_bounds("nav Movies")
            .expect("the bar's entry")
            .center();
        visual.simulate_click(at, gpui_kit::Modifiers::none());
        visual.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.is_offline());
                assert_ne!(shell.navigator.current(), Screen::Home, "the entry opened");
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn play_still_works_after_pressing_watched_offline(cx: &mut TestAppContext) {
        let (server, window, dir) = offline_start(cx);
        let calls = player_in(&window, vec![PlayerEvent::Loaded], cx);
        window
            .update(cx, |shell, _, cx| shell.open_film(item(FILM), cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, cx| shell.toggle_watched(cx))
            .unwrap();
        cx.run_until_parked();
        // Play on the same page.
        window
            .update(cx, |shell, window, cx| {
                shell.play_film(crate::film_page::From::Resume, window, cx)
            })
            .unwrap();
        cx.run_until_parked();
        assert_eq!(opened(&calls), [file_of(&server, dir.path(), FILM)]);
    }

    #[test]
    fn a_retry_still_asking_at_a_sign_out_leaves_the_downloads_alone() {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        played_ten_minutes(&server, dir.path());
        let downloads = downloads_in(&server, dir.path());
        let left = std::sync::atomic::AtomicBool::new(true);
        reconnect(&server, Some(&downloads), &left).unwrap();
        assert_eq!(server.asked(), ["libraries"]);
        assert_eq!(downloads.journal().plays().unwrap().len(), 1, "told later");
    }

    #[test]
    fn a_play_told_once_the_server_is_back_checks_no_download() {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        played_ten_minutes(&server, dir.path());
        let before = server.asked().len();
        let store = Arc::new(downloads_in(&server, dir.path()));
        told_after(std::thread::spawn(|| {}), store, || true)
            .join()
            .unwrap();
        assert_eq!(journal(&server, dir.path()).plays().unwrap(), [], "told");
        let asked = asked_since(&server, before);
        assert!(
            !asked.contains(&"download_plan") && !asked.contains(&"media_segments"),
            "the page reload waits for no check of the downloads: {asked:?}"
        );
    }

    #[gpui_kit::test]
    fn a_play_started_offline_and_ended_online_is_told_at_once(cx: &mut TestAppContext) {
        let (server, window, dir) = offline_start(cx);
        player_in(
            &window,
            vec![PlayerEvent::Loaded, PlayerEvent::Position(600.)],
            cx,
        );
        play_the_film(&window, cx);
        window
            .update(cx, |shell, window, cx| shell.tick(window, cx))
            .unwrap();
        cx.run_until_parked();
        // The server answers again while the film plays.
        server.state.lock().unwrap().down = false;
        cx.executor().advance_clock(RETRY);
        cx.run_until_parked();
        window
            .update(cx, |shell, window, cx| {
                assert!(!shell.is_offline(), "back online");
                shell.leave_player(false, window, cx);
            })
            .unwrap();
        cx.run_until_parked();
        let journal = journal(&server, dir.path());
        eventually(|| journal.plays().unwrap().is_empty());
        assert_eq!(journal.plays().unwrap(), [], "told once the play ended");
        let sets = server.state.lock().unwrap().record.user_data_sets.clone();
        assert_eq!(
            sets.last().map(|(_, data)| data.position),
            Some(Duration::from_secs(600))
        );
    }

    #[gpui_kit::test]
    fn search_offline_says_it_needs_the_server(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        window
            .update(cx, |shell, window, cx| {
                assert!(shell.open_search(window, cx));
                let input = shell.search.as_ref().unwrap().input.clone();
                input.update(cx, |field, cx| field.set_text("Hiver", cx));
            })
            .unwrap();
        cx.executor().advance_clock(Duration::from_secs(1));
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("palette-offline").is_some());
        assert!(!server.asked().contains(&"search"));
    }

    #[gpui_kit::test]
    fn signing_out_keeps_downloads_unless_asked_to_remove_them(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        let window = window_on(&server, dir.path(), cx);
        let folder = downloads_in(&server, dir.path()).folder(&item(FILM));
        window
            .update(cx, |shell, window, cx| shell.sign_out(window, cx))
            .unwrap();
        cx.run_until_parked();
        assert!(folder.exists(), "a sign out keeps the downloads");
        // The same account signing in finds them again.
        window
            .update(cx, |shell, _, cx| {
                let form = shell.login.as_ref().expect("the login shows");
                form.user
                    .update(cx, |field, cx| field.set_text(crate::fake::USER, cx));
                form.password
                    .update(cx, |field, cx| field.set_text(crate::fake::PASSWORD, cx));
                shell.submit_login(cx);
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(shell.downloads.of(&item(FILM)).is_some());
            })
            .unwrap();
        let mut visual = drawn(&window, cx);
        let at = visual
            .debug_bounds("nav-account")
            .expect("the account button")
            .center();
        visual.simulate_click(at, gpui_kit::Modifiers::none());
        visual.run_until_parked();
        assert!(
            visual.debug_bounds("sign-out-remove").is_some(),
            "the menu offers to remove them"
        );
        window
            .update(cx, |shell, window, cx| shell.sign_out_removing(window, cx))
            .unwrap();
        cx.run_until_parked();
        assert!(!folder.exists(), "removed with the sign out");
    }

    #[gpui_kit::test]
    fn the_launcher_plays_a_download_with_the_server_down(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        let window = window_on(&server, dir.path(), cx);
        server.state.lock().unwrap().down = true;
        let calls = player_in(&window, vec![PlayerEvent::Loaded], cx);
        window
            .update(cx, |shell, window, cx| {
                shell.asked(
                    Request::Play(item(FILM), crate::film_page::From::Resume),
                    window,
                    cx,
                )
            })
            .unwrap();
        cx.run_until_parked();
        assert_eq!(opened(&calls), [file_of(&server, dir.path(), FILM)]);
    }

    #[gpui_kit::test]
    fn a_series_card_plays_its_downloaded_episode_with_the_server_down(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        let window = window_on(&server, dir.path(), cx);
        server.state.lock().unwrap().down = true;
        let calls = player_in(&window, vec![PlayerEvent::Loaded], cx);
        window
            .update(cx, |shell, window, cx| {
                shell.play_from_home(PlayTarget::Series(item(SERIES)), window, cx)
            })
            .unwrap();
        cx.run_until_parked();
        assert_eq!(opened(&calls), [file_of(&server, dir.path(), EPISODE)]);
    }

    #[gpui_kit::test]
    fn offline_thumbnails_come_from_the_download_with_no_server(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        let before = server.asked().len();
        player_in(
            &window,
            vec![PlayerEvent::Loaded, PlayerEvent::Duration(20.)],
            cx,
        );
        play_the_film(&window, cx);
        window
            .update(cx, |shell, window, cx| {
                shell.tick(window, cx);
                shell.seek_hover(500., window, cx);
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                let playback = shell.playback.as_ref().expect("it plays");
                assert!(playback.seek.has_tile(0), "the tile under the pointer");
            })
            .unwrap();
        assert_eq!(asked_since(&server, before), [] as [&str; 0]);
    }

    #[gpui_kit::test]
    fn an_offline_play_asks_nothing_of_the_server_and_goes_to_the_journal(cx: &mut TestAppContext) {
        let (server, window, dir) = offline_start(cx);
        let before = server.asked().len();
        let calls = player_in(
            &window,
            vec![PlayerEvent::Loaded, PlayerEvent::Position(600.)],
            cx,
        );
        play_the_film(&window, cx);
        assert_eq!(opened(&calls), [file_of(&server, dir.path(), FILM)]);
        window
            .update(cx, |shell, window, cx| {
                shell.tick(window, cx);
                shell.leave_player(false, window, cx);
            })
            .unwrap();
        cx.run_until_parked();
        let journal = journal(&server, dir.path());
        eventually(|| !journal.plays().unwrap().is_empty());
        let plays = journal.plays().unwrap();
        assert_eq!(plays.len(), 1, "{plays:?}");
        assert_eq!(plays[0].position, Duration::from_secs(600));
        assert_eq!(asked_since(&server, before), [] as [&str; 0]);
    }

    /// The backdrop of the film, as the server names it.
    fn backdrop_of_the_film(server: &FakeServer) -> bobine::provider::ImageRef {
        (server.state.lock().unwrap().films.iter())
            .find(|film| film.id.0 == FILM)
            .and_then(|film| film.backdrop.clone())
            .expect("a backdrop")
    }

    #[gpui_kit::test]
    fn a_picture_landing_after_going_online_is_not_kept_as_offline(cx: &mut TestAppContext) {
        let (server, window, _dir) = offline_start(cx);
        let backdrop = backdrop_of_the_film(&server);
        let key = crate::images::Key::new(&backdrop, crate::images::BACKDROP);
        server.state.lock().unwrap().down = false;
        window
            .update(cx, |shell, _, cx| {
                // Read from the download while offline, it lands once the server answered.
                let here = shell.image(Some(&backdrop), crate::images::BACKDROP, cx);
                assert!(here.is_none(), "not read yet");
                shell.go_online(cx);
            })
            .unwrap();
        cx.run_until_parked();
        let asked = server.state.lock().unwrap().record.images.clone();
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.is_offline());
                assert!(
                    !shell.read_offline.contains(&key),
                    "nobody would let it go: {:?}",
                    shell.read_offline
                );
                let from_server = asked.iter().any(|(image, _)| image == &backdrop);
                assert!(
                    shell.images.cache.peek(&key).is_none() || from_server,
                    "the download's picture stays for the session"
                );
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn reset_session_forgets_the_pictures_read_offline(cx: &mut TestAppContext) {
        let (_server, window, _dir) = offline_start(cx);
        window
            .update(cx, |shell, _, cx| shell.open_film(item(FILM), cx))
            .unwrap();
        drawn(&window, cx);
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.read_offline.is_empty(), "read from the download");
            })
            .unwrap();
        window
            .update(cx, |shell, window, cx| shell.sign_out(window, cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(
                    shell.read_offline.is_empty(),
                    "the session before's: {:?}",
                    shell.read_offline
                );
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn the_queue_resumes_when_the_libraries_fail(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        // Queued, then the window closed before it ran: what a crash leaves.
        {
            let downloads = downloads_in(&server, dir.path());
            let film = server.film(&item(FILM)).unwrap();
            downloads.queue_film(&film, &film.versions[0].id).unwrap();
        }
        server.state.lock().unwrap().libraries_error = Some(ProviderError::Server(500));
        let window = window_on(&server, dir.path(), cx);
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.is_offline(), "the server answers")
            })
            .unwrap();
        let state = downloads_in(&server, dir.path())
            .list()
            .into_iter()
            .find(|download| download.item.0 == FILM)
            .map(|download| download.manifest.state);
        assert_eq!(state, Some(State::Done), "the queue went on");
    }

    #[gpui_kit::test]
    fn going_offline_and_back_cross_fades_the_page(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let dir = tempfile::tempdir().unwrap();
        downloaded(&server, dir.path());
        let window = window_on(&server, dir.path(), cx);
        drawn(&window, cx);
        let turns =
            |cx: &mut TestAppContext| window.update(cx, |shell, _, _| shell.page_turns).unwrap();
        let before = turns(cx);
        // Drawn again whether or not anything asked for a frame.
        let redrawn = |cx: &mut TestAppContext| {
            window.update(cx, |_, window, _| window.refresh()).unwrap();
            drawn(&window, cx)
        };
        // Each way, the page stays: the rows it showed fade out under the new ones.
        let check = |way: &str, cx: &mut TestAppContext| {
            let mut visual = redrawn(cx);
            assert_eq!(
                turns(cx),
                before,
                "{way}: the page fades in again from nothing"
            );
            assert!(
                visual.debug_bounds("home-leaving").is_some(),
                "{way}: the rows before fade out"
            );
            cx.executor().advance_clock(crate::motion::crossfade() / 2);
            let mut visual = redrawn(cx);
            assert!(
                visual.debug_bounds("home-leaving").is_some(),
                "{way}: still fading out halfway"
            );
            cx.executor().advance_clock(crate::motion::crossfade());
            let mut visual = redrawn(cx);
            assert!(
                visual.debug_bounds("home-leaving").is_none(),
                "{way}: the change is over"
            );
        };

        down(&server);
        window
            .update(cx, |shell, _, cx| shell.load_home(cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| assert!(shell.is_offline()))
            .unwrap();
        check("offline", cx);

        server.state.lock().unwrap().down = false;
        // The retry is due `RETRY` after the switch, the check above having waited part of it:
        // the clock stops there, not past the cross-fade that starts then.
        let waited = crate::motion::crossfade() / 2 + crate::motion::crossfade();
        cx.executor().advance_clock(RETRY - waited);
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| assert!(!shell.is_offline()))
            .unwrap();
        check("online", cx);
    }
}
