//! The Settings screen: one card per section (Playback, Screens, Notifications, Integrations,
//! About), in a narrow column under the bar. A change is made where it is shown and kept at once.

use std::time::Instant;

use gpui_kit::prelude::*;
use gpui_kit::{
    Animation, AnimationExt, Bounds, Context, Div, FontWeight, IntoElement, KeyDownEvent,
    MouseButton, MouseDownEvent, Pixels, Role, Stateful, Toggled, Window, anchored, canvas,
    deferred, div, point, px,
};

use super::library::GRID_TOP;
use super::player::switch;
use crate::chrome::ButtonBounds;
use crate::config::Quality;
use crate::home_layout::{self, Row};
use crate::icons::{IconName, icon};
use crate::menu;
use crate::motion;
use crate::secret_field;
use crate::shell::{HomeControl, HomeRing, Loadable, SettingsMenu, Shell};
use crate::theme;
use crate::watchlist::{self, Delay};
use bobine::provider::ItemId;

/// The widest the column goes: the sections stay readable on a wide window.
const COLUMN: f32 = 680.;
const MENU_WIDTH: f32 = 200.;
/// Under the last section, so that the page stops with room below it.
pub const PAGE_BOTTOM: f32 = 48.;

pub fn render(shell: &mut Shell, window: &mut Window, cx: &mut Context<Shell>) -> impl IntoElement {
    let now = Instant::now();
    let switch_on = {
        let wanted = shell.settings.black_out_other_monitors;
        let fade = &mut shell.blackout_switch;
        fade.set(wanted, now);
        if fade.moving(now) {
            window.request_animation_frame();
        }
        fade.level(now)
    };
    let episodes_on = {
        let wanted = shell.settings.notify_new_episodes;
        let fade = &mut shell.settings_page.episodes_switch;
        fade.set(wanted, now);
        if fade.moving(now) {
            window.request_animation_frame();
        }
        fade.level(now)
    };
    let open = shell.settings_page.menus.open();
    let menu_shown = shell.settings_page.menu_fade.follow(open, now);
    if shell.settings_page.menu_fade.moving(now) {
        window.request_animation_frame();
    }
    let about = shell.about();
    let unavailable = shell.blackout_unavailable();
    let quality = shell.settings.default_quality;
    let (blacked_out, told) = (
        shell.settings.black_out_other_monitors,
        shell.settings.notify_new_episodes,
    );

    let playback = section("settings-playback", IconName::Play, "Playback").child(row(
        "Default quality",
        Some("Where each movie starts. The player's settings change it for that movie."),
        quality_choice(
            shell,
            quality,
            open == Some(SettingsMenu::Quality),
            menu_shown,
            window,
            cx,
        ),
    ));
    let watchlist = watchlist_section(shell, open, menu_shown, window, cx);
    let home = home_section(shell, window, cx);

    let screens = section("settings-screens", IconName::Monitor, "Screens")
        .child(
            theme::eased("settings-blackout", theme::Shades::line(), window, cx)
                .debug_selector(|| "settings-blackout".into())
                .role(Role::Switch)
                .aria_label("Black out other screens")
                .aria_toggled(Toggled::from(blacked_out))
                .cursor_pointer()
                .on_click(cx.listener(|shell, _, window, cx| shell.toggle_blackout(window, cx)))
                .child(row(
                    "Black out other screens",
                    Some("The other monitors turn black while a movie plays fullscreen."),
                    switch(switch_on),
                )),
        )
        .children(unavailable.then(|| {
            div()
                .px(px(12.))
                .pb(px(8.))
                .text_size(px(12.))
                .text_color(theme::dim())
                .child("This compositor cannot cover other screens.")
        }));

    let notifications = section("settings-notifications", IconName::Bell, "Notifications").child(
        theme::eased("settings-new-episodes", theme::Shades::line(), window, cx)
            .debug_selector(|| "settings-new-episodes".into())
            .role(Role::Switch)
            .aria_label("New episodes")
            .aria_toggled(Toggled::from(told))
            .cursor_pointer()
            .on_click(cx.listener(|shell, _, _, cx| shell.toggle_new_episodes(cx)))
            .child(row(
                "New episodes",
                Some("The desktop is told when a series you follow gets a new episode."),
                switch(episodes_on),
            )),
    );

    let seerr_key = shell.seerr.key.clone();
    let fields: Vec<_> = shell
        .settings_page
        .secrets
        .iter()
        .filter(|field| Some(*field) != seerr_key.as_ref())
        .cloned()
        .collect();
    let seerr = seerr_block(shell, window, cx);
    let integrations = section("settings-integrations", IconName::Plug, "Integrations")
        .children(seerr)
        .children(
            (fields.is_empty() && shell.seerr.address.is_none()).then(|| {
                div()
                    .px(px(12.))
                    .py(px(10.))
                    .child(super::note("No integration yet."))
            }),
        )
        .children(
            fields
                .into_iter()
                .map(|field| div().px(px(12.)).py(px(10.)).child(field)),
        );

    let about = about.into_iter().fold(
        section("settings-about", IconName::Info, "About"),
        |card, (label, value)| {
            card.child(row(
                label,
                None,
                div()
                    .text_size(px(14.))
                    .text_color(theme::muted())
                    .child(value),
            ))
        },
    );

    div()
        .debug_selector(|| "settings-page".into())
        .id("settings")
        .size_full()
        .overflow_y_scroll()
        .track_scroll(&shell.settings_page.scroll)
        .flex()
        .justify_center()
        // GPUI sizes what scrolls from the bounds of its children: stretched to the page's
        // height, the column would hide all it holds below the window.
        .items_start()
        .child(
            div()
                .w_full()
                .max_w(px(COLUMN))
                .px(px(24.))
                .pt(px(GRID_TOP + 24.))
                .pb(px(PAGE_BOTTOM))
                .flex()
                .flex_col()
                .gap(px(16.))
                .child(
                    div()
                        .pb(px(8.))
                        .text_size(px(28.))
                        .font_weight(FontWeight::SEMIBOLD)
                        .child("Settings"),
                )
                .child(playback)
                .child(watchlist)
                .child(screens)
                .child(notifications)
                .child(integrations)
                .child(home)
                .child(about),
        )
}

