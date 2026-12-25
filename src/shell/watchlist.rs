//! The watchlist (#339): its tile on the Home, its page, its button on the pages of films and
//! series and in a poster's menu, and its two settings. The rules are the core's. Every call to
//! the server runs off the window's thread, and `Watchlist::read`, the only one that takes titles
//! out of the playlist by itself, is asked only when the tile or the page is read: by the Home's
//! load, by the page as it shows, after a Keep and after a choice in the settings.

use std::sync::Arc;
use std::time::{Instant, SystemTime};

use bobine::provider::{ItemId, Playlist, PlaylistEntry, ProviderError};
use gpui_kit::{Context, ScrollHandle, Window};

use super::pages::{Loadable, Origin};
use super::{Film as Playing, Shell};
use crate::favourite::{ListPage, Toggle};
use crate::home_page::{self, PlayTarget, StartError};
use crate::navigation::Screen;
use crate::playlists;
use crate::series_page::Next;
use crate::watchlist::{self, Choice, Delay, Shown, Watchlist};

/// What the session last read of its watchlist, which the Home's tile and the page show.
#[derive(Default)]
pub struct WatchlistView {
    /// None while no playlist is chosen, before the first read, and once the server refused
    /// it. A read that fails for a passing reason keeps what the last one showed.
    pub shown: Option<Shown>,
    /// Why the last read failed, which the page says.
    pub off: Option<String>,
    /// When the Home's tile first showed: it comes in eased once, not each time the Home shows.
    pub came: Option<Instant>,
    /// A title of "Play all" is being opened for the player: nothing else starts.
    pub busy: bool,
    /// What plays came from "Play all": the card at its end offers the next title to watch.
    pub playing: bool,
    /// A read was answered this session.
    pub read: bool,
    /// A read is on its way: another is not asked meanwhile, it is owed once it lands.
    reading: bool,
    owed: bool,
    pub scroll: ScrollHandle,
}

/// The two lines of the settings, once read: the playlists to choose from, and the choice.
#[derive(Clone)]
pub struct WatchlistSettings {
    pub playlists: Vec<Playlist>,
    pub choice: Option<Choice>,
}

/// The playlist chosen as the watchlist, read off the window's thread; none when it cannot be.
pub(super) fn chosen_playlist(watchlist: Option<&Watchlist>) -> Option<ItemId> {
    let settings = watchlist?.settings().ok()?;
    settings.choice.map(|choice| choice.playlist)
}

/// The titles to watch as "Play all" plays them, in order: a film, a series by its next
/// episode.
pub(super) fn queue(shown: &Shown) -> Vec<PlaylistEntry> {
    (shown.to_watch.iter())
        .filter_map(|listed| {
            Some(PlaylistEntry {
                id: listed.entries.first()?.clone(),
                title: listed.title.clone(),
                poster: listed.poster.clone(),
            })
        })
        .collect()
}

/// The page the card of the watchlist's next title belongs to: there is one watchlist page.
pub(super) fn card_page() -> (usize, ItemId) {
    (0, ItemId(watchlist::NAME.into()))
}

impl Shell {
    /// A new session's watchlist: its settings are read the first time they are needed.
    pub(super) fn start_watchlist(&mut self) {
        self.watchlist = self
            .server
            .clone()
            .map(|server| Arc::new(Watchlist::new(server)));
        self.watchlist_view = WatchlistView::default();
    }

    /// The session's watchlist, unless the server cannot be reached.
    fn live_watchlist(&self) -> Option<Arc<Watchlist>> {
        self.watchlist.clone().filter(|_| !self.is_offline())
    }

    /// Reads the watchlist: the tile and the page show what it holds now, and the titles
    /// watched past their day leave the playlist. One read at a time: one asked meanwhile is
    /// made once it lands.
    pub fn load_watchlist(&mut self, cx: &mut Context<Self>) {
        let Some(session) = self.live_watchlist() else {
            return;
        };
        if self.watchlist_view.reading {
            self.watchlist_view.owed = true;
            return;
        }
        self.watchlist_view.reading = true;
        let now = (self.watch_now)();
        let stamp = self.marks.stamp();
        let reading = session.clone();
        self.work(
            cx,
            move || reading.read(now),
            move |shell, read, cx| {
                // A session left meanwhile: its answer is not this one's.
                if !shell
                    .watchlist
                    .as_ref()
                    .is_some_and(|current| Arc::ptr_eq(current, &session))
                {
                    return;
                }
                // What it holds now is the posters' bookmarks, over the presses made before it.
                if read.is_ok() {
                    shell.marks.heard_watchlist(stamp);
                }
                let view = &mut shell.watchlist_view;
                view.reading = false;
                view.read = true;
                match read {
                    Ok(shown) => {
                        if shown.is_none() {
                            view.came = None;
                        }
                        view.shown = shown;
                        view.off = None;
                    }
                    // Refused: the tile goes. Anything else passes: what was read stays, the page
                    // says why it is not new.
                    Err(error) => {
                        if matches!(error, ProviderError::Forbidden) {
                            view.shown = None;
                            view.came = None;
                        }
                        view.off = Some(watchlist::off(&error));
                    }
                }
                if std::mem::take(&mut view.owed) {
                    shell.load_watchlist(cx);
                }
                cx.notify();
            },
        );
    }

