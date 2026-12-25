//! The download buttons and the Downloads page: what the window shows of `crate::downloads`.
//! Queuing asks the server and a run blocks until the queue is empty, so both go on the
//! background executor. What the page shows is read from `Downloads::list`, again on a timer
//! only while something is queued or coming, and the views are notified only when it changed.

use std::collections::HashMap;
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::Arc;
use std::time::{Duration, Instant};

use bobine::provider::{Episode, ItemId, Title};
use gpui_kit::{Context, ScrollHandle, Window};

use super::Shell;
use super::pages::Origin;
use crate::downloads::{Disk, Download, DownloadError, Downloads, Snapshot, State};
use crate::film_page;
use crate::home_page;
use crate::motion::Glide;
use crate::navigation::{NavEntry, Screen};

/// How often the downloads are read while one is queued or coming.
const POLL: Duration = Duration::from_millis(500);

/// A download's bytes at a read, when they last changed, and its speed in bytes a second.
type Reading = (u64, Instant, Option<f64>);

/// What the window holds of the account's downloads.
pub struct DownloadsState {
    /// Where the downloads live (`None`: nowhere, nothing is offered), and what tells how much
    /// the disk holds.
    root: Option<PathBuf>,
    disk: Arc<dyn Disk>,
    /// The account's downloads, once signed in.
    pub store: Option<Arc<Downloads>>,
    /// The downloads as last read.
    pub listed: Rc<[Download]>,
    /// The bytes free on the disk, as last read.
    pub free: Option<u64>,
    /// Why the last download asked was not queued, and the film or series it was asked on.
    pub refused: Option<(ItemId, String)>,
    /// The downloaded titles of the Home's row: the films, and the series of the episodes.
    pub titles: Rc<[Title]>,
    /// Each coming download's bytes at the last read, when, and its speed in bytes a second.
    speeds: HashMap<ItemId, Reading>,
    /// A run is on the background executor.
    running: bool,
    /// The Play of a download of the page is opening.
    pub starting: bool,
    /// The timer that reads the downloads again is set.
    polling: bool,
    pub scroll: ScrollHandle,
    /// The rows' bars ease to each new share.
    pub bars: HashMap<ItemId, Glide>,
    /// The rows removed, still fading and collapsing, and since when.
    pub leaving: Vec<(Download, Instant)>,
}

impl DownloadsState {
    pub fn new(root: Option<PathBuf>, disk: Arc<dyn Disk>) -> Self {
        Self {
            root,
            disk,
            store: None,
            listed: Rc::from([]),
            free: None,
            refused: None,
            titles: Rc::from([]),
            speeds: HashMap::new(),
            running: false,
            starting: false,
            polling: false,
            scroll: ScrollHandle::new(),
            bars: HashMap::new(),
            leaving: Vec::new(),
        }
    }

    /// Nothing of the account before: no store, no list, no row. What the timer is doing stays,
    /// so that a second sign in does not start a second one.
    fn forget(&mut self) {
        let fresh = DownloadsState::new(self.root.take(), self.disk.clone());
        *self = Self {
            polling: self.polling,
            ..fresh
        };
    }

    /// The download of `item`, if there is one.
    pub fn of(&self, item: &ItemId) -> Option<&Download> {
        self.listed.iter().find(|download| &download.item == item)
    }

    /// How fast `item` comes, in bytes a second, once two reads have measured it.
    pub fn speed(&self, item: &ItemId) -> Option<f64> {
        self.speeds.get(item).and_then(|(_, _, speed)| *speed)
    }

    /// Something is queued or coming: the list is read again until nothing is.
    fn active(&self) -> bool {
        self.listed
            .iter()
            .any(|download| matches!(download.manifest.state, State::Queued | State::Downloading))
    }
}

/// The Home's "Downloaded" row: each film downloaded, and the series of each episode
/// downloaded, once, in the order of the queue.
pub fn downloaded_titles(listed: &[Download]) -> Vec<Title> {
    let mut titles: Vec<Title> = Vec::new();
    for download in listed.iter().filter(|d| d.manifest.state == State::Done) {
        let title = match &download.manifest.title {
            Snapshot::Film(film) => Title::Film(film.film.clone()),
            Snapshot::Episode(_, series) => Title::Series(series.series.clone()),
        };
        if !titles.iter().any(|kept| kept.id() == title.id()) {
            titles.push(title);
        }
    }
    titles
}

/// How long a download may receive nothing before it shows no speed.
const STALLED: Duration = Duration::from_secs(3);

/// A download's reading at `now`, from its reading before and the bytes it holds now. Its time
/// is when its bytes last changed, so a download that receives nothing keeps ageing.
fn measure(before: Option<&Reading>, received: u64, now: Instant) -> Reading {
    let Some(&(bytes, at, speed)) = before else {
        return (received, now, None);
    };
    let waited = now.saturating_duration_since(at);
    if received == bytes {
        let speed = if waited >= STALLED { None } else { speed };
        return (bytes, at, speed);
    }
    // The first bytes after a stall have no span to be measured over.
    if waited >= STALLED || waited.is_zero() {
        return (received, now, None);
    }
    let speed = received.saturating_sub(bytes) as f64 / waited.as_secs_f64();
    (received, now, Some(speed))
}

impl Shell {
    /// The downloads go under `root`, on a disk that says it has what `disk` says.
    #[cfg(test)]
    pub fn downloads_at(&mut self, root: PathBuf, disk: Arc<dyn Disk>) {
        self.downloads = DownloadsState::new(Some(root), disk);
    }