/// Seerr's address, its API key, and the test of the connection, with what it found.
fn seerr_block(shell: &Shell, window: &mut Window, cx: &mut Context<Shell>) -> Option<Div> {
    let address = shell.seerr.address.clone()?;
    let key = shell.seerr.key.clone()?;
    let save = theme::eased("seerr-save", theme::Shades::line(), window, cx)
        .debug_selector(|| "seerr-save".into())
        .px(px(12.))
        .py(px(7.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .text_size(px(13.))
        .cursor_pointer()
        .on_click(cx.listener(|shell, _, _, cx| shell.save_seerr(cx)))
        .child("Save");
    let address_row = div()
        .debug_selector(|| "seerr-address".into())
        .flex()
        .items_center()
        .justify_between()
        .gap(px(16.))
        .px(px(12.))
        .py(px(10.))
        .text_size(px(14.))
        .child("Address")
        .child(div().w(px(secret_field::FIELD)).child(address));
    let test = theme::eased("seerr-test", theme::Shades::line(), window, cx)
        .debug_selector(|| "seerr-test".into())
        .flex()
        .items_center()
        .gap(px(8.))
        .px(px(12.))
        .py(px(7.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .text_size(px(13.))
        .cursor_pointer()
        .on_click(cx.listener(|shell, _, _, cx| shell.test_seerr(cx)))
        .child(icon(IconName::Plug, 14.).text_color(theme::muted()))
        .child("Test");
    // A quiet hint while the form is half filled; the test's word once there is one.
    let hint = (shell.seerr.check.is_none())
        .then_some(shell.seerr.hint)
        .flatten()
        .map(|hint| {
            div()
                .debug_selector(|| "seerr-hint".into())
                .text_size(px(13.))
                .text_color(theme::dim())
                .child(hint)
                .with_animation(
                    gpui_kit::ElementId::Name(format!("seerr-hint-{hint}").into()),
                    Animation::new(motion::quick()).with_easing(motion::ease_out),
                    |line, t| line.opacity(t),
                )
        });
    let (said, failed) = match &shell.seerr.check {
        None if shell.seerr_connecting(cx) && shell.seerr.hint.is_none() => {
            (Some("Connecting…".to_string()), false)
        }
        None => (None, false),
        Some(Loadable::Loading) => (Some("Testing…".to_string()), false),
        Some(Loadable::Ready(line)) => (Some(line.clone()), false),
        Some(Loadable::Failed(why)) => (Some(why.to_string()), true),
    };
    let check = said.map(|said| {
        div()
            .debug_selector(|| "seerr-check".into())
            .text_size(px(13.))
            .text_color(if failed {
                theme::danger()
            } else {
                theme::muted()
            })
            .child(said.clone())
            .with_animation(
                gpui_kit::ElementId::Name(format!("seerr-check-{said}").into()),
                Animation::new(motion::quick()).with_easing(motion::ease_out),
                |line, t| line.opacity(t),
            )
    });
    let owner = shell.seerr.owner_line.clone().map(|line| {
        div()
            .debug_selector(|| "seerr-owner".into())
            .px(px(12.))
            .pb(px(10.))
            .text_size(px(12.))
            .text_color(theme::dim())
            .child(line)
    });
    Some(
        div()
            .flex()
            .flex_col()
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(2.))
                    .px(px(12.))
                    .pt(px(6.))
                    .pb(px(4.))
                    .child(
                        div()
                            .text_size(px(14.))
                            .font_weight(FontWeight::SEMIBOLD)
                            .child("Seerr"),
                    )
                    .child(
                        div()
                            .text_size(px(12.))
                            .text_color(theme::dim())
                            .child("Request movies and series that are not in the library."),
                    ),
            )
            .child(
                // One form: Enter in either field saves both.
                div()
                    .on_key_down(cx.listener(|shell, event: &KeyDownEvent, _, cx| {
                        if event.keystroke.key == "enter" {
                            shell.save_seerr(cx);
                            cx.stop_propagation();
                        }
                    }))
                    .child(address_row)
                    .child(div().px(px(12.)).py(px(10.)).child(key)),
            )
            .child(
                div()
                    .flex()
                    .items_center()
                    .gap(px(10.))
                    .px(px(12.))
                    .py(px(10.))
                    .child(save)
                    .child(test)
                    .child(div().pl(px(4.)).children(check).children(hint)),
            )
            .children(owner),
    )
}

/// A card: its icon and title, then what the caller puts in it.
fn section(id: &'static str, glyph: IconName, title: &'static str) -> Div {
    div()
        .debug_selector(move || id.into())
        .flex()
        .flex_col()
        .p(px(8.))
        .rounded(px(theme::RADIUS_LARGE))
        .border_1()
        .border_color(theme::line())
        .bg(theme::panel())
        .child(
            div()
                .flex()
                .items_center()
                .gap(px(10.))
                .px(px(12.))
                .py(px(8.))
                .text_size(px(14.))
                .font_weight(FontWeight::SEMIBOLD)
                .child(icon(glyph, 16.).text_color(theme::muted()))
                .child(title),
        )
}

/// A line of a card: a label, what it means under it, and the control at the end.
fn row(label: &'static str, hint: Option<&'static str>, control: impl IntoElement) -> Div {
    div()
        .flex()
        .items_center()
        .justify_between()
        .gap(px(24.))
        .px(px(12.))
        .py(px(10.))
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(2.))
                .child(div().text_size(px(14.)).child(label))
                .children(hint.map(|hint| {
                    div()
                        .text_size(px(12.))
                        .text_color(theme::dim())
                        .child(hint)
                })),
        )
        .child(control)
}

