//! The watchlist (#339): its tile on the Home, its page, and its button on the pages of films
//! and series. The page holds, at the top, only what is left to watch, in the playlist's order;
//! the titles watched go down under "Watched", greyed, with when they leave and Keep (the
//! design approved on the phone, version B, in the desktop's own look).

use std::rc::Rc;
use std::sync::Arc;
use std::time::{Duration, Instant};

use bobine::provider::{ImageRef, ItemId, Title};
use bobine::requests::MediaKind;
use gpui_kit::prelude::*;
use gpui_kit::{
    AnyElement, Context, Div, ElementId, FontWeight, IntoElement, RenderImage, SharedString,
    Stateful, Toggled, Window, div, px,
};

use super::card::{Offer, Open, Play, Quick};
use super::film_detail::{EDGE, ROW_POSTER};
use super::library::GRID_TOP;
use super::{Corner, Look, Pins, card, card_name, note, picture, row_heading, with_kind};
use crate::grid::MARGIN;
use crate::home_page::{self, PlayTarget};
use crate::icons::{IconName, either, icon};
use crate::images;
use crate::motion;
use crate::poster_actions::Marks;
use crate::shell::Shell;
use crate::theme;
use crate::watchlist::{self, Listed, WatchedTitle};

/// The tile: wider than a card of Continue watching above it (340), so that it reads as a
/// place of its own rather than one more card, yet far from the window's width, which would make
/// it a banner. Its height holds the fan of posters and its margins.
pub const TILE_HEIGHT: f32 = 120.;
const TILE_WIDTH: f32 = 420.;
/// A poster of the fan, and how far each one behind stands to the right.
const FAN_POSTER: f32 = 60.;
const FAN_STEP: f32 = 24.;
/// A watched title's poster, small, on its line.
const SMALL_POSTER: f32 = 48.;

/// The tile under Continue watching: a fan of the next posters to watch, the bookmark, the name
/// and how many titles are left. A click, or Enter with the ring on it, opens the page. The first
/// time it shows in a session, or once a watchlist is chosen, it opens its room eased: the rows
/// under it slide down rather than jump. Back on the Home it is there whole at once. `between`:
/// the room the page keeps between two rows, which the tile takes in as it comes too.
pub(super) fn tile(
    shell: &mut Shell,
    between: f32,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> AnyElement {
    let (count, posters) = match &shell.watchlist_view.shown {
        Some(shown) => (
            shown.to_watch.len(),
            watchlist::fan(shown)
                .into_iter()
                .cloned()
                .collect::<Vec<ImageRef>>(),
        ),
        None => return div().into_any_element(),
    };
    let pictures: Vec<Option<Arc<RenderImage>>> = posters
        .iter()
        .map(|poster| shell.image(Some(poster), images::POSTER, cx))
        .collect();
    let caption = watchlist::to_watch(count);
    let label = card_name(shell.a11y, watchlist::NAME, Some(caption.as_str()));
    let draw = move |layer: Stateful<Div>, _: f32| {
        // The first title in front, the next ones behind it to the right.
        let fan = pictures.iter().enumerate().rev().fold(
            div()
                .relative()
                .flex_none()
                .w(px(FAN_POSTER + 2. * FAN_STEP))
                .h(px(FAN_POSTER * 1.5)),
            |fan, (at, picture_of)| {
                fan.child(
                    div()
                        .absolute()
                        .top_0()
                        .left(px(FAN_STEP * at as f32))
                        .w(px(FAN_POSTER))
                        .h(px(FAN_POSTER * 1.5))
                        .rounded(px(7.))
                        .overflow_hidden()
                        .border_2()
                        .border_color(theme::panel())
                        .bg(theme::background())
                        .children(picture(picture_of.clone(), 7.)),
                )
            },
        );
        div()
            .debug_selector(|| "watchlist-tile".into())
            .relative()
            .w(px(TILE_WIDTH))
            .h(px(TILE_HEIGHT))
            .px(px(16.))
            .flex()
            .items_center()
            .gap(px(18.))
            .rounded(px(theme::RADIUS_LARGE))
            .border_1()
            .border_color(theme::line())
            .bg(theme::panel())
            .child(fan)
            .child(
                div()
                    .flex_1()
                    .min_w_0()
                    .flex()
                    .flex_col()
                    .gap(px(4.))
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap(px(8.))
                            .text_size(px(17.))
                            .font_weight(FontWeight::SEMIBOLD)
                            .child(icon(IconName::Bookmark, 16.).text_color(theme::accent()))
                            .child(watchlist::NAME),
                    )
                    .child(
                        div()
                            .debug_selector(|| "watchlist-tile-count".into())
                            .text_size(px(13.))
                            .text_color(theme::muted())
                            .child(caption.clone()),
                    ),
            )
            .child(icon(IconName::ChevronRight, 18.).text_color(theme::dim()))
            .child(layer)
    };
    let offer = Offer {
        open: Open::Watchlist,
        image: None,
        play: Play::Nothing,
        quick: None,
        draw: Rc::new(draw),
        label,
    };
    let tile = card(shell, ElementId::from("watchlist-tile"), offer, cx);
    let now = Instant::now();
    let came = *shell.watchlist_view.came.get_or_insert(now);
    let t = grown(now.duration_since(came), motion::page());
    if t < 1. {
        window.request_animation_frame();
    }
    div()
        .debug_selector(|| "watchlist-tile-room".into())
        .px(px(EDGE))
        .overflow_hidden()
        .h(px(TILE_HEIGHT * t))
        .mt(px(-between * (1. - t)))
        .opacity(t)
        .child(tile)
        .into_any_element()
}