    /// Some downloads of the fake server for the harness (`--screen downloads`): two films and
    /// a season downloaded, a film paused. Under the harness's own data folder.
    #[cfg(feature = "harness")]
    pub fn harness_downloads(&mut self, cx: &mut Context<Self>) {
        let (Some(store), Some(server)) = (self.downloads.store.clone(), self.server.clone())
        else {
            return;
        };
        let film = |id: &str| server.film(&ItemId(id.into())).ok();
        for id in ["film-1", "film-2"] {
            if let Some(film) = film(id) {
                let _ = store.queue_film(&film, &film.versions[0].id);
            }
        }
        let series = ItemId(crate::fake::SERIES.into());
        let _ = store.queue_season(&series, &ItemId("series-0-s1".into()));
        store.run();
        if let Some(film) = film("film-3") {
            let _ = store.queue_film(&film, &film.versions[0].id);
            let _ = store.pause(&film.film.id);
        }
        self.refresh_downloads(cx);
    }

    /// The downloads of the account signed in. What a crash cut short comes again once the
    /// server answered (`sync_once`).
    pub(super) fn open_downloads(&mut self, cx: &mut Context<Self>) {
        let state = &mut self.downloads;
        state.forget();
        let (Some(root), Some(server)) = (&state.root, self.server.clone()) else {
            return;
        };
        // Unreadable, nothing is offered: the rest of the window goes on without it.
        state.store = Downloads::open(root, server, state.disk.clone())
            .ok()
            .map(Arc::new);
        self.refresh_downloads(cx);
    }

    /// Signing out: what is queued or coming is paused (the token it asks with goes), and the
    /// window forgets the account's downloads. `remove`: they are removed from the disk instead.
    pub(super) fn stop_downloads(&mut self, remove: bool, cx: &mut Context<Self>) {
        if let Some(store) = self.downloads.store.clone() {
            cx.background_executor()
                .spawn(async move {
                    // A sync of the account still running writes into the folders it checks.
                    if remove {
                        store.end_syncs();
                    }
                    // The queued first: the running one ending would start the next of them.
                    let mut active = store.list();
                    if !remove {
                        active.retain(|d| {
                            matches!(d.manifest.state, State::Queued | State::Downloading)
                        });
                    }
                    active.sort_by_key(|d| d.manifest.state == State::Downloading);
                    for download in active {
                        let _ = match remove {
                            true => store.remove(&download.item),
                            false => store.pause(&download.item),
                        };
                    }
                })
                .detach();
        }
        self.downloads.forget();
        cx.notify();
    }

    /// The Downloads page, from the pill bar or Alt+7.
    pub fn open_downloads_page(&mut self, cx: &mut Context<Self>) {
        self.select(NavEntry::Downloads, cx);
    }

    /// "Play" on a download of the Downloads page: its file plays, and the server is told as for
    /// any play.
    pub fn play_download(&mut self, item: ItemId, window: &mut Window, cx: &mut Context<Self>) {
        if self.home.busy || self.downloads.starting {
            self.forget_click();
            return;
        }
        let (Some(reach), Some(store)) = (self.reach(), self.downloads.store.clone()) else {
            return;
        };
        self.downloads.starting = true;
        let task = cx.background_executor().spawn(async move {
            home_page::start_download(&store, &item, reach, film_page::From::Resume).map(Box::new)
        });
        cx.spawn_in(window, async move |this, cx| {
            let started = task.await;
            this.update_in(cx, |shell, window, cx| {
                shell.file_started(Origin::Downloads, started, None, false, window, cx);
                cx.notify();
            })
            .ok();
        })
        .detach();
        cx.notify();
    }

    /// "Remove download" in the player's error: the download whose file does not play goes, and
    /// the player with it.
    pub fn remove_playing_download(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let Some(item) = self
            .playback
            .as_ref()
            .and_then(|playback| playback.local.as_ref())
            .map(|local| local.manifest.item().clone())
        else {
            return;
        };
        self.leave_player(false, window, cx);
        self.remove_download(item, cx);
    }

    /// The film page's Download: the version chosen on its chip. Once queued, the button opens
    /// the Downloads page.
    pub fn download_film(&mut self, cx: &mut Context<Self>) {
        let Some((detail, choices)) = self.details.last().and_then(|page| page.ready()) else {
            return;
        };
        if self.downloads.of(&detail.film.id).is_some() {
            self.show_downloads_page(cx);
            return;
        }
        let Some(source) = choices.source(&detail.versions).map(|s| s.id.clone()) else {
            return;
        };
        let (on, detail) = (detail.film.id.clone(), detail.clone());
        self.queue_download(on, move |store| store.queue_film(&detail, &source), cx);
    }

    /// An episode's Download: its first version, as "Download season" takes.
    pub fn download_episode(&mut self, episode: Episode, cx: &mut Context<Self>) {
        if self.downloads.of(&episode.item.id).is_some() {
            self.show_downloads_page(cx);
            return;
        }
        let Some(source) = episode.versions.first().map(|s| s.id.clone()) else {
            return;
        };
        let on = episode.series.clone();
        self.queue_download(on, move |store| store.queue_episode(&episode, &source), cx);
    }

    /// The Downloads page over the film or series page it is asked from: Back returns there.
    fn show_downloads_page(&mut self, cx: &mut Context<Self>) {
        if self.navigator.current() == Screen::Downloads {
            return;
        }
        self.forward.clear();
        self.navigator.open(Screen::Downloads);
        self.refresh_downloads(cx);
        cx.notify();
    }

    /// "Download season" on the series page: each of its episodes not downloaded yet.
    pub fn download_season(&mut self, cx: &mut Context<Self>) {
        let Some(page) = self.series_pages.last() else {
            return;
        };
        let Some(season) = page.seasons.get(page.season).map(|s| s.id.clone()) else {
            return;
        };
        let series = page.id.clone();
        let on = series.clone();
        self.queue_download(
            on,
            move |store| store.queue_season(&series, &season).map(|_| ()),
            cx,
        );
    }

