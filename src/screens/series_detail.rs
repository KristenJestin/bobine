//! A series' page: the film page's hero, whose button plays the next episode; the seasons in
//! tabs and the episodes of the one chosen (still, number and title, runtime, synopsis, watched
//! or how far); below, the cast and similar series. The page scrolls; over it, after an episode
//! ended, the "Next episode" card counts down.

use std::cell::{Cell, RefCell};
use std::rc::Rc;
use std::time::Instant;

use bobine::provider::{Episode, ItemId, Season, SeriesDetail};
use bobine::requests::MediaKind;
use bobine_core::upcoming::Day;
use gpui_kit::prelude::*;
use gpui_kit::{
    Animation, AnimationExt, AnyElement, Bounds, Context, Div, FontWeight, IntoElement, Pixels,
    Role, ScrollHandle, SharedString, Stateful, Toggled, Window, canvas, div, point, px, rgb, rgba,
};

use super::card::{Offer, Open, Play};
use super::film_detail::{
    EDGE, MenuState, ROW_POSTER, SERIES_TRAILER, TEXT_WIDTH, cast_row, chips_row, facts_line,
    heading, hero_frame, hero_shape, hero_text_under, list_button, row, trailer_button,
};
use super::{
    CONTENT_WIDTH, card, centered, note, picture, progress_bar, row_heading, series_poster, shapes,
};
use crate::film_page::{self, Choices};
use crate::icons::{IconName, icon};
use crate::images;
use crate::motion;
use crate::navigation::NavEntry;
use crate::playlists;
use crate::reel::{self, Pose};
use crate::series_page::{self, Next, ToCome};
use crate::shell::{Loadable, SeriesPage, Shell};
use crate::theme;
use crate::trailer;

/// How far under the top of the window an episode a notification opened lands: clear of the bar.
const IN_VIEW_TOP: f32 = 96.;

pub(super) const STILL_WIDTH: f32 = 190.;
const STILL_HEIGHT: f32 = 107.;
const CARD_WIDTH: f32 = 360.;
/// The width of an episode to come's number and title: the days make a column beside it, near
/// the text rather than at the far right of a wide window.
const TO_COME_WIDTH: f32 = 320.;

pub fn render(shell: &mut Shell, window: &mut Window, cx: &mut Context<Shell>) -> impl IntoElement {
    let today = series_page::today((shell.clock)());
    let Some(page) = shell.series_pages.last_mut() else {
        return centered().into_any_element();
    };
    let detail = match &page.detail {
        Loadable::Ready(detail) if !shell.shapes.held() => detail.clone(),
        Loadable::Failed(why) => return centered().child(note(*why)).into_any_element(),
        _ => return shape(shell, window, cx).into_any_element(),
    };
    let now = Instant::now();
    let open = page.menus.open();
    let menu = MenuState {
        open,
        drawn: page.menu_fade.follow(open, now),
    };
    if page.menu_fade.moving(now) {
        window.request_animation_frame();
    }
    let shown = Shown::of(page, today);
    let drawn = page.upcoming_drawn.clone();
    let scroll = page.scroll.clone();
    let [cast_scroll, similar_scroll, missing_scroll] = page.rows.clone();
    shell
        .scrolls
        .extend([scroll.clone(), similar_scroll.clone()]);
    let height = f32::from(window.viewport_size().height);

    let hero = hero(shell, &detail, &shown, menu, height, window, cx);
    let upcoming = upcoming_part(&shown.to_come, drawn, scroll.clone(), window);
    let seasons = seasons(shell, &shown, upcoming, window, cx);
    let mut rows: Vec<AnyElement> = Vec::new();
    if !detail.cast.is_empty() {
        rows.push(cast_row(shell, &detail.cast, &cast_scroll, window, cx).into_any_element());
    }
    if !detail.similar.is_empty() {
        let cards: Vec<Stateful<Div>> = detail
            .similar
            .iter()
            .enumerate()
            .map(|(index, series)| {
                series_poster(shell, series, ROW_POSTER, ("similar-series", index), cx)
            })
            .collect();
        rows.push(row("Similar series", None, cards, &similar_scroll).into_any_element());
    }
    let missing = shell.similar_not_in_library(MediaKind::Tv, detail.tmdb);
    rows.extend(super::discover::similar_row(
        shell,
        &missing,
        &missing_scroll,
        cx,
    ));

    // Scrolled by hand, like the film page: the page up and down, a row sideways.
    div()
        .id("series-page")
        .size_full()
        .overflow_hidden()
        .track_scroll(&scroll)
        .on_scroll_wheel(
            cx.listener(|shell, event, window, cx| shell.scroll_series_page(event, window, cx)),
        )
        .child(hero)
        .child(seasons)
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(40.))
                .pt(px(48.))
                .pb(px(64.))
                .children(rows),
        )
        .into_any_element()
}

/// How tall a series' header is in a window of this height.
pub(super) fn hero_height(window_height: f32) -> f32 {
    (window_height * 0.62).clamp(440., 680.)
}

