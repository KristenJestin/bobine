//! Edit Home (#375): the Home's rows the viewer shows and orders, kept for the account signed in
//! in the settings, and the keyboard's way through their list on the Settings screen.

use gpui_kit::{Context, point, px};

use super::Shell;
use super::pages::Loadable;
use crate::home_layout::{self, HomeLayout, Slot};
use crate::ring::Direction;

/// The room the pill bar takes at the top of the window: Edit Home scrolled into view goes under
/// it.
const UNDER_BAR: f32 = 104.;

/// A control of a line of Edit Home, from left to right.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HomeControl {
    Up,
    Down,
    Switch,
}

/// Where the keyboard is in Edit Home: on Reset, over the list, or on a control of the line of
/// the `n`th row.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HomeRing {
    Reset,
    Row(usize, HomeControl),
}

/// Where an arrow takes the ring from `ring`, over a list of `rows` lines. The first arrow shows
/// it on Reset, at the top. The featured picture's line, the first, has only its switch.
fn step(ring: Option<HomeRing>, direction: Direction, rows: usize) -> HomeRing {
    use Direction::{Down, Left, Right, Up};
    use HomeControl as C;
    let next = match (ring, direction) {
        (None, _) | (Some(HomeRing::Reset), Up | Left | Right) => HomeRing::Reset,
        (Some(HomeRing::Reset), Down) => HomeRing::Row(0, C::Switch),
        (Some(HomeRing::Row(0, _)), Up) => HomeRing::Reset,
        (Some(HomeRing::Row(at, control)), Up) => HomeRing::Row(at - 1, control),
        (Some(HomeRing::Row(at, control)), Down) => {
            HomeRing::Row((at + 1).min(rows.saturating_sub(1)), control)
        }
        (Some(HomeRing::Row(at, control)), Left) => HomeRing::Row(
            at,
            match control {
                C::Switch => C::Down,
                C::Down | C::Up => C::Up,
            },
        ),
        (Some(HomeRing::Row(at, control)), Right) => HomeRing::Row(
            at,
            match control {
                C::Up => C::Down,
                C::Down | C::Switch => C::Switch,
            },
        ),
    };
    match next {
        HomeRing::Row(0, _) => HomeRing::Row(0, C::Switch),
        other => other,
    }
}

impl Shell {
    /// The libraries the Home has a row for, by id, in the server's order.
    pub fn home_libraries(&self) -> Vec<&str> {
        match &self.home.latest {
            Some(Loadable::Ready(rows)) => {
                (rows.iter()).map(|row| row.library.id.0.as_str()).collect()
            }
            _ => Vec::new(),
        }
    }

    /// Their names, in the same order.
    pub fn home_library_names(&self) -> Vec<&str> {
        match &self.home.latest {
            Some(Loadable::Ready(rows)) => {
                (rows.iter()).map(|row| row.library.name.as_str()).collect()
            }
            _ => Vec::new(),
        }
    }

    /// What the account signed in chose for its Home; none when it never did.
    pub fn home_layout(&self) -> Option<&HomeLayout> {
        self.settings.home_layouts.get(&self.account()?)
    }

    /// The Home's rows in their order, whether each shows: what the Home draws and Edit Home
    /// lists.
    pub fn home_slots(&self) -> Vec<Slot> {
        let watchlist = self.watchlist_view.shown.is_some();
        home_layout::slots(self.home_layout(), &self.home_libraries(), watchlist)
    }

    /// The switch of the `at`th row: the Home shows it, or no longer does.
    pub fn toggle_home_row(&mut self, at: usize, cx: &mut Context<Self>) {
        let mut slots = self.home_slots();
        let Some(slot) = slots.get_mut(at) else {
            return;
        };
        slot.shown = !slot.shown;
        self.keep_home(&slots, cx);
    }

    /// An arrow of the `at`th row: it goes one place up or down.
    pub fn move_home_row(&mut self, at: usize, up: bool, cx: &mut Context<Self>) {
        let slots = self.home_slots();
        if home_layout::can_move(&slots, at, up) {
            self.keep_home(&home_layout::moved(&slots, at, up), cx);
        }
    }

    /// Reset: the account's choice is forgotten, and its Home is today's again.
    pub fn reset_home(&mut self, cx: &mut Context<Self>) {
        if let Some(account) = self.account() {
            self.settings.home_layouts.remove(&account);
            self.keep_settings();
        }
        cx.notify();
    }

