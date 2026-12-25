//! The Stats page: what the viewer watched, read at sign-in, after a playback and when the page
//! opens, and offered in the account menu only while there is something to show.

use std::rc::Rc;
use std::sync::Arc;

use gpui_kit::Context;

use super::Shell;
use crate::navigation::Screen;
use crate::stats;

impl Shell {
    /// Reads the watch history again, at sign-in, after a playback and when the page opens, not
    /// at each arrival on the Home: a long history takes a while. The stats before stay shown
    /// until it comes, or stay if it cannot be read. Nothing to show takes the page away.
    pub(super) fn load_stats(&mut self, cx: &mut Context<Self>) {
        // Offline, nothing is read: the flag would stay set, and no read come after.
        if self.reachable().is_none() || self.stats_reading {
            return;
        }
        self.stats_reading = true;
        self.stats_asked += 1;
        let asked = self.stats_asked;
        let clock = self.clock;
        let session = self.server.clone();
        self.ask(
            cx,
            // Counted here, off the window's thread: a long history takes a while.
            move |server| {
                server
                    .watch_history()
                    .map(|history| stats::of(&history, clock()))
            },
            move |shell, stats, cx| {
                // An answer for a user who signed out meanwhile is not the next user's.
                let same = match (&session, &shell.server) {
                    (Some(asked), Some(now)) => Arc::ptr_eq(asked, now),
                    _ => false,
                };
                if !same || shell.stats_asked != asked {
                    return;
                }
                shell.stats_reading = false;
                // A read that failed leaves what was shown: the next one may well succeed.
                let Ok(stats) = stats else {
                    return;
                };
                shell.stats = stats.map(Rc::new);
                if shell.stats.is_none() {
                    shell.navigator.forget(|screen| screen == Screen::Stats);
                }
                cx.notify();
            },
        );
    }

    /// The account menu's "Stats": over the screen the viewer is on, which Escape returns to.
    pub fn open_stats(&mut self, cx: &mut Context<Self>) {
        self.account_menu.close();
        if self.stats.is_none() || self.navigator.current() == Screen::Stats {
            cx.notify();
            return;
        }
        self.forward.clear();
        self.navigator.open(Screen::Stats);
        self.load_stats(cx);
        cx.notify();
    }
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use bobine::provider::{Connector, HistorySource, ProviderError, WatchHistory};
    use gpui_kit::{Modifiers, TestAppContext, VisualTestContext, WindowHandle};

    use super::*;
    use crate::fake::{self, FakeServer, MemoryKeyring};

    use crate::fake::NOW;

    /// A shell on a kept session of a server that holds `history`.
    fn start(history: WatchHistory, cx: &mut TestAppContext) -> (FakeServer, WindowHandle<Shell>) {
        let server = FakeServer::new(6, true);
        server.state.lock().unwrap().history = history;
        let window = start_on(&server, cx);
        (server, window)
    }

    fn start_on(server: &FakeServer, cx: &mut TestAppContext) -> WindowHandle<Shell> {
        let connector: Arc<dyn Connector> = Arc::new(server.clone());
        let window = cx.add_window(|_, cx| {
            crate::keys::bind(cx);
            Shell::new(
                None,
                Box::new(move || Ok(connector)),
                None,
                Arc::new(MemoryKeyring::default()),
                cx,
            )
        });
        cx.run_until_parked();
        window
    }

    fn drawn(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> VisualTestContext {
        let visual = VisualTestContext::from_window((*window).into(), cx);
        visual.run_until_parked();
        visual
    }

    fn click(visual: &mut VisualTestContext, selector: &'static str) {
        let at = visual
            .debug_bounds(selector)
            .unwrap_or_else(|| panic!("{selector} was not drawn"))
            .center();
        visual.simulate_mouse_move(at, None, Modifiers::none());
        visual.simulate_click(at, Modifiers::none());
        visual.run_until_parked();
    }

    fn screen(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Screen {
        window
            .update(cx, |shell, _, _| shell.navigator.current())
            .unwrap()
    }

    fn source(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Option<HistorySource> {
        window
            .update(cx, |shell, _, _| {
                shell.stats.as_ref().map(|stats| stats.source)
            })
            .unwrap()
    }

    fn reload(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| shell.load_stats(cx))
            .unwrap();
        cx.run_until_parked();
    }

    fn reads(server: &FakeServer) -> u32 {
        server.state.lock().unwrap().record.histories
    }

    #[gpui_kit::test]
    fn with_the_plugin_its_numbers_are_shown(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_server, window) = start(history, cx);
        assert_eq!(source(&window, cx), Some(HistorySource::PlaybackReporting));
        let mut visual = drawn(&window, cx);
        click(&mut visual, "nav-account");
        click(&mut visual, "account-stats");
        assert_eq!(screen(&window, cx), Screen::Stats);
        assert!(visual.debug_bounds("stats-page").is_some());
        assert!(
            visual.debug_bounds("stats-days").is_some(),
            "by day of the week"
        );
        assert!(visual.debug_bounds("stats-hours").is_some(), "by hour");
        assert!(visual.debug_bounds("stats-no-activity").is_none());
        // Escape leaves it for where it was reached from.
        visual.simulate_keystrokes("escape");
        assert_eq!(screen(&window, cx), Screen::Home);
    }

    /// A poster of the most watched has its title under it, as the other cards do, inside the
    /// row: a title without a poster is never left unnamed.
    #[gpui_kit::test]
    fn a_most_watched_title_says_its_name(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlayedItems, NOW);
        let (_server, window) = start(history, cx);
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        let rows = ["stats-movies", "stats-series"].map(|row| {
            visual
                .debug_bounds(row)
                .unwrap_or_else(|| panic!("{row} was not drawn"))
        });
        let caption = visual
            .debug_bounds("card-caption")
            .expect("a caption under a poster");
        assert!(
            rows.iter()
                .any(|row| caption.top() > row.top() && caption.bottom() <= row.bottom()),
            "the caption {caption:?} is not under a poster of the rows {rows:?}"
        );
    }

