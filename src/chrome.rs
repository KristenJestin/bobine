//! What frames the screens: three capsules floating at the top of every screen but the player:
//! Back on the pages that lead back, the pages, and the tools.

use std::cell::Cell;
use std::rc::Rc;

use gpui_kit::prelude::*;
use gpui_kit::{
    Bounds, Context, Div, FontWeight, IntoElement, MouseButton, MouseDownEvent, Pixels, Point,
    Rgba, Role, SharedString, Stateful, Window, anchored, canvas, deferred, div, linear_color_stop,
    linear_gradient, point, px, rgb, rgba, size,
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
/// How high each capsule is, and how far from the window's top it floats: they end 70 px down.
const CAPSULE: f32 = 52.;
const CAPSULE_TOP: f32 = 18.;
/// Between two capsules.
const CAPSULE_GAP: f32 = 9.;
/// The least room between a capsule and the window's side.
const SIDE_ROOM: f32 = 16.;
/// A tool's round button, and the account's circle.
const TOOL: f32 = 38.;
const AVATAR: f32 = 30.;
/// Dark glass: dark enough to read over a bright picture, since nothing behind it is blurred.
const GLASS: u32 = 0x141319ec;
/// The thin light edge of a capsule: white, 10 %.
const EDGE: u32 = 0xffffff1a;
/// How far right of its place Back's arrow starts as it comes in.
const BACK_SLIDE: f32 = 14.;
/// How far left the arrow moves under the pointer.
const BACK_NUDGE: f32 = 3.;

/// Where the account menu goes and how tall it is: under the capsule its button is in, its right
/// edge on the button's (the button is at the bar's end), and above it when there is no room
/// below.
pub fn account_menu_place(
    button: Bounds<Pixels>,
    lines: usize,
    window_height: f32,
) -> (Point<Pixels>, f32) {
    let wanted = menu::height(lines) + MENU_HEADER + MENU_RULE;
    // From the capsule's edges, not the smaller button's: the menu never covers the bar.
    let inset = px((CAPSULE - AVATAR) / 2.);
    let capsule = Bounds::new(
        point(button.left(), button.top() - inset),
        size(button.size.width, px(CAPSULE)),
    );
    let (at, height) = menu::place(capsule, wanted, window_height);
    (point(button.right() - px(MENU_WIDTH), at.y), height)
}

/// The padding on each side of a page's entry, in a window `width` wide: the full 15 px from
/// 1040 px, down to 6 px at 640 px. The entries get closer first, so that the capsules stay whole.
fn entry_side(width: f32) -> f32 {
    let room = ((width - 640.) / (1040. - 640.)).clamp(0., 1.);
    6. + 9. * room
}

/// The letter the account button shows for `user`; none for an empty name.
fn initial(user: &str) -> Option<String> {
    let first = user.trim_start().chars().next()?;
    Some(first.to_uppercase().collect())
}

/// How Back stands, `shown` of the way in: its circle's diameter, and how far right of its place
/// its arrow is. With the animations reduced, it only fades.
fn back_pose(shown: f32, moves: bool) -> (f32, f32) {
    if !moves {
        return (CAPSULE, 0.);
    }
    (
        CAPSULE * (1. - 0.4 * (1. - shown)),
        BACK_SLIDE * (1. - shown),
    )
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

/// Back as the bar draws it this frame.
pub struct BackView {
    /// Where it leads, for its description: kept while it leaves.
    pub label: &'static str,
    /// How much of it shows, from 0 to 1.
    pub shown: f32,
    /// The page leads back: leaving, it answers nothing.
    pub live: bool,
    /// The animations are not reduced: it grows and its arrow slides.
    pub moves: bool,
}

/// What the top bar shows this frame. `highlight` is how much each entry shows as the section of
/// the page, from 0 to 1: it eases from one to the next. `offline`: how much the "Offline" pill
/// shows; `server_down`: whether the window is offline now, the pill still fading out once it is
/// not.
pub struct TopBar {
    pub highlight: [f32; NavEntry::ALL.len()],
    pub back: Option<BackView>,
    pub account: Option<AccountView>,
    pub discover: bool,
    pub offline: Option<f32>,
    pub server_down: bool,
}

/// A capsule of dark glass, fully round, that keeps the pointer from the page under it.
fn capsule(element: Stateful<Div>) -> Stateful<Div> {
    element
        .h(px(CAPSULE))
        .flex_none()
        .flex()
        .items_center()
        .rounded_full()
        .border_1()
        .border_color(rgba(EDGE))
        .shadow_lg()
        .occlude()
}

/// Centred at the top, over the screen, in the same place on every screen: Back, the pages, then
/// the tools (the search, the downloads and the account).
pub fn top_bar(bar: TopBar, window: &mut Window, cx: &mut Context<Shell>) -> impl IntoElement {
    let TopBar {
        highlight,
        back,
        account,
        discover,
        offline,
        server_down,
    } = bar;
    let side = entry_side(f32::from(window.viewport_size().width));
    // Discover is there only while a request server is configured.
    let shown = NavEntry::PAGES
        .into_iter()
        .filter(move |entry| discover || *entry != NavEntry::Discover)
        .map(|entry| (entry_index(entry), entry));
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
            .h(px(36.))
            .px(px(side))
            .flex()
            .items_center()
            .rounded_full()
            .text_size(px(14.))
            .font_weight(FontWeight::MEDIUM)
            .text_color(nav_text(rest, level))
            .bg(nav_fill(level))
            .child(entry.label());
        if live {
            item.cursor_pointer()
                .on_click(cx.listener(move |app, _, _, cx| app.select(entry, cx)))
        } else {
            item
        }
    });
    let pages = capsule(div().id("pill-bar"))
        .role(Role::Navigation)
        .debug_selector(|| "pill-bar".into())
        .bg(rgba(GLASS))
        .gap(px(2.))
        .pl(px(13.))
        .pr(px(8.))
        .child(brand::mark(30., window, cx).mr(px(7.)))
        .children(entries);

    let downloads = NavEntry::Downloads;
    let lit = highlight[entry_index(downloads)];
    let tools = capsule(div().id("tool-bar"))
        .role(Role::Toolbar)
        .aria_label("Tools")
        .debug_selector(|| "tool-bar".into())
        .bg(rgba(GLASS))
        .gap(px(2.))
        .pl(px(7.))
        .pr(px(11.))
        .children(offline.map(|shown| offline_pill(shown).mr(px(4.))))
        .child(
            tool("nav-search", 0., window, cx)
                .aria_label("Search")
                .aria_keyshortcuts("Ctrl+K")
                .on_click(cx.listener(|app, _, window, cx| {
                    app.open_search(window, cx);
                }))
                .child(icon(IconName::Search, 18.)),
        )
        .child(
            tool("nav Downloads", lit, window, cx)
                .aria_label(downloads.label())
                .on_click(cx.listener(move |app, _, _, cx| app.select(downloads, cx)))
                .child(icon(IconName::Download, 19.)),
        )
        .children(account.map(|account| account_button(account, window, cx).ml(px(4.))));

    // The pages and the tools are centred together. Room for Back is kept at their left whether
    // it shows or not, so that nothing jumps from one page to the next in a narrow window.
    div()
        .absolute()
        .top(px(CAPSULE_TOP))
        .left_0()
        .right_0()
        .flex()
        .child(div().flex_1().min_w(px(SIDE_ROOM + CAPSULE + CAPSULE_GAP)))
        .child(
            div()
                .relative()
                .flex_none()
                .flex()
                .gap(px(CAPSULE_GAP))
                .children(back.map(|back| back_button(back, window, cx)))
                .child(pages)
                .child(tools),
        )
        .child(div().flex_1().min_w(px(SIDE_ROOM)))
}