/// Edit Home (#375): the Home's rows in their order, each with two arrows to move it and a
/// switch to show it, and Reset, which gives today's Home back. The featured picture is the
/// page's header: it has no arrows. No handle to drag a row: nothing in the window drags yet.
fn home_section(shell: &Shell, window: &mut Window, cx: &mut Context<Shell>) -> Div {
    let slots = shell.home_slots();
    let names = shell.home_library_names();
    let ring = shell.settings_page.home_ring;
    let reset = theme::eased("edit-home-reset", theme::Shades::line(), window, cx)
        .debug_selector(|| "edit-home-reset".into())
        .role(Role::Button)
        .aria_label("Reset")
        .aria_description("Show the Home as it was at first")
        .relative()
        .flex()
        .items_center()
        .gap(px(8.))
        .px(px(12.))
        .py(px(7.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .text_size(px(13.))
        .cursor_pointer()
        .on_click(cx.listener(|shell, _, _, cx| shell.reset_home(cx)))
        .child(icon(IconName::RotateCcw, 14.).text_color(theme::muted()))
        .child("Reset")
        .children((ring == Some(HomeRing::Reset)).then(|| ring_mark("Reset".into())));
    let lines: Vec<_> = (0..slots.len())
        .map(|at| {
            let label = slots[at].row.label(&names);
            let ringed = match ring {
                Some(HomeRing::Row(on, control)) if on == at => Some(control),
                _ => None,
            };
            home_line(&slots, at, label, ringed, window, cx)
        })
        .collect();
    let drawn = shell.settings_page.home_drawn.clone();
    section("settings-home", IconName::List, "Home")
        .relative()
        // Where the section is drawn, for the keyboard to bring it in view.
        .child(
            canvas(move |at, _, _| drawn.set(Some(at)), |_, _, _, _| {})
                .absolute()
                .inset_0(),
        )
        .child(row(
            "Edit Home",
            Some("The rows the Home shows, in their order."),
            reset,
        ))
        .child(
            div()
                .id("edit-home-list")
                .role(Role::List)
                .aria_label("Edit Home")
                .children(lines),
        )
}

/// A row of the Home in Edit Home: its name, its arrows, its switch. The whole line is the
/// switch, as the other switches of the Settings; an arrow moves the row and nothing else.
fn home_line(
    slots: &[home_layout::Slot],
    at: usize,
    label: String,
    ringed: Option<HomeControl>,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement + use<> {
    let shown = slots[at].shown;
    let arrow = |up: bool, window: &mut Window, cx: &mut Context<Shell>| {
        let (name, glyph, control) = if up {
            ("Move up", IconName::ChevronUp, HomeControl::Up)
        } else {
            ("Move down", IconName::ChevronDown, HomeControl::Down)
        };
        let can = home_layout::can_move(slots, at, up);
        let selector = format!("edit-home-{} {label}", if up { "up" } else { "down" });
        theme::eased(
            (if up { "edit-home-up" } else { "edit-home-down" }, at),
            theme::Shades::line(),
            window,
            cx,
        )
        .debug_selector(move || selector)
        .role(Role::Button)
        .aria_label(name)
        .aria_description(label.clone())
        .relative()
        .size(px(28.))
        .flex()
        .items_center()
        .justify_center()
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .when(can, |arrow| arrow.cursor_pointer())
        .when(!can, |arrow| arrow.opacity(0.35))
        // Even a dimmed arrow's click is its own: it never reaches the switch.
        .on_click(cx.listener(move |shell, _, _, cx| {
            cx.stop_propagation();
            shell.move_home_row(at, up, cx);
        }))
        .child(icon(glyph, 14.).text_color(theme::muted()))
        .children((ringed == Some(control)).then(|| ring_mark(name.into())))
    };
    let arrows = if slots[at].row == Row::Featured {
        None
    } else {
        Some(
            div()
                .flex()
                .gap(px(6.))
                .child(arrow(true, window, cx))
                .child(arrow(false, window, cx)),
        )
    };
    let state = if shown { "shown" } else { "hidden" };
    let switch_selector = format!("edit-home-switch {label}: {state}");
    let line_selector = format!("edit-home {label}");
    theme::eased(("edit-home", at), theme::Shades::line(), window, cx)
        .debug_selector(move || line_selector)
        .role(Role::Switch)
        .aria_label(label.clone())
        .aria_toggled(Toggled::from(shown))
        .aria_position_in_set(at + 1)
        .aria_size_of_set(slots.len())
        .rounded(px(theme::RADIUS))
        .cursor_pointer()
        .on_click(cx.listener(move |shell, _, _, cx| shell.toggle_home_row(at, cx)))
        .child(
            div()
                .flex()
                .items_center()
                .justify_between()
                .gap(px(24.))
                .px(px(12.))
                .py(px(10.))
                .child(div().text_size(px(14.)).child(label))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap(px(16.))
                        .children(arrows)
                        .child(
                            div()
                                .debug_selector(move || switch_selector)
                                .relative()
                                .child(switch(if shown { 1. } else { 0. }))
                                .children(
                                    (ringed == Some(HomeControl::Switch))
                                        .then(|| ring_mark("Switch".into())),
                                ),
                        ),
                ),
        )
}

/// The keyboard's ring on a control of Edit Home: the cards' coral line, just outside it.
fn ring_mark(on: String) -> Div {
    div()
        .debug_selector(move || format!("edit-home-ring {on}"))
        .absolute()
        .top(px(-3.))
        .bottom(px(-3.))
        .left(px(-3.))
        .right(px(-3.))
        .rounded(px(theme::RADIUS))
        .border_2()
        .border_color(theme::brand())
}

/// The button showing the quality in force, which opens the menu of the others under it.
fn quality_choice(
    shell: &Shell,
    quality: Quality,
    open: bool,
    shown: Option<(SettingsMenu, f32)>,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let drawn = shell.settings_page.quality_button.clone();
    let button = theme::eased("settings-quality", theme::Shades::line(), window, cx)
        .debug_selector(|| "settings-quality".into())
        .role(Role::ComboBox)
        .aria_label("Default quality")
        .aria_expanded(open)
        .when(window.is_a11y_active(), |button| {
            button.aria_value(quality.label())
        })
        .flex()
        .items_center()
        .gap(px(10.))
        .px(px(12.))
        .py(px(8.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .text_size(px(13.))
        .cursor_pointer()
        .on_click(cx.listener(|shell, _, _, cx| shell.toggle_quality_menu(cx)))
        .child(quality.label())
        .child(icon(IconName::ChevronDown, 14.).text_color(theme::muted()));
    let under = (drawn.get()).zip(shown.filter(|(menu, _)| *menu == SettingsMenu::Quality));
    div()
        .relative()
        .child(button)
        // Where the button is drawn, for its menu.
        .child(
            canvas(move |at, _, _| drawn.set(Some(at)), |_, _, _, _| {})
                .absolute()
                .inset_0(),
        )
        .children(
            under
                .map(|(button, (_, shown))| quality_menu(button, shown, open, quality, window, cx)),
        )
}

/// The choices, over the page, `shown` of the way in. Only an open menu answers the mouse.
fn quality_menu(
    button: Bounds<Pixels>,
    shown: f32,
    open: bool,
    current: Quality,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let (at, height) = menu::place(
        button,
        menu::height(Quality::CHOICES.len()),
        f32::from(window.viewport_size().height),
    );
    // It comes into place from a little nearer its button.
    let toward_button = if at.y > button.top() { -8. } else { 8. };
    let at = point(
        button.right() - px(MENU_WIDTH),
        at.y + px(toward_button * (1. - shown)),
    );
    let lines: Vec<Stateful<Div>> = Quality::CHOICES
        .into_iter()
        .map(|choice| {
            let kept = String::from(choice);
            let label = choice.label();
            theme::eased(format!("quality-{kept}"), theme::Shades::line(), window, cx)
                .debug_selector(move || format!("quality-{kept}"))
                .role(Role::MenuItem)
                .aria_label(label.clone())
                .flex()
                .items_center()
                .justify_between()
                .flex_none()
                .h(px(menu::LINE))
                .px(px(12.))
                .rounded(px(7.))
                .text_size(px(13.))
                .cursor_pointer()
                .when(open, |line| {
                    line.on_click(cx.listener(move |shell, _, _, cx| shell.set_quality(choice, cx)))
                })
                .child(label)
                .children((choice == current).then(|| icon(IconName::Check, 14.)))
        })
        .collect();
    deferred(
        anchored()
            .position(at)
            .snap_to_window_with_margin(px(menu::MARGIN))
            .child(
                div()
                    .debug_selector(|| "quality-menu".into())
                    .id("quality-menu")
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
                                shell.pressed_outside_quality_menu(event.position, cx);
                            },
                        ))
                    })
                    .children(lines),
            ),
    )
}

