//! Bobine with no server (design #131, section 4): the switch when the Home cannot reach the
//! server, the Home and the pages from the downloads, the Offline pill, the retry, and the way
//! back online.

use std::rc::Rc;
use std::time::Duration;

use bobine::provider::Title;
use gpui_kit::{Context, Window};

use super::Shell;

/// How often the server is tried again while offline.
#[cfg_attr(not(test), allow(dead_code))]
pub const RETRY: Duration = Duration::from_secs(30);

/// The Home offline: what is downloaded, and where the viewer stopped in it.
#[cfg_attr(not(test), allow(dead_code))]
pub struct OfflineHome {
    pub resume: Rc<[Title]>,
    pub films: Rc<[Title]>,
    pub series: Rc<[Title]>,
}

impl Shell {
    /// The server could not be reached: the window runs on the downloads.
    #[cfg_attr(not(test), allow(dead_code))]
    pub fn is_offline(&self) -> bool {
        false
    }

    /// Signs out and removes the account's downloads.
    #[cfg_attr(not(test), allow(dead_code))]
    pub fn sign_out_removing(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        self.sign_out(window, cx);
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
}