    fn keep_home(&mut self, slots: &[Slot], cx: &mut Context<Self>) {
        let Some(account) = self.account() else {
            return;
        };
        let layout = home_layout::layout(slots, &self.home_libraries(), self.home_layout());
        self.settings.home_layouts.insert(account, layout);
        self.keep_settings();
        cx.notify();
    }

    /// An arrow on the Settings screen: the ring goes through Edit Home, and the page brings
    /// it whole into a window `window_height` high when it can.
    pub(super) fn ring_edit_home(
        &mut self,
        direction: Direction,
        window_height: f32,
        cx: &mut Context<Self>,
    ) {
        let rows = self.home_slots().len();
        let page = &mut self.settings_page;
        page.home_ring = Some(step(page.home_ring, direction, rows));
        if let Some(drawn) = page.home_drawn.get() {
            let (top, bottom) = (f32::from(drawn.top()), f32::from(drawn.bottom()));
            if top < UNDER_BAR || bottom > window_height {
                let (offset, max) = (page.scroll.offset(), page.scroll.max_offset());
                let y = (f32::from(offset.y) - (top - UNDER_BAR)).clamp(-f32::from(max.y), 0.);
                page.scroll.set_offset(point(offset.x, px(y)));
            }
        }
        cx.notify();
    }