fn entry_index(entry: NavEntry) -> usize {
    let index = NavEntry::ALL.iter().position(|e| *e == entry);
    index.expect("every entry of the bar is in ALL")
}

/// A round button of the tools, that lights up under the pointer; `lit` of the way to the coral
/// of the page shown.
fn tool(id: &'static str, lit: f32, window: &mut Window, cx: &mut Context<Shell>) -> Stateful<Div> {
    let shades = theme::Shades {
        rest: nav_fill(lit),
        hover: motion::mix(theme::line(), theme::brand(), lit),
        press: motion::mix(rgb(0x2e2e33), theme::brand(), lit),
    };
    theme::eased(id, shades, window, cx)
        .debug_selector(move || id.into())
        .role(Role::Button)
        .size(px(TOOL))
        .flex_none()
        .flex()
        .items_center()
        .justify_center()
        .rounded_full()
        .text_color(nav_text(theme::muted(), lit))
        .cursor_pointer()
        .when(lit <= 0., |tool| {
            tool.hover(|style| style.text_color(theme::text()))
        })
}

/// Back, a round button left of the pages, `shown` of the way in: its circle grows as it fades
/// in, anchored on the pages' side, and its arrow slides in from the right. It is placed from the
/// pages' capsule, out of the layout that centres them, so that it moves nothing.
fn back_button(back: BackView, window: &mut Window, cx: &mut Context<Shell>) -> Div {
    let (side, slide) = back_pose(back.shown, back.moves);
    let shades = theme::Shades {
        rest: rgba(GLASS),
        hover: rgba(0x2a2930f0),
        press: rgba(0x34333af0),
    };
    let button = theme::eased("back-link", shades, window, cx)
        .debug_selector(|| "back-link".into())
        .role(Role::Button)
        .aria_label("Back")
        .aria_description(back.label)
        .group("back-link")
        .absolute()
        .right_0()
        .top(px((CAPSULE - side) / 2.))
        .size(px(side))
        .flex()
        .items_center()
        .justify_center()
        .rounded_full()
        .border_1()
        .border_color(rgba(EDGE))
        .shadow_lg()
        .opacity(back.shown)
        .text_color(theme::muted())
        .child(
            div()
                .relative()
                .left(px(slide))
                .group_hover("back-link", |style| style.left(px(slide - BACK_NUDGE)))
                .child(icon(IconName::ArrowLeft, 20.)),
        )
        .when(back.live, |button| {
            button
                .occlude()
                .cursor_pointer()
                .hover(|style| style.text_color(theme::text()))
                .on_click(cx.listener(|app, _, _, cx| {
                    app.go_back(cx);
                }))
        });
    div()
        .absolute()
        .top_0()
        .left(px(-(CAPSULE + CAPSULE_GAP)))
        .size(px(CAPSULE))
        .child(button)
}