/// The page's shape while the series is on its way: its header, the seasons' tabs and a few
/// episodes, where `seasons` and `episode_row` put them.
fn shape(shell: &mut Shell, window: &Window, cx: &Context<Shell>) -> impl IntoElement {
    let level = shell.shapes.wait(cx.background_executor().now());
    let height = f32::from(window.viewport_size().height);
    let episode = || {
        div()
            .flex()
            .items_center()
            .gap(px(18.))
            .p(px(10.))
            .child(
                shapes::block(STILL_WIDTH, STILL_HEIGHT, theme::RADIUS)
                    .debug_selector(|| "shape-still".into()),
            )
            .child(
                div()
                    .flex_1()
                    .flex()
                    .flex_col()
                    .gap(px(6.))
                    .child(shapes::text_line(220., 14., 20.))
                    .child(shapes::text_line(TEXT_WIDTH, 13., 19.))
                    .child(shapes::text_line(TEXT_WIDTH * 0.6, 13., 19.)),
            )
    };
    shapes::frame(level)
        .overflow_hidden()
        .child(hero_shape(hero_height(height), 3))
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(18.))
                .px(px(EDGE))
                .pt(px(8.))
                .max_w(px(CONTENT_WIDTH + 2. * EDGE))
                .child(shapes::heading())
                .child(
                    div()
                        .flex()
                        .gap(px(6.))
                        .children((0..3).map(|_| shapes::block(96., 32., 16.))),
                )
                .child(
                    div()
                        .flex()
                        .flex_col()
                        .gap(px(6.))
                        .children((0..3).map(|_| episode())),
                ),
        )
}

/// What the page shows, read once per frame.
struct Shown {
    seasons: Vec<Season>,
    season: usize,
    episodes: Option<Result<Vec<Episode>, &'static str>>,
    next: Option<Episode>,
    choices: Option<Choices>,
    chips: [super::film_detail::ChipBounds; 3],
    error: Option<&'static str>,
    busy: bool,
    favourite: bool,
    to_come: Vec<ToCome>,
}

impl Shown {
    fn of(page: &SeriesPage, today: Day) -> Self {
        Self {
            seasons: page.seasons.clone(),
            season: page.season,
            episodes: page.shown_episodes().and_then(|episodes| match episodes {
                Loadable::Ready(episodes) => Some(Ok(episodes.clone())),
                Loadable::Failed(why) => Some(Err(*why)),
                Loadable::Loading => None,
            }),
            next: page.next.clone(),
            choices: page.choices.clone(),
            chips: page.chips.clone(),
            error: page.error,
            busy: page.waiting(),
            favourite: page.favourite.on(),
            to_come: series_page::to_come(&page.upcoming, &page.seasons, page.season, today),
        }
    }
}