    /// Enter on the Settings screen: what a click on the control the ring is on does. An arrow
    /// pressed takes the ring with its row, so that Enter again moves it on.
    pub(super) fn press_edit_home(&mut self, cx: &mut Context<Self>) {
        match self.settings_page.home_ring {
            None => {}
            Some(HomeRing::Reset) => self.reset_home(cx),
            Some(HomeRing::Row(at, HomeControl::Switch)) => self.toggle_home_row(at, cx),
            Some(HomeRing::Row(at, control)) => {
                let up = control == HomeControl::Up;
                if home_layout::can_move(&self.home_slots(), at, up) {
                    self.move_home_row(at, up, cx);
                    let to = if up { at - 1 } else { at + 1 };
                    self.settings_page.home_ring = Some(HomeRing::Row(to, control));
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use std::path::PathBuf;
    use std::sync::Arc;

    use bobine::provider::Connector;
    use gpui_kit::{Modifiers, TestAppContext, VisualTestContext, WindowHandle, px, size};

    use super::*;
    use crate::config::Settings;
    use crate::fake::{FakeServer, MemoryKeyring};
    use crate::home_layout::{CONTINUE_WATCHING, FEATURED, NEXT_UP};
    use crate::navigation::Screen;

    const ACCOUNT: &str = "server-1/user-1";
    const RESUME: &str = "home-row Continue watching";
    const NEXT: &str = "home-row Next up";
    const MOVIES: &str = "home-row Recently added Movies";

    /// A shell signed in on `server`, its settings at `path`.
    fn start_on(
        server: FakeServer,
        path: Option<PathBuf>,
        cx: &mut TestAppContext,
    ) -> WindowHandle<Shell> {
        let connector: Arc<dyn Connector> = Arc::new(server);
        let window = cx.add_window(|_, cx| {
            crate::keys::bind(cx);
            Shell::new(
                None,
                Box::new(move || Ok(connector)),
                path,
                Arc::new(MemoryKeyring::default()),
                cx,
            )
        });
        cx.run_until_parked();
        window
    }

    fn start(path: Option<PathBuf>, cx: &mut TestAppContext) -> WindowHandle<Shell> {
        start_on(FakeServer::new(6, true), path, cx)
    }

    /// Drawn in a window tall enough for every row and every line of Edit Home.
    fn drawn(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> VisualTestContext {
        let visual = VisualTestContext::from_window((*window).into(), cx);
        visual.simulate_resize(size(px(1280.), px(1800.)));
        visual.run_until_parked();
        visual
    }

    fn bounds(
        visual: &mut VisualTestContext,
        selector: &str,
    ) -> Option<gpui_kit::Bounds<gpui_kit::Pixels>> {
        visual.debug_bounds(selector.to_string().leak())
    }

    fn top(visual: &mut VisualTestContext, selector: &str) -> f32 {
        let found = bounds(visual, selector).unwrap_or_else(|| panic!("{selector} was not drawn"));
        f32::from(found.top())
    }

    fn click(visual: &mut VisualTestContext, selector: &str) {
        let at = bounds(visual, selector)
            .unwrap_or_else(|| panic!("{selector} was not drawn"))
            .center();
        visual.simulate_mouse_move(at, None, Modifiers::none());
        visual.simulate_click(at, Modifiers::none());
        visual.run_until_parked();
    }

    fn open_settings(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| shell.open_settings(cx))
            .unwrap();
        cx.run_until_parked();
    }

    fn go_home(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| {
                shell.select(crate::navigation::NavEntry::Home, cx)
            })
            .unwrap();
        cx.run_until_parked();
    }

    fn screen(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Screen {
        window
            .read_with(cx, |shell, _| shell.navigator.current())
            .unwrap()
    }

    fn kept(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Option<HomeLayout> {
        window
            .read_with(cx, |shell, _| shell.home_layout().cloned())
            .unwrap()
    }

    /// The rows in order, as the Home is drawn: above, below.
    fn in_order(visual: &mut VisualTestContext, rows: &[&str]) {
        let tops: Vec<f32> = rows.iter().map(|row| top(visual, row)).collect();
        assert!(
            tops.windows(2).all(|pair| pair[0] < pair[1]),
            "the rows {rows:?} are drawn at {tops:?}, not in this order"
        );
    }

    #[gpui_kit::test]
    fn never_changed_the_home_shows_todays_rows_in_todays_order(cx: &mut TestAppContext) {
        let window = start(None, cx);
        let mut visual = drawn(&window, cx);
        assert!(
            bounds(&mut visual, "hero").is_some(),
            "the featured picture"
        );
        in_order(&mut visual, &[RESUME, NEXT, MOVIES]);
        assert_eq!(kept(&window, cx), None, "nothing written");
    }

    #[gpui_kit::test]
    fn a_row_hidden_is_not_on_the_home_and_shown_again_is_back_at_its_place(
        cx: &mut TestAppContext,
    ) {
        let window = start(None, cx);
        open_settings(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(bounds(&mut visual, "edit-home-switch Next up: shown").is_some());
        click(&mut visual, "edit-home Next up");
        assert!(
            bounds(&mut visual, "edit-home-switch Next up: hidden").is_some(),
            "its switch says it is hidden"
        );
        go_home(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(
            bounds(&mut visual, NEXT).is_none(),
            "Next up is not on the Home"
        );
        in_order(&mut visual, &[RESUME, MOVIES]);

        open_settings(&window, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "edit-home Next up");
        go_home(&window, cx);
        let mut visual = drawn(&window, cx);
        in_order(&mut visual, &[RESUME, NEXT, MOVIES]);
    }

    #[gpui_kit::test]
    fn a_row_moved_up_or_down_the_home_follows_and_the_order_is_the_same_at_the_next_start(
        cx: &mut TestAppContext,
    ) {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let window = start(Some(path.clone()), cx);
        open_settings(&window, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "edit-home-up Next up");
        click(&mut visual, "edit-home-down Continue watching");
        go_home(&window, cx);
        let mut visual = drawn(&window, cx);
        in_order(&mut visual, &[NEXT, RESUME]);

        let read = Settings::read(&path);
        let order = &read
            .home_layouts
            .get(ACCOUNT)
            .expect("kept for the account")
            .order;
        assert_eq!(order[..2], [FEATURED, NEXT_UP], "{order:?}");
        assert!(order.contains(&CONTINUE_WATCHING.to_string()));

        let again = start(Some(path), cx);
        let mut visual = drawn(&again, cx);
        in_order(&mut visual, &[NEXT, RESUME]);
    }

    #[gpui_kit::test]
    fn the_featured_picture_hidden_the_first_row_is_under_the_bar(cx: &mut TestAppContext) {
        let window = start(None, cx);
        open_settings(&window, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "edit-home Featured picture");
        assert!(
            bounds(&mut visual, "edit-home-up Featured picture").is_none(),
            "the featured picture never moves"
        );
        go_home(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(bounds(&mut visual, "hero").is_none(), "no header");
        let first = top(&mut visual, RESUME);
        assert!(
            (104. ..200.).contains(&first),
            "the first row starts at {first}, not right under the bar"
        );
    }

    #[gpui_kit::test]
    fn two_accounts_each_have_their_own_home(cx: &mut TestAppContext) {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let first = start(Some(path.clone()), cx);
        open_settings(&first, cx);
        let mut visual = drawn(&first, cx);
        click(&mut visual, "edit-home Next up");

        let second = start_on(
            FakeServer::new(6, true).on_server("server-2"),
            Some(path.clone()),
            cx,
        );
        let mut visual = drawn(&second, cx);
        in_order(&mut visual, &[RESUME, NEXT, MOVIES]);
        assert_eq!(kept(&second, cx), None, "the other account chose nothing");

        let again = start(Some(path), cx);
        let mut visual = drawn(&again, cx);
        assert!(
            bounds(&mut visual, NEXT).is_none(),
            "the first keeps its own"
        );
    }

    #[gpui_kit::test]
    fn reset_gives_todays_home(cx: &mut TestAppContext) {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("bobine/settings.toml");
        let window = start(Some(path.clone()), cx);
        open_settings(&window, cx);
        let mut visual = drawn(&window, cx);
        click(&mut visual, "edit-home-up Next up");
        click(&mut visual, "edit-home Featured picture");
        click(&mut visual, "edit-home-reset");
        assert_eq!(kept(&window, cx), None);
        assert!(
            Settings::read(&path).home_layouts.is_empty(),
            "forgotten in the file"
        );
        go_home(&window, cx);
        let mut visual = drawn(&window, cx);
        assert!(bounds(&mut visual, "hero").is_some());
        in_order(&mut visual, &[RESUME, NEXT, MOVIES]);
    }

    #[gpui_kit::test]
    fn every_row_hidden_the_home_says_so_and_offers_edit_home(cx: &mut TestAppContext) {
        let window = start(None, cx);
        window
            .update(cx, |shell, _, cx| {
                for at in 0..shell.home_slots().len() {
                    shell.toggle_home_row(at, cx);
                }
            })
            .unwrap();
        let mut visual = drawn(&window, cx);
        assert!(
            bounds(&mut visual, "home-every-row-hidden").is_some(),
            "the Home says every row is hidden"
        );
        click(&mut visual, "home-edit");
        assert_eq!(screen(&window, cx), Screen::Settings);
    }

    #[gpui_kit::test]
    fn all_of_it_with_the_keyboard_and_named_for_assistive_technology(cx: &mut TestAppContext) {
        let window = start(None, cx);
        open_settings(&window, cx);
        let mut visual = drawn(&window, cx);
        let ring = |visual: &mut VisualTestContext| {
            window
                .read_with(visual, |shell, _| shell.settings_page.home_ring)
                .unwrap()
        };
        visual.simulate_keystrokes("down");
        visual.run_until_parked();
        assert_eq!(
            ring(&mut visual),
            Some(HomeRing::Reset),
            "the ring shows on Reset"
        );
        assert!(bounds(&mut visual, "edit-home-ring Reset").is_some());
        // The featured picture's switch.
        visual.simulate_keystrokes("down enter");
        assert_eq!(
            kept(&window, cx).map(|kept| kept.hidden.contains(FEATURED)),
            Some(true),
            "Enter on its switch hides the featured picture"
        );
        // Continue watching's arrow down, pressed twice: the ring follows the row.
        visual.simulate_keystrokes("down left enter enter");
        let order = kept(&window, cx).expect("kept").order;
        assert_eq!(
            order[..4],
            [FEATURED, NEXT_UP, "downloaded", CONTINUE_WATCHING]
        );
        assert_eq!(ring(&mut visual), Some(HomeRing::Row(3, HomeControl::Down)));
        // Up to Reset, and Enter.
        visual.simulate_keystrokes("up up up up enter");
        assert_eq!(kept(&window, cx), None, "Reset by the keyboard");

        // Each control bears the name assistive technology reads.
        let mut visual = drawn(&window, cx);
        for named in [
            "edit-home Continue watching",
            "edit-home-up Continue watching",
            "edit-home-down Continue watching",
            "edit-home-switch Continue watching: shown",
            "edit-home Recently added in Movies",
            "edit-home-reset",
        ] {
            assert!(bounds(&mut visual, named).is_some(), "{named} is not drawn");
        }
    }

    #[test]
    fn the_ring_goes_down_the_lines_and_across_their_controls() {
        use Direction::{Down, Left, Right, Up};
        assert_eq!(step(None, Up, 6), HomeRing::Reset);
        assert_eq!(
            step(Some(HomeRing::Reset), Down, 6),
            HomeRing::Row(0, HomeControl::Switch)
        );
        let featured = HomeRing::Row(0, HomeControl::Switch);
        assert_eq!(
            step(Some(featured), Left, 6),
            featured,
            "no arrows on the header's line"
        );
        let resume = step(Some(featured), Down, 6);
        assert_eq!(
            step(Some(resume), Left, 6),
            HomeRing::Row(1, HomeControl::Down)
        );
        let up = HomeRing::Row(1, HomeControl::Up);
        assert_eq!(
            step(Some(up), Right, 6),
            HomeRing::Row(1, HomeControl::Down)
        );
        assert_eq!(
            step(Some(HomeRing::Row(5, HomeControl::Up)), Down, 6),
            HomeRing::Row(5, HomeControl::Up)
        );
        assert_eq!(step(Some(featured), Up, 6), HomeRing::Reset);
    }
}