    /// The tile of the Home: the page of the watchlist, read as it opens.
    pub fn open_watchlist(&mut self, cx: &mut Context<Self>) {
        self.forward.clear();
        self.navigator.open(Screen::Watchlist);
        self.load_watchlist(cx);
        cx.notify();
    }

    /// Keep on a watched title: back to watch at once, remembered on the server, then the page
    /// is read again. A refusal says why, and the read puts it back where it was.
    pub fn keep_watched(&mut self, title: ItemId, cx: &mut Context<Self>) {
        let Some(session) = self.live_watchlist() else {
            return;
        };
        let Some(shown) = &mut self.watchlist_view.shown else {
            return;
        };
        if !watchlist::kept(shown, &title) {
            return;
        }
        let now = (self.watch_now)();
        cx.notify();
        self.work(
            cx,
            move || session.keep(&title, now),
            |shell, answer, cx| {
                if let Err(error) = &answer {
                    shell.show_notice(playlists::refusal(error), cx);
                }
                shell.load_watchlist(cx);
            },
        );
    }

    /// Whether the title of the page numbered `generation` is in the watchlist: its button
    /// shows once known, never while no watchlist is chosen.
    pub(super) fn read_watchlist_button(
        &mut self,
        generation: u64,
        item: ItemId,
        cx: &mut Context<Self>,
    ) {
        let Some(session) = self.live_watchlist() else {
            return;
        };
        self.work(
            cx,
            move || -> Result<Option<bool>, ProviderError> {
                if session.settings()?.choice.is_none() {
                    return Ok(None);
                }
                session.holds(&item).map(Some)
            },
            move |shell, held, _| {
                let Some(button) = shell.watchlist_button(generation) else {
                    return;
                };
                match held {
                    Ok(Some(on)) => {
                        let toggle = button.get_or_insert_with(Toggle::default);
                        let read_at = toggle.changes();
                        toggle.sync(on, read_at);
                    }
                    Ok(None) => *button = None,
                    // Not known: no button rather than a wrong one.
                    Err(_) => {}
                }
            },
        );
    }

    /// The watchlist's button of the film or series page numbered `generation`, if it is open.
    fn watchlist_button(&mut self, generation: u64) -> Option<&mut Option<Toggle>> {
        let Shell {
            details,
            series_pages,
            ..
        } = self;
        match details
            .iter_mut()
            .find(|page| page.generation() == generation)
        {
            Some(page) => Some(&mut page.watchlist),
            None => series_pages
                .iter_mut()
                .find(|page| page.generation() == generation)
                .map(|page| &mut page.watchlist),
        }
    }

    /// "Watchlist" on the page of a film or a series, or W there: on or off at once, asked of
    /// the server, taken back and said when it refuses.
    pub fn toggle_watchlist(&mut self, cx: &mut Context<Self>) {
        let Some(session) = self.live_watchlist() else {
            return;
        };
        let (generation, item, watched, button) = match self.navigator.current() {
            Screen::FilmDetail => {
                let Some(page) = self.details.last_mut() else {
                    return;
                };
                let watched =
                    matches!(&page.detail, Loadable::Ready(detail) if detail.film.watched);
                (
                    page.generation(),
                    page.id.clone(),
                    watched,
                    &mut page.watchlist,
                )
            }
            Screen::SeriesDetail => {
                let Some(page) = self.series_pages.last_mut() else {
                    return;
                };
                let watched = matches!(
                    &page.detail,
                    Loadable::Ready(detail) if detail.series.watched == Some(true)
                );
                (
                    page.generation(),
                    page.id.clone(),
                    watched,
                    &mut page.watchlist,
                )
            }
            _ => return,
        };
        let Some(wanted) = button.as_mut().and_then(Toggle::press) else {
            return;
        };
        // The posters of the title show it too, at once.
        self.marks.follow_watchlist(&item, wanted);
        let pressed = item.clone();
        let now = (self.watch_now)();
        cx.notify();
        self.work(
            cx,
            move || {
                if wanted {
                    session.add(&item, watched, now).map(|_| ())
                } else {
                    session.remove(&item)
                }
            },
            move |shell, answer, cx| {
                shell
                    .marks
                    .follow_watchlist(&pressed, if answer.is_ok() { wanted } else { !wanted });
                if let Some(toggle) = shell
                    .watchlist_button(generation)
                    .and_then(|button| button.as_mut())
                {
                    toggle.answered(wanted, &answer);
                }
                if let Err(error) = &answer {
                    shell.show_notice(playlists::refusal(error), cx);
                }
            },
        );
    }