    /// Queues off the window's thread (it asks the server), then starts the queue. A refusal
    /// is said on the page of `on`.
    fn queue_download(
        &mut self,
        on: ItemId,
        queue: impl FnOnce(&Downloads) -> Result<(), DownloadError> + Send + 'static,
        cx: &mut Context<Self>,
    ) {
        let Some(store) = self.downloads.store.clone() else {
            return;
        };
        // What a download is, and its bytes, are the server's.
        if self.is_offline() {
            self.show_notice("Downloading needs the server.", cx);
            return;
        }
        self.downloads.refused = None;
        let task = cx.background_executor().spawn(async move { queue(&store) });
        cx.spawn(async move |this, cx| {
            let queued = task.await;
            this.update(cx, |shell, cx| {
                match queued {
                    Ok(()) => shell.run_downloads(cx),
                    Err(why) => shell.downloads.refused = Some((on, why.to_string())),
                }
                shell.refresh_downloads(cx);
                cx.notify();
            })
            .ok();
        })
        .detach();
        cx.notify();
    }

    /// Runs the queue on the background executor, once at a time; a download queued as a run
    /// ends starts the next one.
    pub(super) fn run_downloads(&mut self, cx: &mut Context<Self>) {
        let Some(store) = self.downloads.store.clone() else {
            return;
        };
        // Offline, the queue waits for the server: it goes on once it answers.
        if self.downloads.running || self.is_offline() {
            return;
        }
        self.downloads.running = true;
        let ran = store.clone();
        let task = cx.background_executor().spawn(async move { ran.run() });
        cx.spawn(async move |this, cx| {
            task.await;
            this.update(cx, |shell, cx| {
                // Another account's run, ended after a sign out, is not this one's.
                if !shell
                    .downloads
                    .store
                    .as_ref()
                    .is_some_and(|s| Arc::ptr_eq(s, &store))
                {
                    return;
                }
                shell.downloads.running = false;
                shell.refresh_downloads(cx);
                let queued = store
                    .list()
                    .iter()
                    .any(|d| d.manifest.state == State::Queued);
                if queued {
                    shell.run_downloads(cx);
                }
            })
            .ok();
        })
        .detach();
        self.watch_downloads(cx);
    }

    pub fn pause_download(&mut self, item: ItemId, cx: &mut Context<Self>) {
        self.change_download(move |store| store.pause(&item), false, cx);
    }

    pub fn resume_download(&mut self, item: ItemId, cx: &mut Context<Self>) {
        self.change_download(move |store| store.resume(&item), true, cx);
    }

    /// Remove, and Cancel for a download not complete: its folder goes, its row fades and
    /// collapses.
    pub fn remove_download(&mut self, item: ItemId, cx: &mut Context<Self>) {
        if let Some(download) = self.downloads.of(&item) {
            let gone = (download.clone(), Instant::now());
            self.downloads.leaving.push(gone);
        }
        self.change_download(move |store| store.remove(&item), false, cx);
    }

    /// Changes a download on disk off the window's thread, then reads them again; `run`: the
    /// queue goes on after.
    fn change_download(
        &mut self,
        change: impl FnOnce(&Downloads) -> std::io::Result<()> + Send + 'static,
        run: bool,
        cx: &mut Context<Self>,
    ) {
        let Some(store) = self.downloads.store.clone() else {
            return;
        };
        let task = cx
            .background_executor()
            .spawn(async move { change(&store) });
        cx.spawn(async move |this, cx| {
            let changed = task.await;
            this.update(cx, |shell, cx| {
                if changed.is_err() {
                    shell.show_notice("The download could not be changed on disk.", cx);
                }
                if run {
                    shell.run_downloads(cx);
                }
                shell.refresh_downloads(cx);
            })
            .ok();
        })
        .detach();
    }

    /// Reads the downloads and the free space again; the views are told only when something
    /// changed. The timer is set while something is queued or coming.
    pub fn refresh_downloads(&mut self, cx: &mut Context<Self>) {
        let state = &mut self.downloads;
        let Some(store) = &state.store else {
            return;
        };
        let listed = store.list();
        let free = state
            .root
            .as_ref()
            .and_then(|root| state.disk.free(root).ok());
        let now = Instant::now();
        let mut speeds = HashMap::new();
        for download in listed
            .iter()
            .filter(|d| d.manifest.state == State::Downloading)
        {
            let reading = measure(state.speeds.get(&download.item), download.received, now);
            speeds.insert(download.item.clone(), reading);
        }
        state.speeds = speeds;
        if *state.listed != *listed || state.free != free {
            state.titles = downloaded_titles(&listed).into();
            state.listed = listed.into();
            state.free = free;
            cx.notify();
        }
        self.watch_downloads(cx);
    }

    /// Sets the timer that reads the downloads again, while something is queued or coming.
    fn watch_downloads(&mut self, cx: &mut Context<Self>) {
        if self.downloads.polling || !self.downloads.active() {
            return;
        }
        self.downloads.polling = true;
        cx.spawn(async move |this, cx| {
            loop {
                cx.background_executor().timer(POLL).await;
                let again = this.update(cx, |shell, cx| {
                    shell.refresh_downloads(cx);
                    let again = shell.downloads.active();
                    shell.downloads.polling = again;
                    again
                });
                if !matches!(again, Ok(true)) {
                    break;
                }
            }
        })
        .detach();
    }
}