/// How far the tile has come in, `since` it first showed, eased.
fn grown(since: Duration, over: Duration) -> f32 {
    motion::ease_out(since.as_secs_f32() / over.as_secs_f32().max(f32::EPSILON))
}

/// The page: its name and how many titles are left, their posters, then the titles watched.
pub fn render(shell: &mut Shell, window: &mut Window, cx: &mut Context<Shell>) -> impl IntoElement {
    let now = shell.watchlist_now();
    let view = &shell.watchlist_view;
    let scroll = view.scroll.clone();
    let (to_watch, watched): (Vec<Listed>, Vec<WatchedTitle>) = match &view.shown {
        Some(shown) => (shown.to_watch.clone(), shown.watched.clone()),
        None => (Vec::new(), Vec::new()),
    };
    let status: Option<String> = match (&view.shown, &view.off) {
        (_, Some(off)) => Some(off.clone()),
        (None, None) if !view.read => Some("Loading…".into()),
        (None, None) => {
            Some("No watchlist is chosen. Choose one of your playlists in the settings.".into())
        }
        (Some(_), None) => None,
    };
    let count = view
        .shown
        .as_ref()
        .map(|shown| watchlist::to_watch(shown.to_watch.len()));
    shell.scrolls.push(scroll.clone());
    // Each title to watch in its order, a series by its next episode, as a playlist plays.
    let busy = shell.watchlist_view.busy;
    let play_all = (!to_watch.is_empty()).then(|| {
        theme::primary_button(
            "watchlist-play-all",
            Some(IconName::Play),
            "Play all",
            window,
            cx,
        )
        .when(busy, |button| button.opacity(0.6))
        .on_click(cx.listener(|shell, _, window, cx| shell.play_watchlist(window, cx)))
    });

    let posters: Vec<AnyElement> = to_watch
        .iter()
        .enumerate()
        .map(|(at, listed)| {
            let image = shell.image(listed.poster.as_ref(), images::POSTER, cx);
            let id = ElementId::from(("watchlist-poster", at));
            let offer = poster_offer(&shell.marks, listed, image, &id, shell.a11y);
            card(shell, id, offer, cx).into_any_element()
        })
        .collect();
    let lines: Vec<AnyElement> = watched
        .iter()
        .enumerate()
        .map(|(at, title)| watched_line(shell, at, title, now, cx).into_any_element())
        .collect();
    let watched_part = (!lines.is_empty()).then(|| {
        div()
            .debug_selector(|| "watchlist-watched".into())
            .pt(px(16.))
            .flex()
            .flex_col()
            .gap(px(8.))
            .child(row_heading(watchlist::WATCHED))
            .children(lines)
    });

    div()
        .id("watchlist-page")
        .debug_selector(|| "watchlist-page".into())
        .size_full()
        .overflow_y_scroll()
        .track_scroll(&scroll)
        .flex()
        .flex_col()
        // GPUI sizes what scrolls from the bounds of its children: stretched to the page's
        // height, the column would hide all it holds below the window.
        .items_start()
        .child(
            div()
                .w_full()
                .px(px(MARGIN))
                // Under the back link, as the settings start.
                .pt(px(GRID_TOP + 24.))
                .pb(px(64.))
                .flex()
                .flex_col()
                .gap(px(24.))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .gap(px(14.))
                        .child(
                            div()
                                .flex()
                                .items_baseline()
                                .gap(px(14.))
                                .child(
                                    div()
                                        .debug_selector(|| "watchlist-heading".into())
                                        .text_size(px(28.))
                                        .font_weight(FontWeight::SEMIBOLD)
                                        .child(watchlist::NAME),
                                )
                                .children(count.map(|count| {
                                    div()
                                        .debug_selector(|| "watchlist-count".into())
                                        .text_size(px(14.))
                                        .text_color(theme::dim())
                                        .child(count)
                                })),
                        )
                        .children(play_all),
                )
                .children(status.map(note))
                .child(div().flex().flex_wrap().gap(px(16.)).children(posters))
                .children(watched_part),
        )
        .into_any_element()
}

