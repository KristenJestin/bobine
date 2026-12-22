//! The search palette, after the design's Ctrl+K window: a field, the results grouped under
//! their headings, the keys it answers to. It fades and slides in over the page, the highlight
//! glides from row to row and the list grows to what it holds.

use std::time::Instant;

use gpui_kit::prelude::*;
use gpui_kit::{
    AnyElement, Context, Div, FontWeight, IntoElement, MouseButton, MouseMoveEvent, Role, Stateful,
    Window, div, point, px, rgba,
};

use super::picture;
use crate::icons::{IconName, icon, with_stars};
use crate::images;
use crate::search::{self, Hit, Line};
use crate::shell::Shell;
use crate::theme;

const WIDTH: f32 = 680.;
/// What the list says in place of results.
const MESSAGE_HEIGHT: f32 = 64.;
/// Room kept under the last row.
const LIST_END: f32 = 8.;
/// How far the palette slides while it fades.
const SLIDE: f32 = 14.;

/// The palette over the page, while it shows or fades out.
/// What the palette says while the server cannot be reached.
const OFFLINE: &str = "Search needs the server.";

pub fn palette(
    shell: &mut Shell,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Option<AnyElement> {
    let now = Instant::now();
    let a11y = window.is_a11y_active();
    let list_max = shell.search_list_height(window);
    let offline = shell.is_offline();
    let state = shell.search.as_mut()?;
    state.fade.set(state.open, now);
    if !state.fade.visible(now) {
        shell.search = None;
        return None;
    }
    let level = state.fade.level(now);
    // Offline, nothing is searched: the server holds what there is to find.
    let lines = if offline {
        Vec::new()
    } else {
        state.palette.lines()
    };
    let selected = state.palette.selected();
    let message = if offline {
        Some(OFFLINE.to_string())
    } else {
        state.palette.message()
    };
    let failure = state.palette.failure();
    let input = state.input.clone();
    let scroll = state.scroll.clone();

    // The highlight and the list's height ease to where the results put them.
    let hits = lines
        .iter()
        .filter(|line| matches!(line, Line::Hit(..)))
        .count();
    let content = search::lines_height(&lines) + LIST_END;
    let body = match (hits, &message) {
        (0, Some(_)) => MESSAGE_HEIGHT,
        (0, None) => 0.,
        _ => content.min(list_max),
    };
    let top = search::row_top(&lines, selected).unwrap_or(0.);
    if !state.had_hits {
        state.highlight.jump(top);
    }
    state.had_hits = hits > 0;
    state.highlight.set(top, now);
    state.body.set(body, now);
    if let Some(offset) = state.scrolling.advance(now) {
        scroll.set_offset(point(px(0.), px(-offset)));
        window.request_animation_frame();
    }
    if state.fade.moving(now) || state.highlight.moving(now) || state.body.moving(now) {
        window.request_animation_frame();
    }
    let (highlight, body_height) = (state.highlight.value(now), state.body.value(now));
    let open = state.open;
    let typed = input.read(cx).text().trim().to_string();
    // With a request server, what the library may not hold can be looked for there.
    let discover = (shell.seerr.client.is_some() && !typed.is_empty()).then(|| {
        let said = format!("Search “{typed}” on Discover");
        theme::eased("palette-discover", theme::Shades::line(), window, cx)
            .debug_selector(|| "palette-discover".into())
            .role(Role::Button)
            .aria_label(said.clone())
            .flex()
            .items_center()
            .gap(px(12.))
            .mx(px(search::LIST_PAD))
            .my(px(6.))
            .px(px(12.))
            .h(px(40.))
            .rounded(px(10.))
            .text_size(px(13.))
            .cursor_pointer()
            .child(icon(IconName::Compass, 16.).text_color(theme::muted()))
            .child(said)
            .when(open, |line| {
                line.on_click(
                    cx.listener(|shell, _, window, cx| shell.search_on_discover(window, cx)),
                )
            })
    });

    // The page is one more line over the results, as Discover is, when what was typed starts it.
    let downloads = crate::shell::offers_downloads(&typed).then(|| {
        theme::eased("palette-downloads", theme::Shades::line(), window, cx)
            .debug_selector(|| "palette-downloads".into())
            .role(Role::Button)
            .aria_label("Downloads")
            .flex()
            .items_center()
            .gap(px(12.))
            .mx(px(search::LIST_PAD))
            .my(px(6.))
            .px(px(12.))
            .h(px(40.))
            .rounded(px(10.))
            .text_size(px(13.))
            .cursor_pointer()
            .child(icon(IconName::Download, 16.).text_color(theme::muted()))
            .child("Downloads")
            .when(open, |line| {
                line.on_click(
                    cx.listener(|shell, _, window, cx| shell.search_on_downloads(window, cx)),
                )
            })
    });

    let list = if hits > 0 {
        let mut rows: Vec<AnyElement> = Vec::new();
        for line in lines {
            rows.push(match line {
                Line::Heading(group) => heading(group.label()).into_any_element(),
                Line::Hit(hit, index) => result(shell, hit, index, (index == selected, a11y), cx),
            });
        }
        Some(
            div()
                .id("palette-list")
                .role(Role::List)
                .aria_label("Results")
                .h_full()
                .overflow_y_scroll()
                .track_scroll(&scroll)
                .child(
                    div()
                        .relative()
                        .px(px(search::LIST_PAD))
                        .pb(px(LIST_END))
                        .child(
                            div()
                                .absolute()
                                .left(px(search::LIST_PAD))
                                .right(px(search::LIST_PAD))
                                .top(px(highlight))
                                .h(px(search::highlight_height()))
                                .rounded(px(10.))
                                .bg(rgba(0x232327ff)),
                        )
                        .children(rows)
                        // After the rows, so it is drawn over them; on the highlight's own glide.
                        .child(
                            div()
                                .absolute()
                                .right(px(search::LIST_PAD + search::HINT_INSET))
                                .top(px(search::hint_top(highlight)))
                                .h(px(search::HINT_HEIGHT))
                                .flex()
                                .items_center()
                                .child(key_cap(search::ENTER_KEY)),
                        ),
                )
                .into_any_element(),
        )
    } else {
        message.map(|message| {
            div()
                .when(offline, |line| {
                    line.debug_selector(|| "palette-offline".into())
                })
                .h_full()
                .flex()
                .items_center()
                .justify_center()
                .text_size(px(13.))
                .text_color(theme::muted())
                .child(message)
                .into_any_element()
        })
    };

    let panel = div()
        .id("palette-panel")
        .role(Role::Dialog)
        .aria_label("Search")
        .w(px(WIDTH))
        .flex()
        .flex_col()
        .rounded(px(16.))
        .border_1()
        .border_color(rgba(0x2a2a30ff))
        .bg(theme::panel())
        .overflow_hidden()
        .shadow_lg()
        .occlude()
        .child(
            div()
                .flex()
                .items_center()
                .gap(px(12.))
                .px(px(20.))
                .h(px(60.))
                .border_b_1()
                .border_color(theme::line())
                .text_color(theme::muted())
                .child(icon(IconName::Search, 18.))
                .child(div().flex_1().text_color(theme::text()).child(input))
                .child(key_cap("Esc")),
        )
        // Above the results, so that it stays put while they come.
        .children(discover.map(|line| div().border_b_1().border_color(theme::line()).child(line)))
        .children(downloads.map(|line| div().border_b_1().border_color(theme::line()).child(line)))
        .child(
            div()
                .h(px(body_height))
                .overflow_hidden()
                .children(list)
                .children(failure.map(|why| {
                    div()
                        .px(px(20.))
                        .py(px(8.))
                        .text_size(px(12.))
                        .text_color(theme::danger())
                        .child(why)
                })),
        )
        .child(
            div()
                .flex()
                .items_center()
                .gap(px(16.))
                .px(px(20.))
                .h(px(44.))
                .border_t_1()
                .border_color(theme::line())
                .text_size(px(11.))
                .text_color(theme::dim())
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap(px(6.))
                        .child(key_icon(IconName::ChevronUp))
                        .child(key_icon(IconName::ChevronDown))
                        .child("select"),
                )
                .child(hint(&["Enter"], "open"))
                .child(hint(&["Esc"], "close")),
        );

    Some(
        div()
            .id("palette")
            .absolute()
            .size_full()
            .top_0()
            .left_0()
            .child(
                // Everything under the palette is out of reach; a click on it closes the palette.
                div()
                    .id("palette-backdrop")
                    .absolute()
                    .size_full()
                    .occlude()
                    .bg(rgba((0x8c as f32 * level) as u32))
                    .when(open, |backdrop| {
                        backdrop.on_mouse_down(
                            MouseButton::Left,
                            cx.listener(|shell, _, window, cx| shell.close_search(window, cx)),
                        )
                    }),
            )
            .child(
                div()
                    .absolute()
                    .size_full()
                    .flex()
                    .items_start()
                    .justify_center()
                    .pt(px(search::PANEL_TOP - SLIDE * (1. - level)))
                    .opacity(level)
                    .child(panel),
            )
            .into_any_element(),
    )
}