/// "Offline", while the server cannot be reached, `shown` of the way in.
fn offline_pill(shown: f32) -> Stateful<Div> {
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

/// The first letter of the user's name in a neutral circle (coral says only where the viewer
/// is); a click opens their menu under it.
fn account_button(account: AccountView, window: &mut Window, cx: &mut Context<Shell>) -> Div {
    let drawn = account.bounds.clone();
    let shades = theme::Shades {
        rest: rgba(0xffffff1f),
        hover: rgba(0xffffff33),
        press: rgba(0xffffff14),
    };
    let button = theme::eased("nav-account", shades, window, cx)
        .debug_selector(|| "nav-account".into())
        .role(Role::Button)
        .aria_label("Account")
        .aria_expanded(account.open)
        .size(px(AVATAR))
        .flex_none()
        .flex()
        .items_center()
        .justify_center()
        .rounded_full()
        .text_size(px(13.))
        .font_weight(FontWeight::SEMIBOLD)
        .text_color(theme::text())
        .cursor_pointer()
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::menu::Menus;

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

    #[test]
    fn back_grows_as_it_comes_its_arrow_sliding_in_from_the_right() {
        let (small, right) = back_pose(0., true);
        let (half, nearer) = back_pose(0.5, true);
        assert!(small < half && half < CAPSULE, "{small} {half}");
        assert!(right > nearer && nearer > 0., "{right} {nearer}");
        assert_eq!(back_pose(1., true), (CAPSULE, 0.), "whole once in");
        // With the animations reduced, it only fades.
        assert_eq!(back_pose(0., false), (CAPSULE, 0.));
    }

    fn button_at(top: f32) -> Bounds<Pixels> {
        Bounds::new(point(px(900.), px(top)), size(px(AVATAR), px(AVATAR)))
    }

    #[test]
    fn the_account_menu_opens_under_the_capsule_with_its_buttons_right_edge() {
        let button = CAPSULE_TOP + (CAPSULE - AVATAR) / 2.;
        let (at, height) = account_menu_place(button_at(button), 2, 810.);
        assert_eq!(at, point(px(930. - MENU_WIDTH), px(76.)));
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
