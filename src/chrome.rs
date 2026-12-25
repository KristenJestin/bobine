//! What frames the screens: the floating pill bar over every screen but the player, and the
//! back link of the detail pages under it.

use std::cell::Cell;
use std::rc::Rc;

use gpui_kit::prelude::*;
use gpui_kit::{
    Bounds, Context, Div, FontWeight, IntoElement, MouseButton, MouseDownEvent, Pixels, Point,
    Rgba, Role, SharedString, Stateful, Window, anchored, canvas, deferred, div, linear_color_stop,
    linear_gradient, point, px, rgb, rgba,
};

use crate::brand;
use crate::icons::{IconName, icon};
use crate::menu;
use crate::motion;
use crate::navigation::NavEntry;
use crate::shell::Shell;
use crate::theme;

/// The account menu is the only one of the bar: its button opens it, so that it is its own key.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Account;

/// Where the account button was last drawn, shared with the shell for its menu.
pub type ButtonBounds = Rc<Cell<Option<Bounds<Pixels>>>>;

/// The account button and its menu, as the bar draws them this frame.
pub struct AccountView {
    pub user: String,
    pub server: String,
    /// The menu is open: it answers the mouse.
    pub open: bool,
    /// The menu offers the Stats page: there is something to show.
    pub stats: bool,
    /// The menu offers to remove the downloads with the sign out, and says how much they hold.
    pub remove_downloads: Option<String>,
    /// How much of the menu shows, from 0 to 1: it may be fading out.
    pub shown: Option<f32>,
    pub bounds: ButtonBounds,
}

const MENU_WIDTH: f32 = 240.;
/// The user and their server, above the choices.
pub const MENU_HEADER: f32 = 44.;
/// The rule between the header and the choices, with its margins.
pub const MENU_RULE: f32 = 13.;
/// Under the pill bar, which ends 60 px down.
pub const BACK_LINK_TOP: f32 = 76.;

/// Where the account menu goes and how tall it is: under the button, its right edge on the
/// button's (the button is at the bar's end), and above it when there is no room below.
pub fn account_menu_place(
    button: Bounds<Pixels>,
    lines: usize,
    window_height: f32,
) -> (Point<Pixels>, f32) {
    let wanted = menu::height(lines) + MENU_HEADER + MENU_RULE;
    let (at, height) = menu::place(button, wanted, window_height);
    (point(button.right() - px(MENU_WIDTH), at.y), height)
}

/// The padding on each side of a page's entry, in a window `width` wide.
fn entry_side(_width: f32) -> f32 {
    12.
}

/// The letter the account button shows for `user`.
fn initial(_user: &str) -> Option<String> {
    None
}

/// The fill of an entry of the bar: clear, then the brand's coral as it becomes the section.
fn nav_fill(level: f32) -> Rgba {
    let clear = Rgba {
        a: 0.,
        ..theme::brand()
    };
    motion::mix(clear, theme::brand(), level)
}

/// The text of an entry: `rest` while it waits, the black written on the coral when it is lit.
fn nav_text(rest: Rgba, level: f32) -> Rgba {
    motion::mix(rest, theme::on_brand(), level)
}

/// The text of `entry` at rest: dimmed when it cannot open; offline (`offline` of the way in),
/// as the "Offline" pill comes.
fn entry_rest(entry: NavEntry, offline: Option<f32>) -> Rgba {
    match (entry.target(), entry.offline()) {
        (None, _) => theme::dim(),
        (Some(_), true) => theme::muted(),
        (Some(_), false) => motion::mix(theme::muted(), theme::dim(), offline.unwrap_or(0.)),
    }
}