/// What a line of a menu of the watchlist sets.
#[derive(Clone)]
enum Picked {
    Playlist(Option<ItemId>),
    Delay(Delay),
}

/// A line of a menu of the watchlist: what it says, whether it is the one in force, what it sets.
struct Line {
    selector: String,
    label: String,
    current: bool,
    picked: Picked,
}

/// The Watchlist section (#339): the playlist chosen, or none, and once one is, how long a
/// watched title stays in it. Both are kept on the server, for the phone too.
fn watchlist_section(
    shell: &Shell,
    open: Option<SettingsMenu>,
    shown: Option<(SettingsMenu, f32)>,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Div {
    let card = section("settings-watchlist", IconName::Bookmark, watchlist::NAME);
    let said = |why: &'static str| div().px(px(12.)).py(px(10.)).child(super::note(why));
    let read = match &shell.settings_page.watchlist {
        Some(Loadable::Ready(read)) => read.clone(),
        Some(Loadable::Failed(why)) => return card.child(said(why)),
        _ if shell.is_offline() => return card.child(said("This needs the server.")),
        _ => return card.child(said("Loading…")),
    };
    let chosen = read.choice.as_ref().map(|choice| choice.playlist.clone());
    let choices = watchlist::choices(&read.playlists);
    let name = (choices.iter())
        .find(|(id, _)| *id == chosen)
        .map_or_else(|| watchlist::NONE.to_string(), |(_, name)| name.clone());
    let lines = choices
        .into_iter()
        .map(|(id, label)| Line {
            selector: format!("watchlist-choice {label}"),
            current: id == chosen,
            label,
            picked: Picked::Playlist(id),
        })
        .collect();
    let card = card.child(row(
        watchlist::NAME,
        Some("One of your playlists, shown as what you want to watch."),
        choice(
            Choosing {
                drawn: shell.settings_page.watchlist_button.clone(),
                menu: SettingsMenu::Watchlist,
                id: "settings-watchlist-playlist",
                name: watchlist::NAME,
                value: name,
                lines,
            },
            open,
            shown,
            window,
            cx,
        ),
    ));
    let Some(chosen) = read.choice else {
        return card;
    };
    let lines = Delay::ALL
        .into_iter()
        .map(|delay| Line {
            selector: format!("watchlist-delay {}", delay.label()),
            label: delay.label().into(),
            current: delay == chosen.delay,
            picked: Picked::Delay(delay),
        })
        .collect();
    card.child(row(
        watchlist::DELAY,
        Some("They leave the playlist on the server too."),
        choice(
            Choosing {
                drawn: shell.settings_page.delay_button.clone(),
                menu: SettingsMenu::Delay,
                id: "settings-watchlist-delay",
                name: watchlist::DELAY,
                value: chosen.delay.label().into(),
                lines,
            },
            open,
            shown,
            window,
            cx,
        ),
    ))
}

/// A button of the watchlist's section and its menu.
struct Choosing {
    /// Where the button was drawn, for its menu.
    drawn: ButtonBounds,
    menu: SettingsMenu,
    id: &'static str,
    name: &'static str,
    /// What is chosen now.
    value: String,
    lines: Vec<Line>,
}

/// The button showing what is chosen, which opens the menu of the choices under it.
fn choice(
    choosing: Choosing,
    open: Option<SettingsMenu>,
    shown: Option<(SettingsMenu, f32)>,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let Choosing {
        drawn,
        menu,
        id,
        name,
        value,
        lines,
    } = choosing;
    let is_open = open == Some(menu);
    let a11y = window.is_a11y_active();
    let button = theme::eased(id, theme::Shades::line(), window, cx)
        .debug_selector(move || id.to_string())
        .role(Role::ComboBox)
        .aria_label(name)
        .aria_expanded(is_open)
        .when(a11y, |button| button.aria_value(value.clone()))
        .flex()
        .items_center()
        .gap(px(10.))
        .px(px(12.))
        .py(px(8.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .text_size(px(13.))
        .cursor_pointer()
        .on_click(cx.listener(move |shell, _, _, cx| shell.toggle_settings_menu(menu, cx)))
        .child(div().max_w(px(220.)).truncate().child(value))
        .child(icon(IconName::ChevronDown, 14.).text_color(theme::muted()));
    let under = (drawn.get()).zip(shown.filter(|(shown, _)| *shown == menu));
    div()
        .relative()
        .child(button)
        // Where the button is drawn, for its menu.
        .child(
            canvas(move |at, _, _| drawn.set(Some(at)), |_, _, _, _| {})
                .absolute()
                .inset_0(),
        )
        .children(
            under
                .map(|(button, (_, shown))| choice_menu(button, shown, is_open, lines, window, cx)),
        )
}

/// The choices of a menu of the watchlist, over the page, `shown` of the way in. Only an open
/// menu answers the mouse.
fn choice_menu(
    button: Bounds<Pixels>,
    shown: f32,
    open: bool,
    lines: Vec<Line>,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> impl IntoElement {
    let (at, height) = menu::place(
        button,
        menu::height(lines.len()),
        f32::from(window.viewport_size().height),
    );
    // It comes into place from a little nearer its button.
    let toward_button = if at.y > button.top() { -8. } else { 8. };
    let at = point(
        button.right() - px(MENU_WIDTH),
        at.y + px(toward_button * (1. - shown)),
    );
    let rows: Vec<Stateful<Div>> = lines
        .into_iter()
        .enumerate()
        .map(|(index, line)| {
            let Line {
                selector,
                label,
                current,
                picked,
            } = line;
            theme::eased(
                ("watchlist-menu-line", index),
                theme::Shades::line(),
                window,
                cx,
            )
            .debug_selector(move || selector.clone())
            .role(Role::MenuItem)
            .aria_label(label.clone())
            .flex()
            .items_center()
            .justify_between()
            .flex_none()
            .h(px(menu::LINE))
            .px(px(12.))
            .rounded(px(7.))
            .text_size(px(13.))
            .cursor_pointer()
            .when(open, |row| {
                row.on_click(cx.listener(move |shell, _, _, cx| match picked.clone() {
                    Picked::Playlist(playlist) => shell.choose_watchlist(playlist, cx),
                    Picked::Delay(delay) => shell.choose_watchlist_delay(delay, cx),
                }))
            })
            .child(div().truncate().child(label))
            .children(current.then(|| icon(IconName::Check, 14.)))
        })
        .collect();
    deferred(
        anchored()
            .position(at)
            .snap_to_window_with_margin(px(menu::MARGIN))
            .child(
                div()
                    .debug_selector(|| "watchlist-menu".into())
                    .id("watchlist-menu")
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
                                shell.pressed_outside_quality_menu(event.position, cx);
                            },
                        ))
                    })
                    .children(rows),
            ),
    )
}