    #[gpui_kit::test]
    fn without_the_plugin_the_played_items_are_used_and_the_page_says_so(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlayedItems, NOW);
        let (_server, window) = start(history, cx);
        assert_eq!(source(&window, cx), Some(HistorySource::PlayedItems));
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(visual.debug_bounds("stats-source").is_some());
        assert!(
            visual.debug_bounds("stats-no-activity").is_some(),
            "no empty charts: the page says why there are none"
        );
        assert!(visual.debug_bounds("stats-days").is_none());
        let note = crate::screens::stats::source_note(HistorySource::PlayedItems);
        assert!(note.contains("played"));
        assert!(
            note.contains("A season marked played at once counts as watched that day."),
            "{note}"
        );
    }

    #[gpui_kit::test]
    fn with_no_data_at_all_there_is_no_page(cx: &mut TestAppContext) {
        let nothing = WatchHistory {
            source: HistorySource::PlayedItems,
            plays: Vec::new(),
        };
        let (server, window) = start(nothing, cx);
        assert_eq!(
            server.state.lock().unwrap().record.histories,
            1,
            "it was asked"
        );
        assert_eq!(source(&window, cx), None);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "nav-account");
        assert!(visual.debug_bounds("account-settings").is_some());
        assert!(
            visual.debug_bounds("account-stats").is_none(),
            "no way to reach it"
        );
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        assert_eq!(screen(&window, cx), Screen::Home);
    }

    #[gpui_kit::test]
    fn the_page_goes_when_the_history_is_found_empty_again(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (server, window) = start(history, cx);
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        assert_eq!(screen(&window, cx), Screen::Stats);
        server.state.lock().unwrap().history.plays.clear();
        reload(&window, cx);
        assert_eq!(source(&window, cx), None);
        assert_ne!(screen(&window, cx), Screen::Stats);
    }

    #[gpui_kit::test]
    fn a_history_that_cannot_be_read_keeps_the_stats_and_the_page(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (server, window) = start(history, cx);
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        cx.run_until_parked();
        server.state.lock().unwrap().history_error = Some(ProviderError::Server(500));
        reload(&window, cx);
        assert_eq!(source(&window, cx), Some(HistorySource::PlaybackReporting));
        assert_eq!(screen(&window, cx), Screen::Stats);
    }

    #[gpui_kit::test]
    fn a_first_read_that_fails_shows_no_page(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        server.state.lock().unwrap().history_error = Some(ProviderError::Server(500));
        let window = start_on(&server, cx);
        assert_eq!(source(&window, cx), None);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "nav-account");
        assert!(visual.debug_bounds("account-stats").is_none());
    }

    #[gpui_kit::test]
    fn home_arrivals_do_not_read_the_history_again_opening_the_page_does(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (server, window) = start(history, cx);
        assert_eq!(reads(&server), 1, "read at sign-in");
        let mut visual = drawn(&window, cx);
        window
            .update(cx, |shell, _, cx| shell.open_settings(cx))
            .unwrap();
        visual.simulate_keystrokes("escape");
        assert_eq!(screen(&window, cx), Screen::Home);
        assert_eq!(reads(&server), 1, "back on the Home");
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(reads(&server), 2, "the page opened");
        visual.simulate_keystrokes("escape");
        assert_eq!(screen(&window, cx), Screen::Home);
        assert_eq!(reads(&server), 2, "back on the Home again");
    }

    #[gpui_kit::test]
    fn a_playback_ended_on_the_home_reads_the_history_again(cx: &mut TestAppContext) {
        let (server, window) = start(fake::watch_history(HistorySource::PlayedItems, NOW), cx);
        window
            .update(cx, |shell, _, cx| {
                shell.after_playback(std::thread::spawn(|| {}), cx)
            })
            .unwrap();
        cx.run_until_parked();
        assert_eq!(reads(&server), 2);
    }

    #[gpui_kit::test]
    fn a_playback_started_from_the_stats_page_shows_its_numbers_when_back_on_it(
        cx: &mut TestAppContext,
    ) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (server, window) = start(history, cx);
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        visual.simulate_keystrokes("right enter");
        visual.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::FilmDetail);
        assert_eq!(reads(&server), 2, "sign-in and the page");
        // The server now holds another history, the one the playback just made.
        server.state.lock().unwrap().history = fake::watch_history(HistorySource::PlayedItems, NOW);
        window
            .update(cx, |shell, _, cx| {
                shell.after_playback(std::thread::spawn(|| {}), cx)
            })
            .unwrap();
        visual.run_until_parked();
        assert_eq!(reads(&server), 3, "read again at the playback's end");
        visual.simulate_keystrokes("escape");
        assert_eq!(screen(&window, cx), Screen::Stats);
        assert_eq!(source(&window, cx), Some(HistorySource::PlayedItems));
    }

    #[gpui_kit::test]
    fn no_second_read_while_one_runs(cx: &mut TestAppContext) {
        let (server, window) = start(fake::watch_history(HistorySource::PlayedItems, NOW), cx);
        window
            .update(cx, |shell, _, cx| {
                shell.load_stats(cx);
                shell.load_stats(cx);
            })
            .unwrap();
        cx.run_until_parked();
        assert_eq!(reads(&server), 2, "one more read, not two");
        reload(&window, cx);
        assert_eq!(reads(&server), 3, "once it landed, the next one is read");
    }

    #[gpui_kit::test]
    fn the_arrows_put_the_ring_on_a_poster_and_enter_opens_it(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_server, window) = start(history, cx);
        window
            .update(cx, |shell, _, cx| shell.open_stats(cx))
            .unwrap();
        let mut visual = drawn(&window, cx);
        visual.simulate_keystrokes("right");
        let ringed = window
            .read_with(cx, |shell, _| shell.ring.shown_on().cloned())
            .unwrap();
        assert_eq!(ringed, Some(("stats-movies", 0usize).into()));
        // The row below, further down the page: the page scrolls to it.
        visual.simulate_keystrokes("down");
        visual.run_until_parked();
        let ringed = window
            .read_with(cx, |shell, _| shell.ring.shown_on().cloned())
            .unwrap();
        assert_eq!(ringed, Some(("stats-series", 0usize).into()));
        let bounds = visual
            .debug_bounds("stats-series")
            .expect("the row is drawn");
        let height = window
            .update(cx, |_, window, _| f32::from(window.viewport_size().height))
            .unwrap();
        assert!(
            f32::from(bounds.bottom()) <= height,
            "{bounds:?} in {height}"
        );
        visual.simulate_keystrokes("up");
        visual.simulate_keystrokes("enter");
        visual.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::FilmDetail);
    }

    #[gpui_kit::test]
    fn a_history_still_loading_when_another_user_signs_in_is_not_theirs(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_first, window) = start(history, cx);
        let second = FakeServer::new(6, true);
        second.state.lock().unwrap().history = fake::watch_history(HistorySource::PlayedItems, NOW);
        // The first user's history is asked, and the second user is in before it comes:
        // nothing is parked in between, so the first answer lands in the second session.
        window
            .update(cx, |shell, window, cx| {
                shell.stats = None;
                shell.load_stats(cx);
                shell.sign_out(window, cx);
                shell.server = Some(Arc::new(second.clone()));
                shell.login = None;
            })
            .unwrap();
        cx.run_until_parked();
        assert_eq!(
            source(&window, cx),
            None,
            "the first user's stats are dropped"
        );
        reload(&window, cx);
        assert_eq!(source(&window, cx), Some(HistorySource::PlayedItems));
    }

    fn offset(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> f32 {
        window
            .update(cx, |shell, _, _| {
                f32::from(shell.stats_scrolls[0].offset().y)
            })
            .unwrap()
    }

    #[gpui_kit::test]
    fn back_stays_in_place_and_answers_when_the_page_is_scrolled(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_server, window) = start(history, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "nav-account");
        click(&mut visual, "account-stats");
        assert_eq!(screen(&window, cx), Screen::Stats);
        // Back comes in with the page, by the real clock: measured once it is in place.
        std::thread::sleep(crate::motion::curtain());
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        let place = |visual: &mut VisualTestContext| {
            let back = visual.debug_bounds("back-link").expect("Back");
            f32::from(back.center().y)
        };
        let before = place(&mut visual);
        let by = window
            .update(cx, |shell, _, _| {
                let page = &shell.stats_scrolls[0];
                let by = f32::from(page.max_offset().y).min(120.);
                page.set_offset(gpui_kit::point(gpui_kit::px(0.), gpui_kit::px(-by)));
                by
            })
            .unwrap();
        assert!(by > 0., "the stats page is taller than the window");
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        assert_eq!(
            place(&mut visual),
            before,
            "Back did not go up with the page"
        );
        click(&mut visual, "back-link");
        assert_ne!(screen(&window, cx), Screen::Stats, "Back answered");
    }

    /// On a narrow window Back keeps its own room, left of the pages: it covers no entry, and
    /// every entry still answers.
    #[gpui_kit::test]
    fn in_a_narrow_window_back_never_covers_an_entry(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_server, window) = start(history, cx);
        let mut visual = drawn(&window, cx);
        visual.simulate_resize(gpui_kit::size(gpui_kit::px(640.), gpui_kit::px(900.)));
        visual.run_until_parked();
        click(&mut visual, "nav-account");
        click(&mut visual, "account-stats");
        assert_eq!(screen(&window, cx), Screen::Stats);
        std::thread::sleep(crate::motion::curtain());
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        let back = visual.debug_bounds("back-link").expect("Back");
        let pages = visual.debug_bounds("pill-bar").expect("the pages");
        assert!(f32::from(back.left()) >= 0., "{back:?} inside the window");
        assert!(back.right() <= pages.left(), "{back:?} left of {pages:?}");
        click(&mut visual, "nav Lists");
        assert_eq!(screen(&window, cx), Screen::MyList, "the entry answered");
    }

    /// A wheel over a capsule never scrolls the page under it; between two capsules, it does.
    #[gpui_kit::test]
    fn a_capsule_keeps_the_pointer_from_the_page_and_the_gap_between_them_does_not(
        cx: &mut TestAppContext,
    ) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_server, window) = start(history, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "nav-account");
        click(&mut visual, "account-stats");
        assert_eq!(screen(&window, cx), Screen::Stats);
        let pages = visual.debug_bounds("pill-bar").expect("the pages");
        let tools = visual.debug_bounds("tool-bar").expect("the tools");
        assert!(
            pages.right() < tools.left(),
            "{pages:?} apart from {tools:?}"
        );
        let y = pages.center().y;
        let wheel = |x: gpui_kit::Pixels, visual: &mut VisualTestContext| {
            let at = gpui_kit::point(x, y);
            visual.simulate_mouse_move(at, None, Modifiers::none());
            visual.simulate_event(gpui_kit::ScrollWheelEvent {
                position: at,
                delta: gpui_kit::ScrollDelta::Lines(gpui_kit::point(0., -3.)),
                modifiers: Modifiers::none(),
                touch_phase: gpui_kit::TouchPhase::Moved,
            });
            visual.run_until_parked();
        };
        // In the pages' padding, left of the mark: on the capsule, over no entry.
        wheel(pages.left() + gpui_kit::px(6.), &mut visual);
        wheel(tools.right() - gpui_kit::px(4.), &mut visual);
        assert_eq!(
            offset(&window, cx),
            0.,
            "the page did not scroll under a capsule"
        );
        wheel((pages.right() + tools.left()) / 2., &mut visual);
        assert!(
            offset(&window, cx) < 0.,
            "the page scrolled between the capsules"
        );
    }

    #[gpui_kit::test]
    fn the_next_user_finds_the_stats_page_at_its_top(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let (_server, window) = start(history, cx);
        let scrolled = |shell: &Shell| -> Vec<f32> {
            shell
                .stats_scrolls
                .iter()
                .map(|scroll| f32::from(scroll.offset().y) + f32::from(scroll.offset().x))
                .collect()
        };
        window
            .update(cx, |shell, window, cx| {
                for scroll in &shell.stats_scrolls {
                    scroll.set_offset(gpui_kit::point(gpui_kit::px(-40.), gpui_kit::px(-300.)));
                }
                assert!(scrolled(shell).iter().all(|offset| *offset != 0.));
                shell.sign_out(window, cx);
                assert_eq!(scrolled(shell), [0., 0., 0.]);
            })
            .unwrap();
    }

    #[gpui_kit::test]
    fn the_stats_are_counted_on_the_shells_clock(cx: &mut TestAppContext) {
        let history = fake::watch_history(HistorySource::PlaybackReporting, NOW);
        let expected = crate::stats::of(&history, bobine::provider::LocalTime::from_unix(NOW));
        let (_server, window) = start(history, cx);
        let shown = window
            .read_with(cx, |shell, _| shell.stats.as_deref().cloned())
            .unwrap();
        assert_eq!(shown, expected);
    }
}