fn heading(label: &'static str) -> Stateful<Div> {
    div()
        .id(label)
        .role(Role::Heading)
        .aria_level(2)
        .aria_label(label)
        .h(px(search::HEADING_HEIGHT))
        .flex()
        .items_end()
        .px(px(10.))
        .pb(px(8.))
        .text_size(px(11.))
        .font_weight(FontWeight::SEMIBOLD)
        .text_color(theme::dim())
        .child(label.to_uppercase())
}

/// One result: its image, the title and its line. `(selected, a11y)`: whether the arrows are on
/// it, and whether assistive technology listens (its name is built only then).
fn result(
    shell: &mut Shell,
    hit: Hit,
    index: usize,
    (selected, a11y): (bool, bool),
    cx: &mut Context<Shell>,
) -> AnyElement {
    let (image, round) = match &hit {
        Hit::Film(film) => (film.poster.clone(), false),
        Hit::Series(series) => (series.poster.clone(), false),
        Hit::Person(person) => (person.photo.clone(), true),
    };
    let image = shell.image(
        image.as_ref(),
        if round { images::PHOTO } else { images::POSTER },
        cx,
    );
    let (width, height, radius) = if round {
        (
            search::PERSON_PHOTO,
            search::PERSON_PHOTO,
            search::PERSON_PHOTO / 2.,
        )
    } else {
        (search::POSTER_WIDTH, search::POSTER_HEIGHT, 6.)
    };
    let caption = hit.caption();
    let title = hit.title().to_string();
    let initials = crate::film_page::initials(&title);
    let named = a11y.then(|| (title.clone(), caption.clone()));
    div()
        .id(("palette-result", index))
        .role(Role::ListItem)
        .aria_selected(selected)
        .when_some(named, |line, (name, caption)| {
            line.aria_label(name)
                .when(!caption.is_empty(), |line| line.aria_description(caption))
        })
        .h(px(search::highlight_height()))
        .mb(px(search::ROW_GAP))
        .px(px(10.))
        .flex()
        .items_center()
        .gap(px(16.))
        .cursor_pointer()
        .on_mouse_move(cx.listener(move |shell, _: &MouseMoveEvent, _, cx| {
            shell.search_hover(index, cx);
        }))
        .on_click(cx.listener(move |shell, _, window, cx| {
            shell.open_hit(hit.clone(), window, cx);
        }))
        .child(
            div()
                .relative()
                .flex_none()
                .w(px(width))
                .h(px(height))
                .rounded(px(radius))
                .overflow_hidden()
                .flex()
                .items_center()
                .justify_center()
                .bg(theme::line())
                .text_size(px(13.))
                .font_weight(FontWeight::SEMIBOLD)
                .text_color(theme::muted())
                .when(round, |disc| disc.child(initials))
                .children(picture(image, radius)),
        )
        .child(
            div()
                .flex_1()
                .min_w_0()
                .flex()
                .flex_col()
                .gap(px(2.))
                .child(
                    div()
                        .text_size(px(14.))
                        .font_weight(FontWeight::SEMIBOLD)
                        .truncate()
                        .child(title),
                )
                .when(!caption.is_empty(), |text| {
                    text.child(
                        div()
                            .text_size(px(12.))
                            .text_color(theme::muted())
                            .truncate()
                            .child(with_stars(&caption, 12.)),
                    )
                }),
        )
        // Room for the highlight's "Enter", so a row reads the same selected or not.
        .pr(px(search::hint_room()))
        .into_any_element()
}

/// A key as the design draws it: small, outlined.
fn key_cap(label: &'static str) -> Div {
    key_frame().child(label)
}

fn key_frame() -> Div {
    div()
        .flex_none()
        .px(px(search::KEY_PAD_X))
        .py(px(search::KEY_PAD_Y))
        .rounded(px(4.))
        .border_1()
        .border_color(rgba(0x33333aff))
        .text_size(px(search::KEY_TEXT))
        .text_color(theme::dim())
}

/// A key drawn as an icon.
fn key_icon(name: IconName) -> Div {
    key_frame().flex().items_center().child(icon(name, 10.))
}

fn hint(keys: &[&'static str], what: &'static str) -> Div {
    div()
        .flex()
        .items_center()
        .gap(px(6.))
        .children(keys.iter().map(|key| key_cap(key)))
        .child(what)
}