fn hero(
    shell: &mut Shell,
    detail: &SeriesDetail,
    shown: &Shown,
    menu: MenuState,
    window_height: f32,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Div {
    let series = &detail.series;
    let backdrop = shell.image(series.backdrop.as_ref(), images::BACKDROP, cx);
    let height = hero_height(window_height);
    let play = shown.next.clone().map(|next| {
        let label = series_page::play_label(&next);
        theme::primary_button("series-play", Some(IconName::Play), label, window, cx)
            .when(shown.busy, |button| button.opacity(0.6))
            .on_click(cx.listener(move |shell, _, window, cx| {
                shell.clicked_on(crate::curtain::PAGE);
                shell.play_episode(next.clone(), window, cx)
            }))
    });
    let started = shown.next.as_ref().and_then(|next| {
        let fraction = film_page::progress(&next.item)?;
        Some(
            div()
                .flex()
                .items_center()
                .gap(px(12.))
                .child(progress_bar(fraction, 300.))
                .children(film_page::time_left(&next.item).map(|left| {
                    div()
                        .text_size(px(12.))
                        .text_color(theme::muted())
                        .child(left)
                })),
        )
    });
    let chips = shown
        .next
        .as_ref()
        .zip(shown.choices.as_ref())
        .map(|(next, choices)| chips_row(&next.versions, choices, menu, &shown.chips, window, cx));
    let title = heading(shell, &series.title, detail.logo.as_ref(), window, cx);
    // Only while a watchlist is chosen.
    let watchlist = (shell.series_pages.last().and_then(|page| page.watchlist))
        .map(|toggle| super::watchlist::page_button("series-watchlist", toggle.on(), window, cx));
    // The way into the player grows from it.
    let mark = crate::curtain::mark(
        &shell.pictures,
        crate::curtain::PAGE.into(),
        &series.id,
        backdrop.clone(),
    );
    hero_frame(backdrop, height).child(mark).child(
        hero_text_under(title)
            .child(facts_line(
                series_page::meta(detail, shown.seasons.len()),
                NavEntry::Series,
                shell.font(),
                window,
                cx,
            ))
            .children(detail.overview.clone().map(|overview| {
                div()
                    .text_size(px(15.))
                    .line_height(px(23.))
                    .line_clamp(3)
                    .text_color(rgba(0xf4f4f5d9))
                    .child(overview)
            }))
            .child(
                div()
                    .pt(px(6.))
                    .flex()
                    .gap(px(10.))
                    .children(play)
                    .children(
                        trailer::choose(&detail.trailers, shell.ytdlp)
                            .map(|_| trailer_button(SERIES_TRAILER, window, cx)),
                    )
                    .when(!shell.is_offline(), |row| {
                        row.child(list_button(
                            "series-list",
                            shown.favourite,
                            false,
                            window,
                            cx,
                        ))
                        .children(watchlist)
                    })
                    .child(super::playlist::playlist_button(
                        "series-playlist",
                        series.id.clone(),
                        true,
                        series.watched == Some(true),
                        false,
                        window,
                        cx,
                    )),
            )
            .children(started)
            .children(shown.error.map(|why| {
                div()
                    .text_size(px(13.))
                    .text_color(theme::danger())
                    .child(why)
            }))
            .children(chips),
    )
}

/// The tabs of the seasons, the season's check, its episodes, and those to come.
fn seasons(
    shell: &mut Shell,
    shown: &Shown,
    upcoming: Div,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Div {
    let tabs = shown
        .seasons
        .iter()
        .enumerate()
        .map(|(index, season)| {
            let selected = index == shown.season;
            let label = series_page::season_label(season);
            theme::eased(("season-tab", index), theme::Shades::line(), window, cx)
                .role(Role::Tab)
                .aria_label(label.clone())
                .aria_selected(selected)
                .relative()
                .flex()
                .items_center()
                .gap(px(6.))
                .px(px(14.))
                .py(px(7.))
                .rounded_full()
                .border_1()
                .border_color(theme::line())
                .text_size(px(13.))
                .font_weight(FontWeight::SEMIBOLD)
                .cursor_pointer()
                .on_click(cx.listener(move |shell, _, _, cx| shell.select_season(index, cx)))
                // The tab chosen turns white, eased in.
                .when(selected, |tab| {
                    tab.text_color(rgb(0x000000)).child(
                        div()
                            .id(("season-tab-on", index))
                            .absolute()
                            .inset_0()
                            .rounded_full()
                            .bg(theme::text())
                            .with_animation(
                                ("season-tab-on", index),
                                Animation::new(motion::quick()).with_easing(motion::ease_out),
                                |layer, t| layer.opacity(t),
                            ),
                    )
                })
                .child(div().relative().child(label))
                .when(season.unwatched == 0, |tab| {
                    tab.child(div().relative().child(icon(IconName::Check, 13.)))
                })
        })
        .collect::<Vec<_>>();
    let season = shown.seasons.get(shown.season);
    let all_watched = season.is_some_and(|s| s.unwatched == 0);
    // Offline, marking needs the server: the button goes.
    let season_check = season.filter(|_| !shell.is_offline()).map(|_| {
        let label = if all_watched {
            "Season watched"
        } else {
            "Mark season as watched"
        };
        theme::ghost_button("season-watched", Some(IconName::Check), label, window, cx)
            .px(px(14.))
            .py(px(7.))
            .text_size(px(13.))
            .when(all_watched, |button| {
                button
                    .text_color(theme::accent())
                    .border_color(theme::accent())
            })
            .when(shown.busy, |button| button.opacity(0.6))
            .on_click(cx.listener(|shell, _, _, cx| shell.toggle_season_watched(cx)))
    });
    // Offered while one of the season's episodes can be downloaded.
    let offered = shell.downloads.store.is_some()
        && matches!(&shown.episodes, Some(Ok(episodes)) if episodes.iter().any(|e| e.downloadable));
    let season_download = offered.then(|| {
        theme::ghost_button(
            "season-download",
            Some(IconName::Download),
            "Download season",
            window,
            cx,
        )
        .debug_selector(|| "season-download".into())
        .px(px(14.))
        .py(px(7.))
        .text_size(px(13.))
        .on_click(cx.listener(|shell, _, _, cx| shell.download_season(cx)))
        .with_animation(
            "season-download-in",
            Animation::new(motion::quick()).with_easing(motion::ease_out),
            |button, t| button.opacity(t),
        )
    });
    let refused = shell
        .series_pages
        .last()
        .map(|page| page.id.clone())
        .and_then(|id| super::film_detail::refusal(shell, &id));

    let list: AnyElement = match &shown.episodes {
        None => note("Loading…").into_any_element(),
        Some(Err(why)) => note(*why).into_any_element(),
        Some(Ok(episodes)) if episodes.is_empty() => {
            note("No episodes in this season.").into_any_element()
        }
        Some(Ok(episodes)) => {
            let next = shown.next.as_ref().map(|e| e.item.id.clone());
            let rows: Vec<Stateful<Div>> = episodes
                .iter()
                .enumerate()
                .map(|(index, episode)| {
                    let is_next = next.as_ref() == Some(&episode.item.id);
                    episode_row(shell, episode, index, is_next, window, cx)
                })
                .collect();
            // A season's episodes come in from a little lower, and fade in.
            div()
                .id(("episodes", shown.season))
                .role(Role::List)
                .aria_label("Episodes")
                .flex()
                .flex_col()
                .gap(px(6.))
                .children(rows)
                .with_animation(
                    ("episodes", shown.season),
                    Animation::new(motion::page()).with_easing(motion::ease_out),
                    |list, t| list.opacity(t).mt(px(12. * (1. - t))),
                )
                .into_any_element()
        }
    };

    div()
        .flex()
        .flex_col()
        .gap(px(18.))
        .px(px(EDGE))
        .pt(px(8.))
        .max_w(px(CONTENT_WIDTH + 2. * EDGE))
        .child(row_heading("Episodes"))
        .child(
            div()
                .flex()
                .items_center()
                .justify_between()
                .gap(px(12.))
                .child(
                    div()
                        .id("season-tabs")
                        .role(Role::TabList)
                        .aria_label("Seasons")
                        .flex()
                        .flex_wrap()
                        .gap(px(6.))
                        .children(tabs),
                )
                .child(
                    div()
                        .flex()
                        .gap(px(8.))
                        .children(season_download)
                        .children(season_check),
                ),
        )
        .children(refused)
        // Under the episodes, with no gap of its own while it is empty: nothing above it moves
        // when it comes.
        .child(div().flex().flex_col().child(list).child(upcoming))
}

/// "Upcoming", under the season's episodes: one line each, what airs in the dim ink and its day
/// in the text's, quieter than the episodes that play. Nothing to press and no card: the ring of
/// the keyboard passes over it. Drawn empty while nothing is known, so that what is under it
/// keeps its place when it comes.
fn upcoming_part(
    lines: &[ToCome],
    drawn: Rc<Cell<Option<Bounds<Pixels>>>>,
    scroll: ScrollHandle,
    window: &Window,
) -> Div {
    let a11y = window.is_a11y_active();
    let rows: Vec<Stateful<Div>> = lines
        .iter()
        .enumerate()
        .map(|(index, line)| {
            div()
                .id(("upcoming-line", index))
                .role(Role::ListItem)
                .when(a11y, |row| row.aria_label(line.said.clone()))
                .debug_selector(move || format!("upcoming {index}"))
                .flex()
                .items_baseline()
                .gap(px(16.))
                .text_size(px(13.))
                .child(
                    div()
                        .flex_none()
                        .w(px(TO_COME_WIDTH))
                        .truncate()
                        .text_color(theme::dim())
                        .child(line.what.clone()),
                )
                .child(
                    div()
                        .debug_selector(move || format!("upcoming-day {index}"))
                        .text_color(theme::text())
                        .child(line.when.clone()),
                )
        })
        .collect();
    div()
        .relative()
        .child(
            canvas(
                move |at, window, _| keep_place(at, &scroll, &drawn, window),
                |_, _, _, _| {},
            )
            .absolute()
            .inset_0(),
        )
        .when(!rows.is_empty(), |part| {
            part.debug_selector(|| "upcoming".into())
                .flex()
                .flex_col()
                .gap(px(10.))
                .pt(px(28.))
                .px(px(10.))
                .child(
                    div()
                        .text_size(px(14.))
                        .font_weight(FontWeight::SEMIBOLD)
                        .text_color(theme::muted())
                        .child("Upcoming"),
                )
                .child(
                    div()
                        .id("upcoming")
                        .role(Role::List)
                        .aria_label("Upcoming")
                        .flex()
                        .flex_col()
                        .gap(px(6.))
                        .children(rows),
                )
        })
}

/// When the part "Upcoming" changes height above the view (its answer comes after the page, and
/// the viewer may have scrolled past it), the page moves by as much: what is under it stays
/// where the viewer was reading it.
fn keep_place(
    at: Bounds<Pixels>,
    scroll: &ScrollHandle,
    drawn: &Cell<Option<Bounds<Pixels>>>,
    window: &mut Window,
) {
    let Some(before) = drawn.replace(Some(at)) else {
        return;
    };
    let grown = at.size.height - before.size.height;
    if grown == px(0.) || at.top() >= scroll.bounds().top() {
        return;
    }
    let (offset, max) = (scroll.offset(), scroll.max_offset());
    scroll.set_offset(point(offset.x, (offset.y - grown).clamp(-max.y, px(0.))));
    // This frame is laid out already: the next one shows the page in place.
    window.request_animation_frame();
}

/// An episode: its still (a check when watched, a bar when started), its number, title,
/// runtime and synopsis, and its own watched check. A click plays it from where it stopped.
fn episode_row(
    shell: &mut Shell,
    episode: &Episode,
    index: usize,
    is_next: bool,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let still = shell.image(episode.item.poster.as_ref(), images::CARD, cx);
    let item = &episode.item;
    // The episode a notification opened the page for: the page scrolls to it once it is laid out.
    let in_view = shell
        .series_pages
        .last()
        .filter(|page| page.in_view.borrow().as_ref().map(|(id, _)| id) == Some(&item.id))
        .map(|page| (page.in_view.clone(), page.scroll.clone()));
    let title = match episode.number {
        Some(number) => format!("{number} · {}", item.title),
        None => item.title.clone(),
    };
    // The line's name and state for assistive technology, built only while it listens.
    let named = window.is_a11y_active().then(|| {
        let state = if item.watched { ", watched" } else { "" };
        (
            title.clone(),
            format!("{}{state}", series_page::duration_line(episode)),
        )
    });
    let played = episode.clone();
    let marked = episode.clone();
    // The pointer over the picture brings the veil and the play button of the cards; the click
    // anywhere on the row, the picture included, plays.
    let progress = film_page::progress(item);
    let image = still.clone();
    let draw = move |layer: Stateful<Div>, _: f32| {
        div()
            .relative()
            .flex_none()
            .w(px(STILL_WIDTH))
            .h(px(STILL_HEIGHT))
            .rounded(px(theme::RADIUS))
            .overflow_hidden()
            .bg(theme::panel())
            .children(picture(still.clone(), theme::RADIUS))
            .children(progress.map(|fraction| {
                div()
                    .absolute()
                    .left(px(8.))
                    .bottom(px(8.))
                    .child(progress_bar(fraction, STILL_WIDTH - 16.))
            }))
            .child(layer)
    };
    let offer = Offer {
        open: Open::Row(item.id.clone()),
        image,
        play: Play::Episode(Box::new(episode.clone())),
        quick: None,
        draw: Rc::new(draw),
        label: None,
    };
    let still = card(shell, ("episode-still", index).into(), offer, cx);
    let shades = theme::Shades {
        rest: if is_next {
            rgb(0x16161a)
        } else {
            rgba(0x16161a00)
        },
        hover: theme::line(),
        press: rgb(0x2e2e33),
    };
    let check = theme::eased(
        ("episode-watched", index),
        theme::Shades::veil(),
        window,
        cx,
    )
    .flex_none()
    .size(px(30.))
    .rounded_full()
    .flex()
    .items_center()
    .justify_center()
    .border_1()
    .cursor_pointer()
    .map(|check| {
        if item.watched {
            check
                .bg(theme::brand())
                .border_color(theme::brand())
                .text_color(theme::on_brand())
        } else {
            check.border_color(rgb(0x3a3a40)).text_color(theme::dim())
        }
    })
    .child(icon(IconName::Check, 14.))
    .role(Role::Button)
    .aria_label("Watched")
    .aria_toggled(Toggled::from(item.watched))
    .debug_selector(move || format!("episode-watched {index}"))
    .on_click(cx.listener(move |shell, _, _, cx| {
        // The check is not the row: it marks, it does not play.
        cx.stop_propagation();
        shell.toggle_episode_watched(marked.clone(), cx);
    }));
    let download = (episode.downloadable && shell.downloads.store.is_some()).then(|| {
        let label = super::downloads::button_label(shell.downloads.of(&item.id));
        episode_download(index, label, episode.clone(), window, cx)
    });
    theme::eased(("episode", index), shades, window, cx)
        .role(Role::ListItem)
        .when_some(named, |line, (name, state)| {
            line.aria_label(name).aria_description(state)
        })
        .debug_selector(move || format!("episode {index}"))
        .flex()
        .items_center()
        .gap(px(18.))
        .p(px(10.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(if is_next {
            theme::line()
        } else {
            rgba(0x00000000)
        })
        .cursor_pointer()
        .on_click(cx.listener(move |shell, _, window, cx| {
            shell.clicked_on(("episode-still", index));
            shell.play_episode(played.clone(), window, cx)
        }))
        .child(still)
        .child(
            div()
                .flex_1()
                // Narrower than its synopsis when the window is: the text wraps inside the line
                // and the buttons keep their place at its end.
                .min_w_0()
                .flex()
                .flex_col()
                .gap(px(6.))
                .child(
                    div()
                        .flex()
                        .items_baseline()
                        .gap(px(8.))
                        .child(
                            div()
                                .text_size(px(14.))
                                .font_weight(FontWeight::SEMIBOLD)
                                .child(title),
                        )
                        .child(
                            div()
                                .text_size(px(12.))
                                .text_color(theme::dim())
                                .child(series_page::duration_line(episode)),
                        ),
                )
                .children(episode.overview.clone().map(|overview| {
                    div()
                        .debug_selector(move || format!("episode-overview {index}"))
                        .max_w(px(TEXT_WIDTH + 200.))
                        .text_size(px(13.))
                        .line_height(px(19.))
                        .line_clamp(2)
                        .text_color(theme::muted())
                        .child(overview)
                })),
        )
        .children(download)
        // Offline, marking needs the server: the check goes.
        .when(!shell.is_offline(), |row| row.child(check))
        .when_some(in_view, |row, (wanted, scroll)| {
            row.relative().child(
                canvas(
                    move |at, window, _| bring_into_view(at, &scroll, &wanted, window),
                    |_, _, _, _| {},
                )
                .absolute()
                .inset_0(),
            )
        })
}

/// An episode's Download, round like its check beside it: the arrow, how much has come while it
/// comes, then a check. It does not play the row it is on.
fn episode_download(
    index: usize,
    label: String,
    episode: Episode,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    // The fade restarts when the state changes, not on each new percent: the text would blink.
    let (state, inner): (&str, AnyElement) = match label.as_str() {
        "Download" => ("idle", icon(IconName::Download, 14.).into_any_element()),
        "Downloaded" => ("done", icon(IconName::CheckCircle, 14.).into_any_element()),
        _ => (
            "coming",
            div()
                .text_size(px(10.))
                .font_weight(FontWeight::SEMIBOLD)
                .child(label.clone())
                .into_any_element(),
        ),
    };
    theme::eased(
        ("episode-download", index),
        theme::Shades::veil(),
        window,
        cx,
    )
    .flex_none()
    .size(px(30.))
    .rounded_full()
    .flex()
    .items_center()
    .justify_center()
    .border_1()
    .border_color(rgb(0x3a3a40))
    .text_color(if label == "Downloaded" {
        theme::text()
    } else {
        theme::dim()
    })
    .cursor_pointer()
    .role(Role::Button)
    .aria_label(match state {
        "idle" => "Download",
        "done" => "Downloaded",
        _ => "Downloading",
    })
    .child(
        div()
            .id(("episode-download-state", index))
            .child(inner)
            .with_animation(
                SharedString::from(format!("episode-download-{index}-{state}")),
                Animation::new(motion::quick()).with_easing(motion::ease_out),
                |state, t| state.opacity(t),
            ),
    )
    .debug_selector(move || format!("episode-download {index}"))
    .on_click(cx.listener(move |shell, _, _, cx| {
        cx.stop_propagation();
        shell.download_episode(episode.clone(), cx);
    }))
}

/// How many frames a page not laid out yet is waited for before the row is no longer wanted in
/// view: a row that never fits would otherwise ask for frames as long as the page is shown.
const LAYOUT_FRAMES: u8 = 8;

/// Scrolls the page so that the row drawn `at` shows near its top, once: the episode is then no
/// longer wanted in view, and the viewer scrolls on from there.
fn bring_into_view(
    at: Bounds<Pixels>,
    scroll: &ScrollHandle,
    wanted: &RefCell<Option<(ItemId, u8)>>,
    window: &mut Window,
) {
    let page = scroll.bounds();
    if at.top() >= page.top() && at.bottom() <= page.bottom() {
        wanted.take();
        return;
    }
    let (offset, max) = (scroll.offset(), scroll.max_offset());
    // Not laid out yet: the next frame tries again, asked for, since nothing else may draw one.
    if max.y <= px(0.) {
        let mut wanted = wanted.borrow_mut();
        match wanted.as_mut() {
            Some((_, frames)) if *frames < LAYOUT_FRAMES => {
                *frames += 1;
                window.request_animation_frame();
            }
            _ => *wanted = None,
        }
        return;
    }
    let y = offset.y - (at.top() - page.top() - px(IN_VIEW_TOP));
    scroll.set_offset(point(offset.x, y.clamp(-max.y, px(0.))));
    wanted.take();
    window.refresh();
}

/// The card's mark, as small as a download's.
const COUNTDOWN_MARK: f32 = 28.;

/// The card's mark at `seconds` of its movement (none: still): its arc the share of the
/// countdown `left`, a hole lit for each third of it.
fn countdown_pose(left: f32, seconds: Option<f32>) -> Pose {
    match seconds {
        Some(seconds) => reel::filling_pose(seconds, left),
        None => reel::filled_pose(left),
    }
}

/// "Next episode", bottom right over the series page: the still, the episode, the seconds
/// left beside a mark that empties, "Play" and "Cancel". Fades in and out.
pub fn up_next_card(
    shell: &mut Shell,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Option<AnyElement> {
    let now = Instant::now();
    let pending = shell.up_next.episode().cloned();
    let counting = pending.is_some();
    let (next, shown) = shell.up_next_fade.follow(pending, now)?;
    let left = shell.up_next.seconds_left(now);
    let fraction = shell.up_next.fraction_left(now);
    // The window's clock gives the seconds to one mark: a card going is drawn still.
    let seconds = if counting {
        shell.reel.seconds("up next", now)
    } else {
        None
    };
    // The mark empties smoothly and the card fades; nothing asks for frames once it is gone.
    window.request_animation_frame();
    let (picture_of, heading, subtitle) = match &next {
        Next::Episode(episode) => (
            episode.item.poster.as_ref(),
            "NEXT EPISODE",
            series_page::player_title(episode).1,
        ),
        Next::Entry(entry) => (
            playlists::still(&entry.title),
            "Up next",
            playlists::name(&entry.title),
        ),
    };
    let still = shell.image(picture_of, images::CARD, cx);
    let play = theme::primary_button("up-next-play", Some(IconName::Play), "Play", window, cx)
        .px(px(16.))
        .on_click(cx.listener(|shell, _, window, cx| shell.play_up_next_now(window, cx)));
    let cancel = theme::ghost_button("up-next-cancel", None, "Cancel", window, cx)
        .px(px(16.))
        .on_click(cx.listener(|shell, _, _, cx| {
            shell.cancel_up_next(cx);
        }));
    Some(
        div()
            .absolute()
            .right(px(32.))
            .bottom(px(32. - 16. * (1. - shown)))
            .w(px(CARD_WIDTH))
            .opacity(shown)
            .when(counting, |card| card.occlude())
            .flex()
            .flex_col()
            .rounded(px(theme::RADIUS_LARGE))
            .border_1()
            .border_color(theme::line())
            .bg(theme::panel())
            .child(
                div()
                    .relative()
                    .w_full()
                    .h(px(CARD_WIDTH * 9. / 16.))
                    .rounded_t(px(theme::RADIUS_LARGE))
                    .bg(theme::line())
                    .children(picture(still, theme::RADIUS_LARGE)),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap(px(6.))
                    .p(px(16.))
                    .child(
                        div()
                            .text_size(px(11.))
                            .font_weight(FontWeight::BOLD)
                            .text_color(theme::dim())
                            .child(heading),
                    )
                    .child(
                        div()
                            .text_size(px(15.))
                            .font_weight(FontWeight::SEMIBOLD)
                            .truncate()
                            .child(subtitle),
                    )
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap(px(10.))
                            .child(reel::mark(
                                &countdown_pose(fraction, seconds),
                                COUNTDOWN_MARK,
                            ))
                            .child(
                                div()
                                    .text_size(px(13.))
                                    .text_color(theme::muted())
                                    .child(format!("In {left}s")),
                            ),
                    )
                    .child(
                        div()
                            .pt(px(8.))
                            .flex()
                            .gap(px(8.))
                            .child(play)
                            .child(cancel),
                    ),
            )
            .into_any_element(),
    )
}

#[cfg(test)]
mod tests {
    use bobine_core::upcoming::{Dated, Day};
    use gpui_kit::{TestAppContext, WindowHandle, size};

    use super::*;

    /// A row out of a page never laid out.
    struct Lost {
        scroll: ScrollHandle,
        wanted: Rc<RefCell<Option<(ItemId, u8)>>>,
    }

    impl Render for Lost {
        fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
            let (scroll, wanted) = (self.scroll.clone(), self.wanted.clone());
            let at = Bounds::new(point(px(0.), px(500.)), size(px(10.), px(10.)));
            canvas(
                move |_, window, _| bring_into_view(at, &scroll, &wanted, window),
                |_, _, _, _| {},
            )
            .size_full()
        }
    }

    #[test]
    fn the_countdown_mark_is_full_at_ten_seconds_empty_at_zero_and_goes_with_the_card() {
        use std::time::Duration;

        let start = Instant::now();
        let mut card = series_page::UpNext::default();
        card.start("episode 5", (1, ItemId("series-1".into())), start);
        let at =
            |gone: u64| countdown_pose(card.fraction_left(start + Duration::from_secs(gone)), None);
        assert_eq!(at(0).sweep, 360., "not full at ten seconds");
        assert!(
            (at(5).sweep - 180.).abs() < 0.01,
            "not half at five: {:?}",
            at(5)
        );
        assert_eq!(
            at(5).holes_alpha,
            crate::reel::lit(0.5),
            "the holes not lit by it"
        );
        assert_eq!(at(10).sweep, 0., "not empty at zero");
        assert_eq!(
            at(10).holes_alpha,
            crate::reel::lit(0.),
            "a hole lit at zero"
        );
        assert_eq!(
            countdown_pose(0.5, Some(1.2)),
            crate::reel::filling_pose(1.2, 0.5),
            "the counting mark does not move as a download's"
        );
        // Cancelled, the card fades out with its mark, then nothing is drawn.
        let mut shown = crate::motion::Presence::new(crate::motion::quick());
        assert!(shown.follow(card.episode().copied(), start).is_some());
        card.cancel();
        let cancelled = start + Duration::from_secs(1);
        assert!(
            shown.follow(card.episode().copied(), cancelled).is_some(),
            "the card went without fading"
        );
        let later = cancelled + Duration::from_secs(1);
        assert!(shown.follow(card.episode().copied(), later).is_none());
        assert!(!shown.moving(later), "a card gone asks for frames");
    }

    #[gpui_kit::test]
    fn a_row_that_never_fits_stops_asking_for_frames(cx: &mut TestAppContext) {
        let wanted = Rc::new(RefCell::new(Some((ItemId("series-1-s1-e4".into()), 0))));
        let lost = Lost {
            scroll: ScrollHandle::new(),
            wanted: wanted.clone(),
        };
        let (_, window) = cx.add_window_view(|_, _| lost);
        window.run_until_parked();
        let mut frames = 0;
        while window.update(|window, cx| window.simulate_next_frame(cx)) > 0 && frames < 100 {
            window.run_until_parked();
            frames += 1;
        }
        assert_eq!(frames, usize::from(LAYOUT_FRAMES), "frames asked");
        assert_eq!(*wanted.borrow(), None, "given up");
    }

    #[gpui_kit::test]
    fn an_episode_line_fits_a_narrow_window(cx: &mut TestAppContext) {
        use super::super::film_detail::tests::{NARROW, bounds, drawn_at, signed_in};

        let server = crate::fake::FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        window
            .update(cx, |shell, _, cx| {
                shell.open_series(ItemId(crate::fake::SERIES.into()), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let visual = drawn_at(&window, NARROW, cx);

        let line = bounds(visual, "episode 0".into());
        let text = bounds(visual, "episode-overview 0".into());
        let download = bounds(visual, "episode-download 0".into());
        let watched = bounds(visual, "episode-watched 0".into());
        assert!(
            f32::from(line.right()) <= NARROW - EDGE,
            "the line ends at {:?}, past the margin of a window {NARROW} wide",
            line.right()
        );
        assert!(
            f32::from(watched.right()) <= f32::from(line.right()),
            "the watched check ends inside its line"
        );
        assert!(
            download.right() <= watched.left(),
            "the download button stands before the check"
        );
        assert!(
            text.right() <= download.left(),
            "the synopsis ends at {:?}, under the download button at {:?}",
            text.right(),
            download.left()
        );
    }

    /// The width of the window's wide captures on CI.
    const WIDE: f32 = 1440.;

    fn dated(season: u32, number: u32, title: Option<&str>, day: u32) -> Dated {
        Dated {
            season: Some(season),
            number: Some(number),
            title: title.map(Into::into),
            day: Some(Day {
                year: 2026,
                month: 10,
                day,
            }),
            held: false,
        }
    }

    /// Two episodes of the season the page opens on (the second) to come, from the tests' now:
    /// Saturday 17 October 2026.
    fn two_to_come(server: &crate::fake::FakeServer) {
        server.state.lock().unwrap().upcoming =
            vec![dated(2, 7, Some("Slack Water"), 20), dated(2, 8, None, 27)];
    }

    fn opened(
        server: &crate::fake::FakeServer,
        cx: &mut TestAppContext,
    ) -> (WindowHandle<Shell>, tempfile::TempDir) {
        let (window, dir) = super::super::film_detail::tests::signed_in(server, cx);
        window
            .update(cx, |shell, _, cx| {
                shell.open_series(ItemId(crate::fake::SERIES.into()), cx)
            })
            .unwrap();
        cx.run_until_parked();
        (window, dir)
    }

    /// The page shows anew, as after a mark: the first episode of the season shown marked.
    fn refreshed(window: &WindowHandle<Shell>, cx: &mut TestAppContext) {
        window
            .update(cx, |shell, _, cx| {
                let page = shell.series_pages.last().expect("the series page");
                let Some(Loadable::Ready(episodes)) = page.shown_episodes() else {
                    panic!("the season's episodes are shown");
                };
                let first = episodes[0].clone();
                shell.toggle_episode_watched(first, cx);
            })
            .unwrap();
        cx.run_until_parked();
    }

    fn upcoming_asked(server: &crate::fake::FakeServer) -> usize {
        let asked = server.asked();
        asked.iter().filter(|call| **call == "upcoming").count()
    }

    /// The page drawn in a window `width` wide and tall enough to hold all of it: nothing
    /// measured is out of view.
    fn whole(
        window: &WindowHandle<Shell>,
        width: f32,
        cx: &mut TestAppContext,
    ) -> &'static mut gpui_kit::VisualTestContext {
        let visual = super::super::film_detail::tests::drawn_at(window, width, cx);
        visual.simulate_resize(size(px(width), px(2400.)));
        visual.run_until_parked();
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        visual
    }

    #[gpui_kit::test]
    fn a_season_under_way_with_two_episodes_to_come_shows_both_under_its_episodes(
        cx: &mut TestAppContext,
    ) {
        use super::super::film_detail::tests::bounds;

        let server = crate::fake::FakeServer::new(6, true);
        two_to_come(&server);
        let (window, _dir) = opened(&server, cx);
        let visual = whole(&window, WIDE, cx);

        let last = bounds(visual, "episode 5".into());
        let first = bounds(visual, "upcoming 0".into());
        let second = bounds(visual, "upcoming 1".into());
        assert!(
            first.top() >= last.bottom(),
            "the first episode to come at {:?}, above the last episode's foot at {:?}",
            first.top(),
            last.bottom()
        );
        assert!(second.top() >= first.bottom(), "one line after the other");
        assert!(visual.debug_bounds("upcoming 2").is_none(), "two lines");
        let (day, other) = (
            bounds(visual, "upcoming-day 0".into()),
            bounds(visual, "upcoming-day 1".into()),
        );
        assert_eq!(day.left(), other.left(), "the days make a column");
        assert!(
            f32::from(day.left() - first.left()) <= 400.,
            "the day stands near its episode, not at the far right: {:?} from the line's start",
            day.left() - first.left()
        );
    }

    #[gpui_kit::test]
    fn nothing_known_shows_nothing(cx: &mut TestAppContext) {
        let server = crate::fake::FakeServer::new(6, true);
        let (window, _dir) = opened(&server, cx);
        let visual = whole(&window, WIDE, cx);
        assert!(visual.debug_bounds("episode 0").is_some());
        assert!(
            visual.debug_bounds("upcoming").is_none(),
            "not even a heading"
        );
    }

    #[gpui_kit::test]
    fn they_are_asked_after_the_page_once_per_opening_and_at_its_refresh(cx: &mut TestAppContext) {
        use super::super::film_detail::tests::bounds;

        let server = crate::fake::FakeServer::new(6, true);
        two_to_come(&server);
        let (window, _dir) = opened(&server, cx);
        assert_eq!(upcoming_asked(&server), 1, "asked once the page showed");
        let asked = server.asked();
        let at = |call: &str| asked.iter().position(|c| *c == call);
        assert!(
            at("series_detail") < at("upcoming"),
            "asked after the page: {asked:?}"
        );
        for season in [2, 1] {
            window
                .update(cx, |shell, _, cx| shell.select_season(season, cx))
                .unwrap();
            cx.run_until_parked();
        }
        assert_eq!(
            upcoming_asked(&server),
            1,
            "kept through a change of season"
        );
        let visual = whole(&window, WIDE, cx);
        bounds(visual, "upcoming 1".into());
        refreshed(&window, cx);
        assert_eq!(upcoming_asked(&server), 2, "asked again at its refresh");
    }

    #[gpui_kit::test]
    fn the_days_are_the_page_s_own_clock_s(cx: &mut TestAppContext) {
        use super::super::film_detail::tests::{bounds, signed_in};

        let server = crate::fake::FakeServer::new(6, true);
        two_to_come(&server);
        let (window, _dir) = signed_in(&server, cx);
        window
            .update(cx, |shell, _, cx| {
                // Thursday 22 October: the episode of the 20th aired.
                shell.clock =
                    || bobine::provider::LocalTime::from_unix(crate::fake::NOW + 5 * 86_400);
                shell.open_series(ItemId(crate::fake::SERIES.into()), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let visual = whole(&window, WIDE, cx);
        bounds(visual, "upcoming 0".into());
        assert!(
            visual.debug_bounds("upcoming 1").is_none(),
            "the episode of the 20th is no longer to come on the 22nd"
        );
    }

    #[gpui_kit::test]
    fn a_late_answer_does_not_move_the_episodes_above(cx: &mut TestAppContext) {
        use super::super::film_detail::tests::bounds;

        let server = crate::fake::FakeServer::new(6, true);
        let (window, _dir) = opened(&server, cx);
        let visual = whole(&window, WIDE, cx);
        let before = bounds(visual, "episode 5".into());
        two_to_come(&server);
        refreshed(&window, cx);
        let visual = whole(&window, WIDE, cx);
        bounds(visual, "upcoming 0".into());
        assert_eq!(
            bounds(visual, "episode 5".into()),
            before,
            "the last episode stays where it was"
        );
    }

    #[gpui_kit::test]
    fn scrolled_past_it_what_is_under_keeps_its_place_when_it_comes(cx: &mut TestAppContext) {
        use super::super::film_detail::tests::{bounds, drawn_at};

        let server = crate::fake::FakeServer::new(6, true);
        let (window, _dir) = opened(&server, cx);
        let visual = drawn_at(&window, WIDE, cx);
        // A short window: its foot is far under the episodes.
        visual.simulate_resize(size(px(WIDE), px(480.)));
        visual.run_until_parked();
        let draw = |visual: &mut gpui_kit::VisualTestContext| {
            for _ in 0..2 {
                visual.update(|window, _| window.refresh());
                visual.run_until_parked();
            }
        };
        window
            .update(cx, |shell, _, _| {
                let page = shell.series_pages.last().expect("the series page");
                let bottom = page.scroll.max_offset().y;
                page.scroll.set_offset(point(px(0.), -bottom));
            })
            .unwrap();
        draw(&mut *visual);
        // Drawn or not out of view, the last episode is above it.
        if let Some(last) = visual.debug_bounds("episode 5") {
            assert!(
                last.bottom() < px(0.),
                "the episodes are above the view: the last ends at {:?}",
                last.bottom()
            );
        }
        let cast = bounds(visual, "cast-member 0".into());
        two_to_come(&server);
        refreshed(&window, cx);
        draw(&mut *visual);
        bounds(visual, "upcoming 0".into());
        assert_eq!(
            bounds(visual, "cast-member 0".into()),
            cast,
            "the cast stays where the viewer was reading it"
        );
    }

    #[gpui_kit::test]
    fn the_lines_to_come_fit_a_narrow_window(cx: &mut TestAppContext) {
        use super::super::film_detail::tests::{NARROW, bounds};

        let server = crate::fake::FakeServer::new(6, true);
        two_to_come(&server);
        let (window, _dir) = opened(&server, cx);
        let visual = whole(&window, NARROW, cx);
        for index in 0..2 {
            let day = bounds(visual, format!("upcoming-day {index}"));
            assert!(
                f32::from(day.right()) <= NARROW - EDGE,
                "the day of line {index} ends at {:?}, past the margin of a window {NARROW} wide",
                day.right()
            );
        }
    }
}