/// Centred at the top, over the screen, in the same place on every screen; the search field opens
/// the palette, the account button the menu to sign out. `highlight` is how much each entry
/// shows as the section of the page, from 0 to 1: it eases from one to the next. `offline`: how
/// much the "Offline" pill shows; `server_down`: whether the window is offline now, the pill
/// still fading out once it is not.
pub fn pill_bar(
    highlight: [f32; NavEntry::ALL.len()],
    account: Option<AccountView>,
    discover: bool,
    offline: Option<f32>,
    server_down: bool,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    // Discover is there only while a request server is configured.
    let shown = NavEntry::BAR
        .into_iter()
        .filter(move |entry| discover || *entry != NavEntry::Discover)
        .map(|entry| {
            let index = NavEntry::ALL.iter().position(|e| *e == entry);
            (index.expect("every entry of the bar is in ALL"), entry)
        });
    let entries = shown.map(|(index, entry)| {
        let level = highlight[index];
        // Offline, only what the downloads hold can open; back online, all do while the pill
        // fades out.
        let live = entry.target().is_some() && (!server_down || entry.offline());
        let rest = entry_rest(entry, offline);
        let item = div()
            .id(("nav-entry", index))
            .debug_selector(move || format!("nav {}", entry.label()))
            .role(Role::Tab)
            .aria_label(entry.label())
            .aria_selected(level > 0.5)
            .px(px(entry_side(f32::from(window.viewport_size().width))))
            .py(px(8.))
            .rounded(px(theme::RADIUS))
            .text_size(px(13.))
            .text_color(nav_text(rest, level))
            .bg(nav_fill(level))
            // Downloads is its arrow: the bar keeps its width in a narrow window.
            .map(|item| match entry {
                NavEntry::Downloads => item
                    .px(px(9.))
                    .flex()
                    .items_center()
                    .child(icon(IconName::Download, 15.)),
                _ => item.child(entry.label()),
            });
        if live {
            item.cursor_pointer()
                .on_click(cx.listener(move |app, _, _, cx| app.select(entry, cx)))
        } else {
            item
        }
    });

    div()
        .absolute()
        .top(px(16.))
        .left_0()
        .right_0()
        .flex()
        .justify_center()
        .child(
            div()
                .id("pill-bar")
                .role(Role::Navigation)
                .debug_selector(|| "pill-bar".into())
                .flex()
                .items_center()
                .gap(px(4.))
                .p(px(5.))
                .rounded(px(theme::RADIUS_LARGE))
                .border_1()
                .border_color(theme::line())
                // A click on the bar never reaches what is under it.
                .occlude()
                // Opaque enough to read over a hero image: there is no blur behind it.
                .bg(rgba(0x141416ec))
                .child(brand::mark(32., window, cx).mr(px(6.)))
                .children(entries)
                .children(offline.map(offline_pill))
                .child(search_field(window, cx))
                .children(account.map(|account| account_button(account, window, cx))),
        )
}

/// "Offline", while the server cannot be reached, `shown` of the way in.
fn offline_pill(shown: f32) -> impl IntoElement {
    div()
        .id("offline-pill")
        .role(Role::Status)
        .aria_label("Offline")
        .debug_selector(|| "offline-pill".into())
        .opacity(shown)
        .flex()
        .items_center()
        .gap(px(6.))
        .px(px(10.))
        .py(px(5.))
        .rounded_full()
        .border_1()
        .border_color(theme::line())
        .text_size(px(12.))
        .text_color(theme::muted())
        .child(icon(IconName::Plug, 13.))
        .child("Offline")
}

/// The user's avatar, filled; a click opens their menu under it.
fn account_button(
    account: AccountView,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let drawn = account.bounds.clone();
    let shades = theme::Shades {
        rest: rgba(0xffffff00),
        hover: theme::line(),
        press: rgb(0x2e2e33),
    };
    let button = theme::eased("nav-account", shades, window, cx)
        .debug_selector(|| "nav-account".into())
        .role(Role::Button)
        .aria_label("Account")
        .aria_expanded(account.open)
        .size(px(32.))
        .flex_none()
        .flex()
        .items_center()
        .justify_center()
        .rounded_full()
        .text_color(if account.open {
            theme::text()
        } else {
            theme::muted()
        })
        .cursor_pointer()
        .hover(|style| style.text_color(theme::text()))
        .on_click(cx.listener(|shell, _, _, cx| shell.toggle_account_menu(cx)))
        .child(match initial(&account.user) {
            Some(letter) => div().child(letter),
            None => icon(IconName::UserCircle, 22.),
        });
    let under = account.bounds.get().zip(account.shown);
    div()
        .relative()
        .child(button)
        // Where the button is drawn, for its menu.
        .child(
            canvas(move |at, _, _| drawn.set(Some(at)), |_, _, _, _| {})
                .absolute()
                .inset_0(),
        )
        .children(under.map(|(button, shown)| account_menu(button, shown, &account, window, cx)))
}