/// A title to watch: its poster, its name, and its episodes left or its year. A click opens its
/// page, its play button plays it, and its corner holds the buttons of every poster: "Add to
/// playlist" is the way to take it out of the watchlist. A series' episode does not say whether
/// the series is a favorite: its heart starts off. Every title here is in the watchlist: none
/// shows the bookmark.
fn poster_offer(
    marks: &Marks,
    listed: &Listed,
    image: Option<Arc<RenderImage>>,
    name: &ElementId,
    a11y: bool,
) -> Offer {
    let title = watchlist::name(listed);
    let caption = watchlist::caption(listed);
    // Movies and series side by side: each says its kind, a series by its episode too.
    let (open, quick, kind) = match &listed.title {
        Title::Film(film) => (
            Open::Film(film.id.clone()),
            Quick::new(marks, &film.id, false, film.favourite, film.watched),
            MediaKind::Movie,
        ),
        Title::Episode(_) | Title::Series(_) => (
            Open::Series(listed.id.clone(), None),
            Quick::new(marks, &listed.id, true, false, false),
            MediaKind::Tv,
        ),
    };
    let pins = Pins {
        heart: quick.my_list.now,
        bookmark: false,
    };
    let look = Look {
        name: name.clone(),
        image: image.clone(),
        rating: None,
        corner: Corner::Nothing,
        width: ROW_POSTER,
        outlined: false,
        progress: home_page::progress(&listed.title),
        pins,
        kind: Some(kind),
        title: title.clone(),
        caption: caption.clone(),
    };
    Offer {
        open,
        image,
        play: Play::Target(PlayTarget::of(&listed.title)),
        quick: Some(quick),
        draw: Rc::new(move |layer, marks| look.draw(Some(layer), marks)),
        label: pins.said(with_kind(
            Some(kind),
            card_name(a11y, &title, Some(caption.as_str())),
        )),
    }
}

/// A title watched: its poster greyed, its name, when it leaves, and Keep.
fn watched_line(
    shell: &mut Shell,
    at: usize,
    watched: &WatchedTitle,
    now: std::time::SystemTime,
    cx: &mut Context<Shell>,
) -> Div {
    let image = shell.image(watched.listed.poster.as_ref(), images::POSTER, cx);
    let keep = card(
        shell,
        ElementId::from(("watchlist-keep", at)),
        keep_offer(&watched.listed.id, shell.a11y),
        cx,
    );
    div()
        .debug_selector(move || format!("watchlist-watched {at}"))
        .max_w(px(560.))
        .flex()
        .items_center()
        .gap(px(16.))
        .child(
            div()
                .relative()
                .flex_none()
                .w(px(SMALL_POSTER))
                .h(px(SMALL_POSTER * 1.5))
                .rounded(px(6.))
                .overflow_hidden()
                .bg(theme::panel())
                .opacity(0.45)
                .children(picture(image, 6.)),
        )
        .child(
            div()
                .flex_1()
                .min_w_0()
                .flex()
                .flex_col()
                .gap(px(4.))
                .child(
                    div()
                        .text_size(px(14.))
                        .text_color(theme::muted())
                        .truncate()
                        .child(watchlist::name(&watched.listed)),
                )
                .children(watchlist::leaves(watched.leaves, now).map(|leaves| {
                    div()
                        .text_size(px(12.))
                        .text_color(theme::dim())
                        .child(leaves)
                })),
        )
        .child(keep)
}

/// Keep, a card of its own so that the ring reaches it: Enter on it does what a click does.
fn keep_offer(title: &ItemId, a11y: bool) -> Offer {
    let draw = |layer: Stateful<Div>, _: f32| {
        div()
            .relative()
            .flex()
            .items_center()
            .justify_center()
            .h(px(34.))
            .px(px(16.))
            .rounded(px(theme::RADIUS))
            .overflow_hidden()
            .border_1()
            .border_color(theme::line())
            .text_size(px(13.))
            .font_weight(FontWeight::SEMIBOLD)
            .child(watchlist::KEEP)
            .child(layer)
    };
    Offer {
        open: Open::Keep(title.clone()),
        image: None,
        play: Play::Nothing,
        quick: None,
        draw: Rc::new(draw),
        label: a11y.then(|| SharedString::from(watchlist::KEEP)),
    }
}

/// "Watchlist" beside "Favorite" on the page of a film or a series: the bookmark filled and in
/// the accent while the title is in it, an outline out of it; the icon eases like the heart's.
/// A click, or W, puts it in or takes it out at once.
pub(super) fn page_button(
    id: &'static str,
    on: bool,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let level = super::film_detail::eased(format!("{id}-fade"), on, window, cx);
    let glyph = either(
        (IconName::BookmarkOutline, IconName::Bookmark),
        on,
        level,
        theme::BUTTON_ICON,
        id,
    )
    .into_any_element();
    theme::ghost_button_with(id, Some(glyph), watchlist::NAME, window, cx)
        .aria_toggled(Toggled::from(on))
        .when(on, |button| {
            button
                .text_color(theme::accent())
                .border_color(theme::accent())
        })
        .on_click(cx.listener(|shell, _, _, cx| shell.toggle_watchlist(cx)))
}