    /// The watchlist's line of a poster's menu: on or off at once, asked of the server, taken
    /// back and said when it refuses.
    pub fn toggle_menu_watchlist(&mut self, cx: &mut Context<Self>) {
        let Some(session) = self.live_watchlist() else {
            return;
        };
        let Some(menu) = &mut self.playlist_menu else {
            return;
        };
        let Some(wanted) = menu.picker.press_watchlist() else {
            return;
        };
        let (item, watched, generation) = (
            menu.picker.item.clone(),
            menu.picker.watched,
            menu.generation,
        );
        // The posters of the title show it too, at once.
        self.marks.follow_watchlist(&item, wanted);
        let pressed = item.clone();
        let now = (self.watch_now)();
        cx.notify();
        self.work(
            cx,
            move || {
                if wanted {
                    session.add(&item, watched, now).map(|_| ())
                } else {
                    session.remove(&item)
                }
            },
            move |shell, answer, cx| {
                shell
                    .marks
                    .follow_watchlist(&pressed, if answer.is_ok() { wanted } else { !wanted });
                if let Some(menu) = shell
                    .playlist_menu
                    .as_mut()
                    .filter(|menu| menu.generation == generation)
                {
                    menu.picker.watchlist_answered(wanted, &answer);
                }
                if let Err(error) = &answer {
                    shell.show_notice(playlists::refusal(error), cx);
                }
            },
        );
    }

    /// The settings' two lines: the choice, and the playlists to choose from.
    pub(super) fn load_watchlist_settings(&mut self, cx: &mut Context<Self>) {
        let (Some(session), Some(server)) = (self.live_watchlist(), self.reachable()) else {
            return;
        };
        if !matches!(self.settings_page.watchlist, Some(Loadable::Ready(_))) {
            self.settings_page.watchlist = Some(Loadable::Loading);
        }
        self.work(
            cx,
            move || -> Result<WatchlistSettings, ProviderError> {
                let choice = session.settings()?.choice;
                let playlists = server.playlists(Some(0))?;
                Ok(WatchlistSettings { playlists, choice })
            },
            |shell, read, cx| {
                shell.settings_page.watchlist = Some(match read {
                    Ok(read) => Loadable::Ready(read),
                    Err(error) => Loadable::Failed(shell.failed(error, cx)),
                });
            },
        );
    }

    /// A playlist chosen as the watchlist in the settings, or none: shown at once, kept on the
    /// server, then the tile read again. A refusal puts the choice back and says so.
    pub fn choose_watchlist(&mut self, playlist: Option<ItemId>, cx: &mut Context<Self>) {
        self.settings_page.menus.close();
        let before = self.watchlist_choice();
        let delay = before.as_ref().map_or(Delay::default(), |c| c.delay);
        let choice = playlist.map(|playlist| Choice { playlist, delay });
        self.change_watchlist(before, choice, cx);
    }

    /// How long a watched title stays, chosen in the settings.
    pub fn choose_watchlist_delay(&mut self, delay: Delay, cx: &mut Context<Self>) {
        self.settings_page.menus.close();
        let before = self.watchlist_choice();
        let Some(playlist) = before.as_ref().map(|c| c.playlist.clone()) else {
            return;
        };
        self.change_watchlist(before, Some(Choice { playlist, delay }), cx);
    }

    /// The choice the settings show.
    pub fn watchlist_choice(&self) -> Option<Choice> {
        match &self.settings_page.watchlist {
            Some(Loadable::Ready(read)) => read.choice.clone(),
            _ => None,
        }
    }

    fn change_watchlist(
        &mut self,
        before: Option<Choice>,
        choice: Option<Choice>,
        cx: &mut Context<Self>,
    ) {
        let Some(session) = self.live_watchlist() else {
            return;
        };
        if before == choice {
            cx.notify();
            return;
        }
        if let Some(Loadable::Ready(read)) = &mut self.settings_page.watchlist {
            read.choice = choice.clone();
        }
        cx.notify();
        self.work(
            cx,
            move || session.choose(choice),
            move |shell, answer, cx| {
                if answer.is_err() {
                    if let Some(Loadable::Ready(read)) = &mut shell.settings_page.watchlist {
                        read.choice = before;
                    }
                    shell.show_notice(watchlist::NOT_SAVED, cx);
                }
                shell.load_watchlist(cx);
            },
        );
    }

    /// "Play all" on the page: the first title to watch; at the end of each, the card over the
    /// page offers the next, as a playlist's page does.
    pub fn play_watchlist(&mut self, window: &mut Window, cx: &mut Context<Self>) {
        let first =
            (self.watchlist_view.shown.as_ref()).and_then(|shown| queue(shown).first().cloned());
        if let Some(first) = first {
            self.play_watchlist_entry(first, true, false, window, cx);
        }
    }