/// Whether what was typed in the palette starts the word "downloads": it then offers the page.
pub fn offers_downloads(typed: &str) -> bool {
    let typed = typed.trim().to_lowercase();
    typed.chars().count() >= 2 && "downloads".starts_with(&typed)
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use bobine::provider::{Connector, Episode, ItemId, MediaServer, Title};
    use gpui_kit::{Modifiers, TestAppContext, VisualTestContext, WindowHandle};

    use super::*;
    use crate::downloads::{Halt, State};
    use crate::fake::{FILM, FakeDisk, FakeServer, MemoryKeyring, SERIES};
    use crate::navigation::{NavEntry, Screen};

    const ROOMY: u64 = 1 << 40;
    const OTHER_FILM: &str = "film-1";

    fn item(id: &str) -> ItemId {
        ItemId(id.into())
    }

    /// A shell signed in on `server`, its downloads in a temporary folder of a disk with `free`
    /// bytes free.
    fn start(
        server: &FakeServer,
        free: u64,
        cx: &mut TestAppContext,
    ) -> (WindowHandle<Shell>, tempfile::TempDir) {
        let (window, dir, _) = start_on_disk(server, free, cx);
        (window, dir)
    }

    /// `start`, and the disk, for a test to ask how often it was read.
    fn start_on_disk(
        server: &FakeServer,
        free: u64,
        cx: &mut TestAppContext,
    ) -> (WindowHandle<Shell>, tempfile::TempDir, Arc<FakeDisk>) {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().to_path_buf();
        let connector: Arc<dyn Connector> = Arc::new(server.clone());
        let disk = FakeDisk::with(free);
        let on = disk.clone();
        let window = cx.add_window(|_, cx| {
            crate::keys::bind(cx);
            let mut shell = Shell::new(
                None,
                Box::new(move || Ok(connector)),
                None,
                Arc::new(MemoryKeyring::default()),
                cx,
            );
            shell.downloads_at(root, on);
            shell
        });
        cx.run_until_parked();
        (window, dir, disk)
    }

    /// Signs out, then in again through the form.
    fn sign_out_and_in(window: &WindowHandle<Shell>, server: &FakeServer, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, window, cx| shell.sign_out(window, cx))
            .unwrap();
        cx.run_until_parked();
        server.state.lock().unwrap().user_id = crate::fake::USER_ID.into();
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
    }

    fn drawn(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> VisualTestContext {
        let visual = VisualTestContext::from_window((*window).into(), cx);
        visual.run_until_parked();
        visual
    }

    fn click(visual: &mut VisualTestContext, selector: &str) {
        let selector: &'static str = selector.to_string().leak();
        let at = visual
            .debug_bounds(selector)
            .unwrap_or_else(|| panic!("{selector} was not drawn"))
            .center();
        visual.simulate_mouse_move(at, None, Modifiers::none());
        visual.simulate_click(at, Modifiers::none());
        visual.run_until_parked();
    }

    fn top(visual: &mut VisualTestContext, selector: &str) -> f32 {
        let selector: &'static str = selector.to_string().leak();
        let bounds = visual
            .debug_bounds(selector)
            .unwrap_or_else(|| panic!("{selector} was not drawn"));
        f32::from(bounds.top())
    }

    fn store(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Arc<Downloads> {
        window
            .update(cx, |shell, _, _| shell.downloads.store.clone())
            .unwrap()
            .expect("the downloads open with the session")
    }

    fn refresh(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| shell.refresh_downloads(cx))
            .unwrap();
        cx.run_until_parked();
    }

    fn open_film(window: &WindowHandle<Shell>, id: &str, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| shell.open_film(item(id), cx))
            .unwrap();
        cx.run_until_parked();
    }

    fn open_series(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| shell.open_series(item(SERIES), cx))
            .unwrap();
        cx.run_until_parked();
    }

    fn episode(server: &FakeServer, id: &str) -> Episode {
        match server.title(&item(id)).unwrap() {
            Title::Episode(episode) => episode,
            _ => panic!("an episode"),
        }
    }

    fn queue_film(store: &Downloads, server: &FakeServer, id: &str) {
        let film = server.film(&item(id)).unwrap();
        let source = film.versions[0].id.clone();
        store.queue_film(&film, &source).unwrap();
    }

    fn queue_episode(store: &Downloads, server: &FakeServer, id: &str) {
        let episode = episode(server, id);
        let source = episode.versions[0].id.clone();
        store.queue_episode(&episode, &source).unwrap();
    }

    fn state_of(store: &Downloads, id: &str) -> State {
        store
            .list()
            .into_iter()
            .find(|download| download.item.0 == id)
            .map(|download| download.manifest.state)
            .unwrap()
    }

    #[gpui_kit::test]
    fn the_download_button_is_hidden_when_the_title_cannot_be_downloaded(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        {
            let mut state = server.state.lock().unwrap();
            state.not_downloadable.push(item(FILM));
            // The first episode of each season of the series cannot be downloaded.
            for episode in state.episodes.iter_mut() {
                if episode.series.0 == SERIES && episode.number == Some(1) {
                    episode.downloadable = false;
                }
            }
        }
        let (window, _dir) = start(&server, ROOMY, cx);

        open_film(&window, FILM, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-play").is_some());
        assert!(visual.debug_bounds("film-download").is_none());

        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-download").is_some());

        open_series(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("episode 0").is_some());
        assert!(visual.debug_bounds("episode-download 0").is_none());
        assert!(visual.debug_bounds("episode-download 1").is_some());
        assert!(
            visual.debug_bounds("season-download").is_some(),
            "the season has episodes that can be downloaded"
        );

        // A season none of whose episodes can be downloaded offers no "Download season".
        for episode in server.state.lock().unwrap().episodes.iter_mut() {
            if episode.series.0 == SERIES {
                episode.downloadable = false;
            }
        }
        window.update(cx, |shell, _, cx| shell.go_back(cx)).unwrap();
        open_series(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("episode 0").is_some());
        assert!(visual.debug_bounds("episode-download 1").is_none());
        assert!(visual.debug_bounds("season-download").is_none());
    }

    #[gpui_kit::test]
    fn the_download_button_shows_the_progress_then_downloaded(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-download Download").is_some());

        // Half of the file has come when the download stops.
        let downloads = store(&window, cx);
        let stopped = downloads.clone();
        server.state.lock().unwrap().mid_download = Some((
            32,
            Box::new(move || stopped.pause(&item(OTHER_FILM)).unwrap()),
        ));
        click(&mut visual, "film-download");
        let mut visual = drawn(&window, cx);
        assert!(
            visual.debug_bounds("film-download 50%").is_some(),
            "half of the 64 bytes"
        );

        window
            .update(cx, |shell, _, cx| {
                shell.resume_download(item(OTHER_FILM), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let mut visual = drawn(&window, cx);
        assert_eq!(state_of(&downloads, OTHER_FILM), State::Done);
        assert!(visual.debug_bounds("film-download Downloaded").is_some());
    }

    #[gpui_kit::test]
    fn the_downloads_page_lists_films_then_series_by_season(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        // Queued in no particular order.
        queue_episode(&downloads, &server, "series-0-s2-e1");
        queue_film(&downloads, &server, OTHER_FILM);
        queue_episode(&downloads, &server, "series-0-s1-e2");
        queue_episode(&downloads, &server, "series-0-s1-e1");
        refresh(&window, cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Downloads, cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Downloads)
            })
            .unwrap();
        let order = [
            "download-row film-1",
            "downloads-series series-0",
            "downloads-season series-0-s1",
            "download-row series-0-s1-e1",
            "download-row series-0-s1-e2",
            "downloads-season series-0-s2",
            "download-row series-0-s2-e1",
        ];
        for pair in order.windows(2) {
            assert!(
                top(&mut visual, pair[0]) < top(&mut visual, pair[1]),
                "{} above {}",
                pair[0],
                pair[1]
            );
        }
        assert!(visual.debug_bounds("downloads-disk").is_some(), "disk use");
    }

    /// In a wide window a line reaches the page's right margin, as the Movies grid and the
    /// Stats do: it does not stop at a column of its own.
    #[gpui_kit::test]
    fn the_downloads_rows_reach_the_column_of_the_other_pages(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, OTHER_FILM);
        refresh(&window, cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Downloads, cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        visual.simulate_resize(gpui_kit::size(gpui_kit::px(1440.), gpui_kit::px(810.)));
        visual.run_until_parked();
        // The page's slide runs on the real clock: the line is measured once it is in place.
        std::thread::sleep(crate::motion::page());
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        let row = visual
            .debug_bounds("download-row film-1")
            .expect("the film's line");
        let right = f32::from(row.right());
        assert!(
            (right - (1440. - crate::grid::MARGIN)).abs() <= 0.5,
            "the line ends at {right}, the page's column at {}",
            1440. - crate::grid::MARGIN
        );
    }

    #[gpui_kit::test]
    fn pausing_a_download_keeps_its_part_and_its_place(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, OTHER_FILM);
        queue_film(&downloads, &server, "film-2");
        refresh(&window, cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Downloads, cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        click(&mut visual, "download-pause film-1");
        assert_eq!(state_of(&downloads, OTHER_FILM), State::Paused(Halt::Asked));
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("download-resume film-1").is_some());

        // Paused again halfway, while it comes.
        let stopped = downloads.clone();
        server.state.lock().unwrap().mid_download = Some((
            32,
            Box::new(move || stopped.pause(&item(OTHER_FILM)).unwrap()),
        ));
        click(&mut visual, "download-resume film-1");
        assert_eq!(state_of(&downloads, OTHER_FILM), State::Paused(Halt::Asked));
        let part = dir
            .path()
            .join("server-1/user-1")
            .join(OTHER_FILM)
            .join("media.part");
        assert_eq!(std::fs::read(&part).unwrap().len(), 32, "its part is kept");
        let mut visual = drawn(&window, cx);
        assert!(
            top(&mut visual, "download-row film-1") < top(&mut visual, "download-row film-2"),
            "and its place"
        );

        click(&mut visual, "download-resume film-1");
        assert_eq!(state_of(&downloads, OTHER_FILM), State::Done);
        let fetches = server.state.lock().unwrap().record.fetches.clone();
        let resumed = fetches
            .iter()
            .rev()
            .find(|(file, _, _)| file.handle.starts_with(OTHER_FILM))
            .unwrap();
        assert_eq!(resumed.1, 32, "the download goes on from its part");
    }

    #[gpui_kit::test]
    fn a_refused_download_says_how_much_space_is_missing(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, 1_000_000_000, cx);
        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "film-download");
        let said = "Not enough space: 2.1 GB needed, 1.0 GB free.";
        window
            .update(cx, |shell, _, _| {
                let refused = shell.downloads.refused.as_ref();
                assert_eq!(refused, Some(&(item(OTHER_FILM), said.to_string())));
                assert!(shell.downloads.listed.is_empty());
            })
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("download-refused").is_some());
    }

    #[gpui_kit::test]
    fn home_shows_a_downloaded_row_only_when_something_is_downloaded(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("home-row Next up").is_some());
        assert!(visual.debug_bounds("home-row Downloaded").is_none());

        // Queued is not downloaded.
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, OTHER_FILM);
        queue_episode(&downloads, &server, "series-0-s1-e1");
        refresh(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("home-row Downloaded").is_none());

        downloads.run();
        refresh(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("home-row Downloaded").is_some());
        assert!(
            top(&mut visual, "home-row Next up") < top(&mut visual, "home-row Downloaded"),
            "after Next up"
        );
        window
            .update(cx, |shell, _, _| {
                let ids: Vec<&str> = shell
                    .downloads
                    .titles
                    .iter()
                    .map(|t| t.id().0.as_str())
                    .collect();
                assert_eq!(
                    ids,
                    [OTHER_FILM, SERIES],
                    "the film, and the episode's series"
                );
            })
            .unwrap();

        for id in [OTHER_FILM, "series-0-s1-e1"] {
            window
                .update(cx, |shell, _, cx| shell.remove_download(item(id), cx))
                .unwrap();
        }
        cx.run_until_parked();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("home-row Downloaded").is_none());
    }

    #[test]
    fn a_stalled_download_shows_no_speed() {
        let start = Instant::now();
        let at = |seconds: u64| start + Duration::from_secs(seconds);
        let first = measure(None, 0, at(0));
        let moving = measure(Some(&first), 1_000, at(1));
        assert_eq!(moving.2, Some(1_000.));
        let steady = measure(Some(&moving), 1_000, at(2));
        assert_eq!(
            steady.2,
            Some(1_000.),
            "a read with nothing new is no stall yet"
        );
        let stalled = measure(Some(&steady), 1_000, at(5));
        assert_eq!(stalled.2, None, "nothing came for seconds");
        let still = measure(Some(&stalled), 1_000, at(6));
        assert_eq!(still.2, None);
        // The first bytes after a stall have no span to be measured over.
        let coming = measure(Some(&still), 3_000, at(7));
        assert_eq!(coming.2, None);
        let again = measure(Some(&coming), 5_000, at(8));
        assert_eq!(again.2, Some(2_000.));
    }

    #[gpui_kit::test]
    fn downloads_opened_from_a_film_draws_the_back_link_and_turns_forward(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, OTHER_FILM);
        refresh(&window, cx);
        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("back-link").is_some(), "the film's own");
        click(&mut visual, "film-download");

        let mut visual = drawn(&window, cx);
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Downloads);
                assert_eq!(shell.navigator.back_label(), Some("Details"));
                assert!(
                    shell.turned_forward,
                    "a page pushed comes in from the right"
                );
            })
            .unwrap();
        assert!(visual.debug_bounds("back-link").is_some());

        // Its Back returns to the film, the way the other pushed pages go back.
        click(&mut visual, "back-link");
        let mut visual = drawn(&window, cx);
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::FilmDetail);
                assert!(!shell.turned_forward, "and goes back to the left");
            })
            .unwrap();
        assert!(visual.debug_bounds("film-download").is_some());
    }

    #[gpui_kit::test]
    fn downloads_opened_from_the_bar_draws_no_back_link(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        open_film(&window, OTHER_FILM, cx);
        window
            .update(cx, |shell, _, cx| shell.open_downloads_page(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Downloads);
                assert_eq!(shell.navigator.back_label(), None);
            })
            .unwrap();
        // The page before led back: Back leaves with its move, by the real clock.
        std::thread::sleep(crate::motion::curtain());
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        assert!(visual.debug_bounds("back-link").is_none());
    }

    #[gpui_kit::test]
    fn back_from_downloads_returns_to_the_film_page(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, OTHER_FILM);
        refresh(&window, cx);
        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        // Queued: the button opens the Downloads page.
        click(&mut visual, "film-download");
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Downloads)
            })
            .unwrap();
        window
            .update(cx, |shell, _, cx| assert!(shell.go_back(cx)))
            .unwrap();
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::FilmDetail);
                let page = shell.details.last().expect("the film page is still there");
                assert_eq!(page.id, item(OTHER_FILM));
            })
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-download").is_some());
    }

    #[gpui_kit::test]
    fn signing_in_again_keeps_one_poller(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir, disk) = start_on_disk(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        // Queued and never run: the timer is set, and stays while the downloads are read.
        queue_film(&downloads, &server, OTHER_FILM);
        refresh(&window, cx);
        sign_out_and_in(&window, &server, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, "film-2");
        refresh(&window, cx);

        let reads = || disk.asked.load(std::sync::atomic::Ordering::SeqCst);
        let before = reads();
        cx.executor().advance_clock(POLL);
        cx.run_until_parked();
        assert_eq!(reads() - before, 1, "one read for one tick");
    }

    #[gpui_kit::test]
    fn signing_out_pauses_the_running_download(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, OTHER_FILM);
        queue_film(&downloads, &server, "film-2");
        refresh(&window, cx);
        window
            .update(cx, |shell, window, cx| shell.sign_out(window, cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(state_of(&downloads, OTHER_FILM), State::Paused(Halt::Asked));
        assert_eq!(
            state_of(&downloads, "film-2"),
            State::Paused(Halt::Asked),
            "the queue does not go on with the next one"
        );
        window
            .update(cx, |shell, _, _| {
                assert!(shell.downloads.store.is_none());
                assert!(shell.downloads.listed.is_empty());
                assert!(shell.downloads.titles.is_empty());
            })
            .unwrap();
    }

    fn type_in_the_palette(window: &WindowHandle<Shell>, text: &str, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, window, cx| {
                assert!(shell.open_search(window, cx));
                let input = shell.search.as_ref().unwrap().input.clone();
                input.update(cx, |field, cx| field.set_text(text, cx));
            })
            .unwrap();
        cx.run_until_parked();
    }

    #[gpui_kit::test]
    fn the_palette_goes_to_the_downloads_page(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);

        type_in_the_palette(&window, "downl", cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "palette-downloads");
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Downloads);
                assert!(!shell.search_is_open());
            })
            .unwrap();

        // From the keyboard: Enter, with no result to open.
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Home, cx))
            .unwrap();
        type_in_the_palette(&window, "downl", cx);
        window
            .update(cx, |shell, window, cx| {
                shell.search_key("enter", window, cx)
            })
            .unwrap();
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Downloads)
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn the_palette_offers_downloads_only_for_what_looks_like_its_name(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, ROOMY, cx);
        type_in_the_palette(&window, "winter", cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("palette-downloads").is_none());
    }

    #[gpui_kit::test]
    fn a_refusal_is_forgotten_when_its_page_is_left(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = start(&server, 1_000_000_000, cx);
        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "film-download");
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("download-refused").is_some());

        window.update(cx, |shell, _, cx| shell.go_back(cx)).unwrap();
        open_film(&window, OTHER_FILM, cx);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-download").is_some());
        assert!(
            visual.debug_bounds("download-refused").is_none(),
            "the film page is a new visit"
        );
    }

    use std::cell::RefCell;

    use bobine::provider::{ProviderError, Segment, SegmentKind, Trickplay};

    use crate::fake::Record;
    use crate::instance::Request;
    use crate::player::fake::{Call, FakePlayer};
    use crate::player::{PlayerError, PlayerEvent, Seek};

    /// A 1 x 1 picture: a tile of thumbnails the size of its single thumbnail.
    const TILE: &[u8] = &[
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0xF8,
        0xCF, 0xC0, 0xF0, 0x1F, 0x00, 0x05, 0x00, 0x01, 0xFF, 0x89, 0x99, 0x3D, 0x1D, 0x00, 0x00,
        0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];

    type Calls = std::rc::Rc<RefCell<Vec<Call>>>;

    /// The film downloaded whole, with its thumbnails and its intro, in a window signed in on
    /// `server`; then the server forgets all of it and what it was asked, so that what plays
    /// can only come from the download.
    fn downloaded_film(
        cx: &mut TestAppContext,
    ) -> (
        FakeServer,
        WindowHandle<Shell>,
        Arc<Downloads>,
        tempfile::TempDir,
    ) {
        let server = FakeServer::new(6, true);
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
            state.segments = vec![Segment {
                kind: SegmentKind::Intro,
                start: Duration::from_secs(5),
                end: Duration::from_secs(65),
            }];
        }
        let (window, dir) = start(&server, ROOMY, cx);
        let downloads = store(&window, cx);
        queue_film(&downloads, &server, FILM);
        downloads.run();
        refresh(&window, cx);
        {
            let mut state = server.state.lock().unwrap();
            state.record = Record::default();
            state.trickplay = None;
            state.tiles.clear();
            state.segments.clear();
        }
        (server, window, downloads, dir)
    }

    /// Where the file of the download of `id` is: what the player is given to open.
    fn file_of(downloads: &Downloads, id: &str) -> String {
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
    fn press_play(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        open_film(window, FILM, cx);
        window
            .update(cx, |shell, window, cx| {
                shell.play_film(crate::film_page::From::Resume, window, cx)
            })
            .unwrap();
        cx.run_until_parked();
    }

    #[gpui_kit::test]
    fn the_play_button_of_a_downloaded_film_plays_its_file(cx: &mut TestAppContext) {
        let (server, window, downloads, _dir) = downloaded_film(cx);
        let calls = player_in(&window, vec![PlayerEvent::Loaded], cx);
        press_play(&window, cx);
        assert_eq!(opened(&calls), [file_of(&downloads, FILM)]);
        // Online, the server is told as for any other play, and converts nothing.
        let source = downloads.local(&item(FILM)).unwrap().manifest.source;
        let state = server.state.lock().unwrap();
        assert_eq!(state.record.plays, [(item(FILM), source)]);
        assert!(state.record.transcodes.is_empty());
    }

    #[gpui_kit::test]
    fn the_downloads_page_plays_a_download_from_its_file(cx: &mut TestAppContext) {
        let (_server, window, downloads, _dir) = downloaded_film(cx);
        let calls = player_in(&window, vec![PlayerEvent::Loaded], cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Downloads, cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        click(&mut visual, &format!("download-play {FILM}"));
        assert_eq!(opened(&calls), [file_of(&downloads, FILM)]);
        window
            .update(cx, |shell, _, _| {
                assert_eq!(shell.navigator.current(), Screen::Player)
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn the_launcher_plays_a_downloaded_title_from_its_file(cx: &mut TestAppContext) {
        let (_server, window, downloads, _dir) = downloaded_film(cx);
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
        assert_eq!(opened(&calls), [file_of(&downloads, FILM)]);
    }

    #[gpui_kit::test]
    fn a_downloaded_title_seeks_with_its_downloaded_thumbnails(cx: &mut TestAppContext) {
        let (server, window, _downloads, _dir) = downloaded_film(cx);
        player_in(
            &window,
            vec![PlayerEvent::Loaded, PlayerEvent::Duration(20.)],
            cx,
        );
        press_play(&window, cx);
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
        assert!(
            server.state.lock().unwrap().record.tiles.is_empty(),
            "no tile is asked of the server"
        );
    }

    #[gpui_kit::test]
    fn a_downloaded_title_offers_its_downloaded_skips(cx: &mut TestAppContext) {
        let (server, window, _downloads, _dir) = downloaded_film(cx);
        let calls = player_in(
            &window,
            vec![
                PlayerEvent::Loaded,
                PlayerEvent::Duration(7860.),
                PlayerEvent::Position(10.),
            ],
            cx,
        );
        press_play(&window, cx);
        window
            .update(cx, |shell, window, cx| {
                shell.tick(window, cx);
                let playback = shell.playback.as_ref().expect("it plays");
                assert!(
                    playback.session.skip_button().is_some(),
                    "the intro offers a skip"
                );
                shell.press_skip(window, cx);
            })
            .unwrap();
        assert!(calls.borrow().contains(&Call::Seek(Seek::To(65.))));
        assert!(
            server.state.lock().unwrap().record.segment_asks.is_empty(),
            "no segment is asked of the server"
        );
    }

    #[gpui_kit::test]
    fn a_download_that_cannot_play_offers_to_remove_it(cx: &mut TestAppContext) {
        let (_server, window, downloads, _dir) = downloaded_film(cx);
        player_in(
            &window,
            vec![PlayerEvent::Error(PlayerError("loading failed".into()))],
            cx,
        );
        press_play(&window, cx);
        window
            .update(cx, |shell, window, cx| shell.tick(window, cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("player-error").is_some());
        click(&mut visual, "player-error-remove");
        cx.run_until_parked();
        assert!(downloads.local(&item(FILM)).is_none(), "it was removed");
        window
            .update(cx, |shell, _, _| {
                assert!(shell.playback.is_none(), "the player is left");
                assert_ne!(shell.navigator.current(), Screen::Player);
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn a_download_played_while_the_server_refuses_still_plays(cx: &mut TestAppContext) {
        let (server, window, downloads, _dir) = downloaded_film(cx);
        server.state.lock().unwrap().play_error = Some(ProviderError::Unreachable("test".into()));
        let calls = player_in(&window, vec![PlayerEvent::Loaded], cx);
        press_play(&window, cx);
        assert_eq!(opened(&calls), [file_of(&downloads, FILM)]);
    }

    /// The film played from its file up to ten minutes, then left.
    fn play_ten_minutes_and_leave(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        player_in(
            window,
            vec![PlayerEvent::Loaded, PlayerEvent::Position(600.)],
            cx,
        );
        press_play(window, cx);
        window
            .update(cx, |shell, window, cx| {
                shell.tick(window, cx);
                shell.leave_player(false, window, cx);
            })
            .unwrap();
        cx.run_until_parked();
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
    fn a_download_played_while_the_server_refuses_reports_to_the_journal(cx: &mut TestAppContext) {
        let (server, window, downloads, _dir) = downloaded_film(cx);
        server.state.lock().unwrap().play_error = Some(ProviderError::Unreachable("test".into()));
        play_ten_minutes_and_leave(&window, cx);
        eventually(|| !downloads.journal().plays().unwrap().is_empty());
        let plays = downloads.journal().plays().unwrap();
        assert_eq!(plays.len(), 1, "{plays:?}");
        assert_eq!(plays[0].item, item(FILM));
        assert_eq!(plays[0].position, Duration::from_secs(600));
        assert!(server.reports().is_empty(), "nothing goes to the server");
    }

    #[gpui_kit::test]
    fn a_download_played_online_reports_to_the_server(cx: &mut TestAppContext) {
        let (server, window, downloads, _dir) = downloaded_film(cx);
        play_ten_minutes_and_leave(&window, cx);
        eventually(|| {
            server
                .reports()
                .iter()
                .any(|report| matches!(report, crate::fake::Report::Stopped(_)))
        });
        let reports = server.reports();
        assert!(
            matches!(
                reports.last(),
                Some(crate::fake::Report::Stopped(stopped))
                    if stopped.position == Duration::from_secs(600)
            ),
            "{reports:?}"
        );
        assert!(downloads.journal().plays().unwrap().is_empty());
    }

    #[gpui_kit::test]
    fn stopping_then_quitting_while_the_server_hangs_keeps_the_last_position(
        cx: &mut TestAppContext,
    ) {
        let (server, window, downloads, _dir) = downloaded_film(cx);
        player_in(
            &window,
            vec![PlayerEvent::Loaded, PlayerEvent::Position(600.)],
            cx,
        );
        press_play(&window, cx);
        // The server takes the start, then hangs on the "stopped" until its time-out.
        server.state.lock().unwrap().stop_delay = Duration::from_secs(1);
        window
            .update(cx, |shell, window, cx| {
                shell.tick(window, cx);
                shell.leave_player(false, window, cx);
                // The window closes before the "stopped" got through.
                shell.close_video();
            })
            .unwrap();
        let plays = downloads.journal().plays().unwrap();
        assert_eq!(plays.len(), 1, "{plays:?}");
        assert_eq!(plays[0].position, Duration::from_secs(600));
    }

    #[gpui_kit::test]
    fn a_blip_during_a_playback_is_told_once_the_playback_ends(cx: &mut TestAppContext) {
        let (server, window, downloads, _dir) = downloaded_film(cx);
        let player = FakePlayer::default();
        let queued = player.queued.clone();
        queued
            .borrow_mut()
            .extend([PlayerEvent::Loaded, PlayerEvent::Position(60.)]);
        window
            .update(cx, |shell, _, _| shell.fake_player = Some(player))
            .unwrap();
        press_play(&window, cx);
        let tick = |cx: &mut TestAppContext| {
            window
                .update(cx, |shell, window, cx| shell.tick(window, cx))
                .unwrap();
        };
        tick(cx);
        eventually(|| !server.reports().is_empty());
        // The server dated the play at its start, an hour ago.
        {
            let mut state = server.state.lock().unwrap();
            let (_, data) = (state.user_data.iter_mut())
                .find(|(id, _)| id.0 == FILM)
                .expect("the start dated the play");
            data.last_played = Some(std::time::SystemTime::now() - Duration::from_secs(3600));
        }
        // The network drops for one report: the rest of the playback goes to the journal.
        server.state.lock().unwrap().down = true;
        queued
            .borrow_mut()
            .extend([PlayerEvent::Position(600.), PlayerEvent::Paused(true)]);
        tick(cx);
        eventually(|| !downloads.journal().plays().unwrap().is_empty());
        server.state.lock().unwrap().down = false;
        window
            .update(cx, |shell, window, cx| {
                shell.leave_player(false, window, cx)
            })
            .unwrap();
        cx.run_until_parked();
        eventually(|| downloads.journal().plays().unwrap().is_empty());
        assert_eq!(downloads.journal().plays().unwrap(), [], "told at its end");
        let sets = server.state.lock().unwrap().record.user_data_sets.clone();
        assert_eq!(
            sets.last().map(|(id, data)| (id.clone(), data.position)),
            Some((item(FILM), Duration::from_secs(600)))
        );
    }

    #[gpui_kit::test]
    fn a_play_from_the_downloads_page_is_not_the_homes(cx: &mut TestAppContext) {
        let (_server, window, _downloads, _dir) = downloaded_film(cx);
        // A title that is not downloaded: nothing to play from the page.
        window
            .update(cx, |shell, window, cx| {
                shell.play_download(item("film-1"), window, cx);
                assert!(!shell.home.busy, "the Home's play is not the one in flight");
                assert!(shell.downloads.starting);
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, _| {
                assert!(!shell.home.busy && !shell.downloads.starting);
                assert_eq!(shell.notice, Some("Nothing to play for this title."));
            })
            .unwrap();
    }
}