/// Who is signed in, and the way out, over the rest of the page, `shown` of the way in. Only an
/// open menu answers the mouse: one fading out lets clicks through.
fn account_menu(
    button: Bounds<Pixels>,
    shown: f32,
    account: &AccountView,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let (open, stats) = (account.open, account.stats);
    let (user, server) = (account.user.as_str(), account.server.as_str());
    let lines = 2 + usize::from(stats) + usize::from(account.remove_downloads.is_some());
    let (at, height) = account_menu_place(button, lines, f32::from(window.viewport_size().height));
    // It comes into place from a little nearer its button.
    let toward_button = if at.y > button.top() { -8. } else { 8. };
    let rise = point(px(0.), px(toward_button * (1. - shown)));
    let settings = menu_line("account-settings", IconName::Gear, "Settings", window, cx)
        .when(open, |line| {
            line.on_click(cx.listener(|shell, _, _, cx| shell.open_settings(cx)))
        });
    let stats = stats.then(|| {
        menu_line("account-stats", IconName::ChartBar, "Stats", window, cx).when(open, |line| {
            line.on_click(cx.listener(|shell, _, _, cx| shell.open_stats(cx)))
        })
    });
    let sign_out = menu_line("sign-out", IconName::SignOut, "Sign out", window, cx)
        .when(open, |line| {
            line.on_click(cx.listener(|shell, _, window, cx| shell.sign_out(window, cx)))
        });
    // A sign out keeps the downloads, hidden until the same account signs in again.
    let remove = account.remove_downloads.clone().map(|label| {
        menu_line("sign-out-remove", IconName::Trash, label, window, cx).when(open, |line| {
            line.on_click(cx.listener(|shell, _, window, cx| shell.sign_out_removing(window, cx)))
        })
    });
    deferred(
        anchored()
            .position(at + rise)
            .snap_to_window_with_margin(px(menu::MARGIN))
            .child(
                div()
                    .id("account-menu")
                    .role(Role::Menu)
                    .aria_label("Account")
                    .opacity(shown)
                    .h(px(height))
                    .overflow_y_scroll()
                    .w(px(MENU_WIDTH))
                    .p(px(6.))
                    .flex()
                    .flex_col()
                    .rounded(px(theme::RADIUS_LARGE))
                    .border_1()
                    .border_color(theme::line())
                    .bg(theme::panel())
                    .when(open, |menu| {
                        menu.occlude().on_mouse_down_out(cx.listener(
                            |shell, event: &MouseDownEvent, _, cx| {
                                // A side button is Back: it closes the menu itself, once.
                                if matches!(event.button, MouseButton::Navigate(_)) {
                                    return;
                                }
                                shell.pressed_outside_account_menu(event.position, cx);
                            },
                        ))
                    })
                    .child(
                        div()
                            .h(px(MENU_HEADER))
                            .flex_none()
                            .px(px(12.))
                            .flex()
                            .flex_col()
                            .justify_center()
                            .child(
                                div()
                                    .truncate()
                                    .text_size(px(13.))
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .child(user.to_string()),
                            )
                            .child(
                                div()
                                    .truncate()
                                    .text_size(px(12.))
                                    .text_color(theme::dim())
                                    .child(server.to_string()),
                            ),
                    )
                    .child(
                        div()
                            .flex_none()
                            .h(px(1.))
                            .mx(px(6.))
                            .my(px(6.))
                            .bg(theme::line()),
                    )
                    .child(settings)
                    .children(stats)
                    .child(sign_out)
                    .children(remove),
            ),
    )
}

/// One choice of the account menu: an icon and a word.
fn menu_line(
    id: &'static str,
    glyph: IconName,
    label: impl Into<SharedString>,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let label = label.into();
    theme::eased(id, theme::Shades::line(), window, cx)
        .debug_selector(|| id.into())
        .role(Role::MenuItem)
        .aria_label(label.clone())
        .flex()
        .items_center()
        .gap(px(10.))
        .flex_none()
        .h(px(menu::LINE))
        .px(px(12.))
        .rounded(px(7.))
        .text_size(px(13.))
        .cursor_pointer()
        .child(icon(glyph, 14.).text_color(theme::muted()))
        .child(label)
}