    /// Plays `entry` of the titles to watch; the one after it, as the page shows them now, is
    /// kept for the card at its end. `go_on`: a title with nothing to play gives way to the next.
    /// `seamless`: it follows the title that just ended, so the player does not open again.
    pub(super) fn play_watchlist_entry(
        &mut self,
        entry: PlaylistEntry,
        go_on: bool,
        seamless: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) {
        if self.is_offline() {
            self.forget_click();
            self.show_notice("This needs the server.", cx);
            return;
        }
        if self.watchlist_view.busy {
            self.forget_click();
            return;
        }
        let Some(server) = self.server.clone() else {
            return;
        };
        let target = PlayTarget::of(&entry.title);
        let next = (self.watchlist_view.shown.as_ref())
            .and_then(|shown| playlists::after(&queue(shown), &entry.id));
        self.watchlist_view.busy = true;
        self.watchlist_view.playing = true;
        self.up_next.cancel();
        self.up_next_ticker = None;
        let quality = self.settings.default_quality.for_player();
        let task = cx
            .background_executor()
            .spawn(async move { home_page::start(&*server, &target, quality) });
        cx.spawn_in(window, async move |this, cx| {
            let started = task.await;
            this.update_in(cx, |shell, window, cx| {
                let origin = Origin::Watchlist;
                match started {
                    Ok(started) => {
                        let playing = Playing {
                            title: started.title,
                            subtitle: Some(started.subtitle),
                            list: Some(started.list),
                            desktop: Some(started.desktop),
                        };
                        shell.start_playback(
                            origin,
                            started.plan,
                            started.opened,
                            playing,
                            next,
                            seamless,
                            window,
                            cx,
                        );
                    }
                    Err(StartError::Server(error)) => {
                        let said = shell.failed(error, cx);
                        shell.tried(&origin, Some(said), cx);
                    }
                    Err(StartError::NothingToPlay) => match next {
                        Some(Next::Entry(next)) if go_on => {
                            shell.tried(&origin, None, cx);
                            shell.play_watchlist_entry(next, true, seamless, window, cx);
                        }
                        _ => shell.tried(&origin, Some("Nothing to play for this title."), cx),
                    },
                }
                cx.notify();
            })
            .ok();
        })
        .detach();
        cx.notify();
    }