/// Opens the search palette, like Ctrl+K.
fn search_field(window: &mut Window, cx: &mut Context<Shell>) -> Stateful<Div> {
    theme::eased("nav-search", theme::Shades::line(), window, cx)
        .role(Role::Button)
        .aria_label("Search")
        .aria_keyshortcuts("Ctrl+K")
        .ml(px(6.))
        .flex()
        .items_center()
        .gap(px(10.))
        .py(px(6.))
        .pl(px(10.))
        .pr(px(8.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .text_size(px(13.))
        .text_color(theme::muted())
        .cursor_pointer()
        .on_click(cx.listener(|app, _, window, cx| {
            app.open_search(window, cx);
        }))
        .child(icon(IconName::Search, 14.))
        .child("Search")
        .child(
            div()
                .px(px(6.))
                .py(px(1.))
                .rounded(px(5.))
                .bg(theme::line())
                .text_size(px(11.))
                .text_color(theme::muted())
                .child("Ctrl K"),
        )
}

/// Darkens the top of a backdrop a little, so that the bar over it stays readable.
pub fn bar_fade() -> Div {
    div()
        .absolute()
        .top_0()
        .left_0()
        .right_0()
        .h(px(BAR_FADE))
        .bg(linear_gradient(
            180.,
            linear_color_stop(rgba(0x09090a99), 0.),
            linear_color_stop(rgba(0x09090a00), 1.),
        ))
}

/// How far down the shade behind the bar goes.
const BAR_FADE: f32 = 140.;

/// Top left of a detail page, under the pill bar: an arrow and `Movies`. `scrolled` is the
/// page's scroll offset (zero or less): the link goes with the page.
pub fn back_link(
    label: &'static str,
    scrolled: f32,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    // Readable over a page scrolled under it.
    let shades = theme::Shades {
        rest: rgba(0x09090acc),
        hover: theme::line(),
        press: rgb(0x2e2e33),
    };
    theme::eased("back-link", shades, window, cx)
        .debug_selector(|| "back-link".into())
        .role(Role::Button)
        .aria_label("Back")
        .aria_description(label)
        .flex()
        .items_center()
        .gap(px(6.))
        .absolute()
        .top(px(BACK_LINK_TOP + scrolled))
        .left(px(40.))
        .px(px(10.))
        .py(px(6.))
        .rounded(px(theme::RADIUS))
        .text_size(px(14.))
        .text_color(theme::muted())
        .cursor_pointer()
        .hover(|style| style.text_color(theme::text()))
        .on_click(cx.listener(|app, _, _, cx| {
            app.go_back(cx);
        }))
        .child(icon(IconName::ArrowLeft, 16.))
        .child(label)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::menu::Menus;
    use gpui_kit::size;

    #[test]
    fn the_active_pill_is_coral_with_text_that_reads_on_it() {
        assert_eq!(nav_fill(1.), theme::brand());
        assert_eq!(nav_text(theme::muted(), 1.), theme::on_brand());
        assert!(crate::theme::contrast(nav_text(theme::muted(), 1.), nav_fill(1.)) >= 4.5);
        // A section that is not the page's stays clear.
        assert_eq!(nav_fill(0.).a, 0.);
    }

    #[test]
    fn the_entries_that_need_the_server_dim_with_the_offline_pill() {
        let halfway = entry_rest(NavEntry::Films, Some(0.5));
        assert_ne!(halfway, theme::muted(), "not lit any more");
        assert_ne!(halfway, theme::dim(), "not dimmed yet");
        let dimmed = entry_rest(NavEntry::Films, Some(1.));
        let dim = theme::dim();
        let channels = |c: Rgba| [c.r, c.g, c.b, c.a];
        for (got, want) in channels(dimmed).into_iter().zip(channels(dim)) {
            assert!((got - want).abs() < 1e-6, "{dimmed:?} is not {dim:?}");
        }
        assert_eq!(entry_rest(NavEntry::Films, None), theme::muted());
        assert_eq!(entry_rest(NavEntry::Downloads, Some(1.)), theme::muted());
    }

    #[test]
    fn the_entries_get_closer_in_a_narrow_window_before_anything_overflows() {
        assert_eq!(entry_side(1898.), 15., "the mockup's window");
        assert_eq!(entry_side(1440.), 15.);
        assert_eq!(entry_side(640.), 6., "as close as they get");
        assert_eq!(entry_side(480.), 6., "never closer");
        let at_960 = entry_side(960.);
        assert!(6. < at_960 && at_960 < 15., "{at_960}");
        let widths = [640., 700., 800., 900., 960., 1000., 1040., 1200.];
        let sides = widths.map(entry_side);
        assert!(sides.windows(2).all(|w| w[0] <= w[1]), "{sides:?}");
    }

    #[test]
    fn the_account_shows_the_first_letter_of_the_users_name() {
        assert_eq!(initial("ada").as_deref(), Some("A"));
        assert_eq!(initial("Élodie").as_deref(), Some("É"));
        assert_eq!(
            initial(" bob").as_deref(),
            Some("B"),
            "spaces are not a letter"
        );
        assert_eq!(initial(""), None, "no name: the icon stays");
    }

    fn button_at(top: f32) -> Bounds<Pixels> {
        Bounds::new(point(px(900.), px(top)), size(px(32.), px(32.)))
    }

    #[test]
    fn the_account_menu_opens_under_its_button_with_the_same_right_edge() {
        let (at, height) = account_menu_place(button_at(16.), 2, 810.);
        assert_eq!(at, point(px(932. - MENU_WIDTH), px(54.)));
        assert_eq!(height, menu::height(2) + MENU_HEADER + MENU_RULE);
    }

    #[test]
    fn the_account_menu_closes_on_an_outside_click() {
        let mut menus = Menus::default();
        menus.toggle(Account);
        menus.pressed_outside(None);
        assert_eq!(menus.open(), None);
    }

    #[test]
    fn the_account_menu_closes_on_escape() {
        let mut menus = Menus::default();
        menus.toggle(Account);
        assert!(menus.escape());
        assert_eq!(menus.open(), None);
        // With none open, Escape is for the page.
        assert!(!menus.escape());
    }

    #[test]
    fn a_click_on_the_account_button_closes_its_open_menu() {
        let mut menus = Menus::default();
        menus.toggle(Account);
        // The press reaches the menu's outside first, then the button's click.
        menus.pressed_outside(Some(Account));
        menus.toggle(Account);
        assert_eq!(menus.open(), None);
    }
}