    /// Now, as the watchlist dates what it sees.
    pub fn watchlist_now(&self) -> SystemTime {
        (self.watch_now)()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::{FakeServer, NOW, PlaylistCall, State};
    use crate::navigation::NavEntry;
    use bobine::provider::MediaServer;
    use bobine_core::watchlist::{DELAY_KEY, PLAYLIST_KEY, WATCHED_KEY};
    use gpui_kit::{ElementId, Modifiers, TestAppContext, VisualTestContext, WindowHandle};

    const WATCHLIST: &str = "playlist-watchlist";
    const DAY: i64 = 24 * 60 * 60;
    /// A film in no playlist.
    const FILM: &str = "film-6";

    /// The playlist "Watchlist" chosen as the watchlist, its series-2 seen watched two days ago.
    fn chosen(state: &mut State) {
        state
            .preferences
            .insert(PLAYLIST_KEY.into(), WATCHLIST.into());
        state.preferences.insert(
            WATCHED_KEY.into(),
            format!("{{\"series-2\":{}}}", NOW - 2 * DAY),
        );
    }

    /// The Home of a fake server first changed by `change`, signed in.
    fn signed_in(
        cx: &mut TestAppContext,
        change: impl FnOnce(&mut State),
    ) -> (FakeServer, WindowHandle<Shell>) {
        let server = FakeServer::new(12, true);
        change(&mut server.state.lock().unwrap());
        let connector: Arc<dyn bobine::provider::Connector> = Arc::new(server.clone());
        let window = cx.add_window(|_, cx| {
            crate::input::bind_keys(cx);
            crate::keys::bind(cx);
            Shell::new(
                None,
                Box::new(move || Ok(connector)),
                None,
                Arc::new(crate::fake::MemoryKeyring::default()),
                cx,
            )
        });
        cx.run_until_parked();
        (server, window)
    }

    fn drawn(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> VisualTestContext {
        let mut visual = VisualTestContext::from_window((*window).into(), cx);
        visual.run_until_parked();
        // The tile and the pages come in eased, on the real clock: measured once in place.
        std::thread::sleep(crate::motion::page());
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        visual
    }

    fn click_at(visual: &mut VisualTestContext, at: gpui_kit::Point<gpui_kit::Pixels>) {
        visual.simulate_mouse_move(at, None, Modifiers::none());
        visual.simulate_click(at, Modifiers::none());
        visual.run_until_parked();
    }

    fn click(visual: &mut VisualTestContext, selector: &'static str) {
        let at = visual
            .debug_bounds(selector)
            .unwrap_or_else(|| panic!("{selector} was not drawn"))
            .center();
        click_at(visual, at);
    }

    fn top(visual: &mut VisualTestContext, selector: &'static str) -> f32 {
        let bounds = visual.debug_bounds(selector);
        f32::from(
            bounds
                .unwrap_or_else(|| panic!("{selector} was not drawn"))
                .top(),
        )
    }

    fn screen(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Screen {
        window
            .read_with(cx, |shell, _| shell.navigator.current())
            .unwrap()
    }

    fn shown(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Option<Shown> {
        window
            .read_with(cx, |shell, _| shell.watchlist_view.shown.clone())
            .unwrap()
    }

    fn to_watch(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Vec<String> {
        let shown = shown(window, cx).expect("the watchlist is read");
        (shown.to_watch.iter())
            .map(|listed| listed.id.0.clone())
            .collect()
    }

    fn notice(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Option<&'static str> {
        window.read_with(cx, |shell, _| shell.notice).unwrap()
    }

    fn ringed(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Option<ElementId> {
        window
            .read_with(cx, |shell, _| shell.ring.shown_on().cloned())
            .unwrap()
    }

    /// `key` pressed until the ring is on `target`, a few times at most.
    fn ring_to(
        window: &WindowHandle<Shell>,
        visual: &mut VisualTestContext,
        key: &str,
        target: ElementId,
    ) {
        for _ in 0..8 {
            if ringed(window, visual) == Some(target.clone()) {
                return;
            }
            visual.simulate_keystrokes(key);
            visual.run_until_parked();
        }
        assert_eq!(ringed(window, visual), Some(target), "the ring reaches it");
    }

    fn held(server: &FakeServer, item: &str) -> bool {
        let entries = server.playlist(&ItemId(WATCHLIST.into())).unwrap();
        playlists::holds(&entries, &ItemId(item.into()))
    }

    fn on_film(window: &WindowHandle<Shell>, cx: &mut TestAppContext, film: &str) {
        let film = ItemId(film.into());
        window
            .update(cx, |shell, _, cx| shell.open_film(film, cx))
            .unwrap();
        cx.run_until_parked();
    }

    fn button(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Option<Toggle> {
        window
            .read_with(cx, |shell, _| match shell.navigator.current() {
                Screen::SeriesDetail => shell.series_pages.last().and_then(|page| page.watchlist),
                _ => shell.details.last().and_then(|page| page.watchlist),
            })
            .unwrap()
    }

    fn lists(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Vec<String> {
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::MyList, cx))
            .unwrap();
        cx.run_until_parked();
        window
            .read_with(cx, |shell, _| {
                (shell.lists.cards().iter())
                    .map(|card| card.name.clone())
                    .collect()
            })
            .unwrap()
    }

    fn menu_lines(
        window: &WindowHandle<Shell>,
        cx: &mut TestAppContext,
    ) -> Vec<(String, bool, bool)> {
        let film = ItemId(FILM.into());
        window
            .update(cx, |shell, _, cx| {
                shell.open_playlist_menu(film, false, false, None, cx)
            })
            .unwrap();
        cx.run_until_parked();
        window
            .read_with(cx, |shell, _| {
                let menu = shell.playlist_menu.as_ref().expect("the menu opened");
                (menu.picker.lines().into_iter())
                    .map(|line| (line.name, line.checked, line.watchlist))
                    .collect()
            })
            .unwrap()
    }

    #[gpui_kit::test]
    fn with_no_watchlist_chosen_nothing_changes_anywhere(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, |_| {});
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("home-row Continue watching").is_some());
        assert!(visual.debug_bounds("watchlist-tile").is_none(), "no tile");
        assert_eq!(shown(&window, cx), None);

        on_film(&window, cx, FILM);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("film-list").is_some());
        assert!(visual.debug_bounds("film-watchlist").is_none(), "no button");
        visual.simulate_keystrokes("w");
        visual.run_until_parked();
        assert_eq!(button(&window, cx), None);

        assert_eq!(
            menu_lines(&window, cx),
            [
                ("Late night".into(), false, false),
                ("Watchlist".into(), false, false)
            ],
            "the menu as before"
        );
        assert_eq!(lists(&window, cx), ["Late night", "Watchlist"]);

        let state = server.state.lock().unwrap();
        assert!(state.record.preference_writes.is_empty(), "nothing written");
        assert!(state.record.playlist_calls.is_empty(), "nothing taken out");
    }

    #[gpui_kit::test]
    fn the_tile_shows_under_continue_watching_and_a_click_opens_the_page(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        let visual = drawn(&window, cx);
        // Tall enough for the tile to be under the pointer without scrolling.
        visual.simulate_resize(gpui_kit::size(gpui_kit::px(1280.), gpui_kit::px(1600.)));
        let mut visual = drawn(&window, cx);
        let tile = top(&mut visual, "watchlist-tile");
        assert!(top(&mut visual, "home-row Continue watching") < tile);
        assert!(tile < top(&mut visual, "home-row Next up"));
        assert_eq!(to_watch(&window, cx), ["film-1", "series-1", "film-0"]);
        assert!(visual.debug_bounds("watchlist-tile-count").is_some());
        assert_eq!(watchlist::to_watch(3), "3 to watch");

        click(&mut visual, "watchlist-tile");
        assert_eq!(screen(&window, cx), Screen::Watchlist);
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("watchlist-page").is_some());
    }

    #[gpui_kit::test]
    fn the_keyboard_reaches_the_tile_and_enter_opens_the_page(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        let mut visual = drawn(&window, cx);
        visual.simulate_keystrokes("right");
        ring_to(&window, &mut visual, "down", "watchlist-tile".into());
        visual.simulate_keystrokes("enter");
        visual.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::Watchlist);
    }

    #[gpui_kit::test]
    fn the_home_shows_its_rows_without_the_watchlist_when_it_cannot_be_read(
        cx: &mut TestAppContext,
    ) {
        let (_server, window) = signed_in(cx, |state| {
            chosen(state);
            state.preferences_refusal = Some(ProviderError::Forbidden);
        });
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("home-row Continue watching").is_some());
        assert!(visual.debug_bounds("home-row Next up").is_some());
        assert!(visual.debug_bounds("watchlist-tile").is_none());
        window
            .read_with(cx, |shell, _| {
                let off = shell.watchlist_view.off.as_deref();
                assert!(off.is_some_and(|off| off.starts_with("The watchlist is off")));
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn the_page_shows_what_is_left_to_watch_in_order_then_the_watched_titles(
        cx: &mut TestAppContext,
    ) {
        let (_server, window) = signed_in(cx, chosen);
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert_eq!(screen(&window, cx), Screen::Watchlist);
        assert!(visual.debug_bounds("watchlist-count").is_some());
        let shown = shown(&window, cx).unwrap();
        let ids: Vec<&str> = (shown.to_watch.iter())
            .map(|listed| listed.id.0.as_str())
            .collect();
        assert_eq!(
            ids,
            ["film-1", "series-1", "film-0"],
            "the playlist's order"
        );
        // A series is one poster that says how many episodes are left.
        assert!(watchlist::caption(&shown.to_watch[1]).ends_with("left"));

        assert!(visual.debug_bounds("watchlist-watched").is_some());
        assert!(visual.debug_bounds("watchlist-watched 0").is_some());
        assert_eq!(shown.watched.len(), 1);
        assert_eq!(shown.watched[0].listed.id, ItemId("series-2".into()));
        let now = window
            .read_with(cx, |shell, _| shell.watchlist_now())
            .unwrap();
        assert_eq!(
            watchlist::leaves(shown.watched[0].leaves, now).as_deref(),
            Some("Leaves in 5 days")
        );
    }

    #[gpui_kit::test]
    fn keep_puts_a_watched_title_back_to_watch_by_a_click(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, chosen);
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        // Keep stands at the end of the title's line.
        let line = visual.debug_bounds("watchlist-watched 0").unwrap();
        let at = gpui_kit::point(line.right() - gpui_kit::px(20.), line.center().y);
        click_at(&mut visual, at);
        // Read again: in the playlist's order.
        assert_eq!(
            to_watch(&window, cx),
            ["film-1", "series-1", "series-2", "film-0"]
        );
        assert!(shown(&window, cx).unwrap().watched.is_empty());
        assert!(held(&server, "series-2-s1-e1"), "it stays in the playlist");
    }

    #[gpui_kit::test]
    fn the_keyboard_reaches_keep_and_enter_keeps(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        visual.simulate_keystrokes("right");
        ring_to(
            &window,
            &mut visual,
            "down",
            ("watchlist-keep", 0usize).into(),
        );
        visual.simulate_keystrokes("enter");
        visual.run_until_parked();
        assert!(shown(&window, cx).unwrap().watched.is_empty());
        assert!(to_watch(&window, cx).contains(&"series-2".to_string()));
    }

    #[gpui_kit::test]
    fn the_watchlist_button_of_a_film_page_puts_it_in_and_out_at_once(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, chosen);
        on_film(&window, cx, FILM);
        let mut visual = drawn(&window, cx);
        assert_eq!(button(&window, cx).map(|toggle| toggle.on()), Some(false));

        click(&mut visual, "film-watchlist");
        assert_eq!(button(&window, cx).map(|toggle| toggle.on()), Some(true));
        assert!(held(&server, FILM));

        // At once: on before the server answers.
        window
            .update(cx, |shell, _, cx| shell.toggle_watchlist(cx))
            .unwrap();
        assert_eq!(button(&window, cx).map(|toggle| toggle.on()), Some(false));
        cx.run_until_parked();
        assert!(!held(&server, FILM));
    }

    #[gpui_kit::test]
    fn a_title_in_the_watchlist_then_out_of_it_shows_a_full_bookmark_then_an_outline(
        cx: &mut TestAppContext,
    ) {
        let (_server, window) = signed_in(cx, chosen);
        on_film(&window, cx, FILM);
        let mut visual = drawn(&window, cx);
        assert!(
            visual
                .debug_bounds("BookmarkOutline film-watchlist")
                .is_some(),
            "a title out of the watchlist does not show an outlined bookmark"
        );

        click(&mut visual, "film-watchlist");
        assert!(
            visual.debug_bounds("Bookmark film-watchlist").is_some(),
            "a title in the watchlist does not show a full bookmark"
        );
        assert!(
            visual
                .debug_bounds("BookmarkOutline film-watchlist")
                .is_none()
        );

        click(&mut visual, "film-watchlist");
        assert!(
            visual
                .debug_bounds("BookmarkOutline film-watchlist")
                .is_some(),
            "a title taken out of the watchlist does not show an outlined bookmark again"
        );
        assert!(visual.debug_bounds("Bookmark film-watchlist").is_none());
    }

    #[gpui_kit::test]
    fn w_puts_the_title_of_its_page_in_the_watchlist(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, chosen);
        on_film(&window, cx, FILM);
        let mut visual = drawn(&window, cx);
        visual.simulate_keystrokes("w");
        visual.run_until_parked();
        assert_eq!(button(&window, cx).map(|toggle| toggle.on()), Some(true));
        assert!(held(&server, FILM));
    }

    #[gpui_kit::test]
    fn a_refused_watchlist_change_is_taken_back_and_said(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, |state| {
            chosen(state);
            state.playlist_refusal = Some(ProviderError::Forbidden);
        });
        on_film(&window, cx, FILM);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "film-watchlist");
        assert_eq!(button(&window, cx).map(|toggle| toggle.on()), Some(false));
        assert_eq!(
            notice(&window, cx),
            Some(playlists::refusal(&ProviderError::Forbidden))
        );
        assert!(!held(&server, FILM));
    }

    #[gpui_kit::test]
    fn the_page_of_a_series_in_the_watchlist_shows_its_button_on(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        window
            .update(cx, |shell, _, cx| {
                shell.open_series(ItemId("series-1".into()), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("series-watchlist").is_some());
        assert_eq!(button(&window, cx).map(|toggle| toggle.on()), Some(true));
    }

    #[gpui_kit::test]
    fn a_posters_menu_puts_the_title_in_the_watchlist_first(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, chosen);
        assert_eq!(
            menu_lines(&window, cx),
            [
                ("Watchlist".into(), false, true),
                ("Late night".into(), false, false)
            ]
        );
        window
            .update(cx, |shell, _, cx| shell.toggle_menu_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        assert!(held(&server, FILM));
        let lines = window
            .read_with(cx, |shell, _| {
                let menu = shell.playlist_menu.as_ref().unwrap();
                menu.picker.lines()[0].checked
            })
            .unwrap();
        assert!(lines, "checked");
        let calls = server.state.lock().unwrap().record.playlist_calls.clone();
        assert!(
            !calls
                .iter()
                .any(|call| matches!(call, PlaylistCall::Create(..))),
            "no playlist made"
        );
    }

    #[gpui_kit::test]
    fn the_chosen_playlist_no_longer_shows_among_the_other_playlists(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        assert_eq!(lists(&window, cx), ["Late night"]);
    }

    #[gpui_kit::test]
    fn the_settings_choose_the_watchlist_and_how_long_watched_titles_stay(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, |_| {});
        window
            .update(cx, |shell, _, cx| shell.open_settings(cx))
            .unwrap();
        cx.run_until_parked();
        window
            .read_with(cx, |shell, _| {
                let Some(Loadable::Ready(read)) = &shell.settings_page.watchlist else {
                    panic!("the watchlist's settings are not shown");
                };
                assert_eq!(read.choice, None);
                assert_eq!(read.playlists.len(), 2);
            })
            .unwrap();

        window
            .update(cx, |shell, _, cx| {
                shell.choose_watchlist(Some(ItemId(WATCHLIST.into())), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let saved = |key: &str| server.state.lock().unwrap().preferences.get(key).cloned();
        assert_eq!(saved(PLAYLIST_KEY).as_deref(), Some(WATCHLIST));
        assert!(shown(&window, cx).is_some(), "the tile comes");

        window
            .update(cx, |shell, _, cx| {
                shell.choose_watchlist_delay(Delay::ThirtyDays, cx)
            })
            .unwrap();
        cx.run_until_parked();
        assert!(saved(DELAY_KEY).is_some());
        let choice = window
            .read_with(cx, |shell, _| shell.watchlist_choice())
            .unwrap();
        assert_eq!(choice.map(|choice| choice.delay), Some(Delay::ThirtyDays));

        window
            .update(cx, |shell, _, cx| shell.choose_watchlist(None, cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(saved(PLAYLIST_KEY), None);
        assert_eq!(shown(&window, cx), None, "no tile");
    }

    #[gpui_kit::test]
    fn a_refused_choice_in_the_settings_is_put_back_and_said(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, |_| {});
        window
            .update(cx, |shell, _, cx| shell.open_settings(cx))
            .unwrap();
        cx.run_until_parked();
        server.state.lock().unwrap().preferences_refusal = Some(ProviderError::Forbidden);
        window
            .update(cx, |shell, _, cx| {
                shell.choose_watchlist(Some(ItemId(WATCHLIST.into())), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let choice = window
            .read_with(cx, |shell, _| shell.watchlist_choice())
            .unwrap();
        assert_eq!(choice, None);
        assert_eq!(notice(&window, cx), Some(watchlist::NOT_SAVED));
    }

    fn on_page(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> VisualTestContext {
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        drawn(window, cx)
    }

    fn played(server: &FakeServer) -> Vec<ItemId> {
        let state = server.state.lock().unwrap();
        (state.record.plays.iter())
            .map(|(id, _)| id.clone())
            .collect()
    }

    /// The next playback starts on a fake player: what it is told comes through the queue.
    fn arm_player(
        window: &WindowHandle<Shell>,
        cx: &mut TestAppContext,
    ) -> std::rc::Rc<std::cell::RefCell<Vec<crate::player::PlayerEvent>>> {
        let player = crate::player::fake::FakePlayer::default();
        let queued = player.queued.clone();
        window
            .update(cx, |shell, _, _| shell.fake_player = Some(player))
            .unwrap();
        queued
    }

    /// The title playing reaches its real end: the player goes, back to the page.
    fn end_of_title(
        queued: &std::rc::Rc<std::cell::RefCell<Vec<crate::player::PlayerEvent>>>,
        cx: &mut TestAppContext,
    ) {
        use crate::player::PlayerEvent;
        queued.borrow_mut().extend([
            PlayerEvent::Loaded,
            PlayerEvent::Duration(2820.),
            PlayerEvent::Position(2820.),
            PlayerEvent::EndOfFile,
        ]);
        cx.executor().advance_clock(super::super::PLAYER_TICK * 2);
        cx.run_until_parked();
    }

    #[gpui_kit::test]
    fn the_pages_title_is_never_under_the_capsules(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        let mut visual = on_page(&window, cx);
        let heading = visual.debug_bounds("watchlist-heading").expect("the title");
        for capsule in ["back-link", "pill-bar", "tool-bar"] {
            let capsule = visual.debug_bounds(capsule).expect(capsule);
            assert!(
                heading.top() >= capsule.bottom(),
                "{heading:?} under {capsule:?}"
            );
        }
    }

    #[gpui_kit::test]
    fn the_tile_is_whole_at_once_when_the_home_shows_again(cx: &mut TestAppContext) {
        let (_server, window) = signed_in(cx, chosen);
        let mut visual = drawn(&window, cx);
        let room = |visual: &mut VisualTestContext| {
            let room = visual.debug_bounds("watchlist-tile-room");
            f32::from(room.expect("the tile's room").size.height)
        };
        assert_eq!(room(&mut visual), crate::screens::WATCHLIST_TILE_HEIGHT);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::MyList, cx))
            .unwrap();
        drawn(&window, cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Home, cx))
            .unwrap();
        // Measured at once, without waiting for any move to end.
        let mut visual = VisualTestContext::from_window(window.into(), cx);
        visual.run_until_parked();
        assert_eq!(room(&mut visual), crate::screens::WATCHLIST_TILE_HEIGHT);
    }

    #[gpui_kit::test]
    fn a_read_that_fails_for_a_passing_reason_keeps_the_tile_and_the_page_says_why(
        cx: &mut TestAppContext,
    ) {
        let (server, window) = signed_in(cx, chosen);
        server.state.lock().unwrap().down = true;
        let mut visual = on_page(&window, cx);
        assert_eq!(to_watch(&window, cx), ["film-1", "series-1", "film-0"]);
        let off = window
            .read_with(cx, |shell, _| shell.watchlist_view.off.clone())
            .unwrap();
        assert!(off.is_some_and(|off| off.starts_with("The watchlist is off")));
        assert!(
            visual.debug_bounds("watchlist-count").is_some(),
            "the page still shows"
        );

        // Refused: the tile goes.
        {
            let mut state = server.state.lock().unwrap();
            state.down = false;
            state.preferences_refusal = Some(ProviderError::Forbidden);
        }
        window
            .update(cx, |shell, _, cx| shell.load_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(shown(&window, cx), None);
    }

    #[gpui_kit::test]
    fn play_all_plays_the_titles_to_watch_in_order_a_series_by_its_next_episode(
        cx: &mut TestAppContext,
    ) {
        let (server, window) = signed_in(cx, chosen);
        let mut visual = on_page(&window, cx);
        assert!(visual.debug_bounds("watchlist-play-all").is_some());
        let queued = arm_player(&window, cx);
        window
            .update(cx, |shell, window, cx| shell.play_watchlist(window, cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(played(&server), [ItemId("film-1".into())]);
        assert_eq!(screen(&window, cx), Screen::Player);

        end_of_title(&queued, cx);
        assert_eq!(screen(&window, cx), Screen::Watchlist);
        let offered = window
            .read_with(cx, |shell, _| shell.up_next.episode().cloned())
            .unwrap();
        let Some(Next::Entry(next)) = offered else {
            panic!("the card offers the next title: {offered:?}");
        };
        assert_eq!(next.title.id(), &ItemId("series-1-s1-e2".into()));
        arm_player(&window, cx);
        window
            .update(cx, |shell, window, cx| shell.play_up_next_now(window, cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(
            played(&server).last(),
            Some(&ItemId("series-1-s1-e2".into()))
        );
    }

    #[gpui_kit::test]
    fn a_poster_to_watch_opens_its_menu_and_takes_it_out_of_the_watchlist(cx: &mut TestAppContext) {
        let (server, window) = signed_in(cx, chosen);
        let mut visual = on_page(&window, cx);
        let id = ElementId::from(("watchlist-poster", 0usize));
        let card = visual
            .debug_bounds(Box::leak(format!("card-hover {id}").into_boxed_str()))
            .expect("the poster");
        visual.simulate_mouse_move(card.center(), None, Modifiers::none());
        visual.run_until_parked();
        let button = visual
            .debug_bounds(Box::leak(format!("card-playlist {id}").into_boxed_str()))
            .expect("its Add to playlist button");
        click_at(&mut visual, button.center());
        cx.run_until_parked();
        let first = window
            .read_with(cx, |shell, _| {
                let menu = shell.playlist_menu.as_ref().expect("the menu opened");
                assert_eq!(menu.picker.item, ItemId("film-1".into()));
                let line = &menu.picker.lines()[0];
                (line.watchlist, line.checked)
            })
            .unwrap();
        assert_eq!(first, (true, true), "the watchlist first, checked");
        window
            .update(cx, |shell, _, cx| shell.toggle_menu_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        assert!(!held(&server, "film-1"));
    }
}
