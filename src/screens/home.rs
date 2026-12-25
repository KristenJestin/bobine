//! Home, after nabby.pro: a large header whose title changes by itself (cross-fading, with a bar
//! under it for each title), and under it the rows: what was started, the next episodes, and
//! what each library gained. Each row scrolls sideways and has its "See all". The page scrolls
//! up and down, and the wheel goes to the row under the pointer when it is over one.

use std::cell::Cell;
use std::rc::Rc;
use std::sync::Arc;
use std::time::Instant;

use bobine::provider::{Feature, ImageRef, ItemId, LibraryKind, Title};
use gpui_kit::prelude::*;
use gpui_kit::{
    Animation, AnimationExt, AnyElement, App, Context, Div, FontWeight, IntoElement, ObjectFit,
    Render, RenderImage, Role, ScrollHandle, SharedString, Stateful, WeakEntity, Window, canvas,
    div, img, linear_color_stop, linear_gradient, px, relative, rgba,
};

use super::card::{Offer, Open, Play};
use super::film_detail::{EDGE, ROW_POSTER, hero_frame, logo_over_title, meta_line};
use super::{
    CAPTION_DETAIL, CAPTION_GAP, CAPTION_TITLE, UNDER_POSTER, UNDER_WIDE, caption_height,
    caption_text, card, mixed_poster, note, picture, progress_bar, row_heading, series_card,
    shapes,
};
use crate::grid::Grid;
use crate::hero::{self, Headline};
use crate::home_layout::{self, Row, Shape};
use crate::home_page::{self, ListKind};
use crate::icons::{IconName, icon};
use crate::images;
use crate::motion;
use crate::shell::{LatestRow, Loadable, OfflineHome, Shell};
use crate::theme;

/// A card of a row of what was started, 16:9.
const WIDE: f32 = 340.;
/// What is under a wide card's picture: the gap, its title and a line, with the room between.
const WIDE_TITLE: f32 = 14.;
const WIDE_CAPTION: f32 = UNDER_WIDE + caption_height(WIDE_TITLE);
/// What is under a poster: the gap and its caption.
const POSTER_CAPTION: f32 = UNDER_POSTER + caption_height(CAPTION_TITLE);
const GAP: f32 = 16.;
/// The left of the header's text, after the design.
const HERO_INSET: f32 = 150.;
const HERO_TEXT_WIDTH: f32 = 560.;
/// How far over the header's foot its text ends.
const TEXT_BOTTOM: f32 = 72.;
/// Where the header's picture is drawn, for the way into the player.
const HERO: &str = "hero";
/// The space between two rows, and under the heading of a row.
const BETWEEN_ROWS: f32 = 40.;
const HEADING: f32 = 28.;
const UNDER_HEADING: f32 = 16.;

/// What a row holds.
enum Body {
    Wide(Rc<[Title]>),
    Posters(Rc<[Title]>),
    Failed(&'static str),
}

struct RowSpec {
    /// Which row it is: the same one keeps its number as the rows around it come and go.
    slot: usize,
    list: ListKind,
    caption: Option<String>,
    body: Body,
}

impl RowSpec {
    /// How tall the row is, heading included: its pictures are asked only when it is near.
    fn height(&self) -> f32 {
        let body = match &self.body {
            Body::Wide(_) => WIDE * 9. / 16. + WIDE_CAPTION,
            Body::Posters(_) => ROW_POSTER * 1.5 + POSTER_CAPTION,
            Body::Failed(_) => 20.,
        };
        HEADING + UNDER_HEADING + body
    }
}

/// The Home as the viewer chose it (#375), for one draw.
struct Laid {
    /// The rows to draw, in order.
    rows: Vec<RowSpec>,
    /// Where the watchlist's tile goes among them: before the row of this number.
    tile: Option<usize>,
    /// The featured picture is shown.
    header: bool,
    /// The viewer hid every row of the Home, the libraries' known.
    all_hidden: bool,
}

/// The rows to draw now, in the order the viewer chose; the ones hidden, or with nothing to
/// show, are left out. The titles are shared with the page, not copied: this runs at every
/// frame. Offline, the Home keeps its own rows.
fn laid_out(shell: &Shell) -> Laid {
    if let Some(offline) = &shell.home.offline {
        return Laid {
            rows: offline_rows(offline),
            tile: None,
            header: false,
            all_hidden: false,
        };
    }
    let latest: &[LatestRow] = match &shell.home.latest {
        Some(Loadable::Ready(latest)) => latest,
        _ => &[],
    };
    let slots = shell.home_slots();
    let mut laid = Laid {
        rows: Vec::new(),
        tile: None,
        header: false,
        all_hidden: matches!(shell.home.latest, Some(Loadable::Ready(_)))
            && slots.iter().all(|slot| !slot.shown),
    };
    let rows = &mut laid.rows;
    for slot in slots.iter().filter(|slot| slot.shown) {
        match slot.row {
            Row::Featured => laid.header = true,
            Row::Watchlist => laid.tile = Some(rows.len()),
            Row::ContinueWatching => match &shell.home.resume {
                Some(Loadable::Ready(titles)) if !titles.is_empty() => rows.push(RowSpec {
                    slot: 0,
                    list: ListKind::Resume,
                    caption: None,
                    body: Body::Wide(Rc::clone(titles)),
                }),
                Some(Loadable::Failed(why)) => rows.push(RowSpec {
                    slot: 0,
                    list: ListKind::Resume,
                    caption: None,
                    body: Body::Failed(why),
                }),
                _ => {}
            },
            Row::NextUp if !shell.home.next_row.is_empty() => rows.push(RowSpec {
                slot: 1,
                list: ListKind::NextUp,
                caption: None,
                body: Body::Wide(Rc::clone(&shell.home.next_row)),
            }),
            Row::Downloaded if !shell.downloads.titles.is_empty() => rows.push(RowSpec {
                slot: 2,
                list: ListKind::Downloaded,
                caption: None,
                body: Body::Posters(Rc::clone(&shell.downloads.titles)),
            }),
            Row::NextUp | Row::Downloaded => {}
            Row::Library(at) => {
                let row = &latest[at];
                // Its number is its library's place on the server, wherever the row is moved.
                let slot = 3 + at;
                let list = ListKind::Latest(row.library.id.clone(), row.library.kind);
                let caption = Some(row.library.name.clone());
                match &row.titles {
                    Loadable::Ready(titles) if !titles.is_empty() => rows.push(RowSpec {
                        slot,
                        list,
                        caption,
                        body: Body::Posters(Rc::clone(titles)),
                    }),
                    Loadable::Failed(why) => rows.push(RowSpec {
                        slot,
                        list,
                        caption,
                        body: Body::Failed(why),
                    }),
                    _ => {}
                }
            }
        }
    }
    laid
}

/// The rows to draw now, in order.
fn rows(shell: &Shell) -> Vec<RowSpec> {
    laid_out(shell).rows
}

/// The rows of the Home offline: where the viewer stopped, then the films and the series
/// downloaded. The same slots as online, so that a row coming back keeps its place.
fn offline_rows(offline: &OfflineHome) -> Vec<RowSpec> {
    let rows = [
        (0, ListKind::Resume, Body::Wide(Rc::clone(&offline.resume))),
        (
            3,
            ListKind::Kept(LibraryKind::Films),
            Body::Posters(Rc::clone(&offline.films)),
        ),
        (
            4,
            ListKind::Kept(LibraryKind::Series),
            Body::Posters(Rc::clone(&offline.series)),
        ),
    ];
    rows.into_iter()
        .filter(|(_, _, body)| match body {
            Body::Wide(titles) | Body::Posters(titles) => !titles.is_empty(),
            Body::Failed(_) => true,
        })
        .map(|(slot, list, body)| RowSpec {
            slot,
            list,
            caption: None,
            body,
        })
        .collect()
}

/// The number of a row fading out, apart from the Home's own rows and the suggestion's.
const LEAVING: usize = 2000;

/// The rows the Home showed when the server went away or came back: drawn under the new ones,
/// inert, while they fade out over `motion::crossfade()`, so that the page never goes blank.
pub struct Leaving {
    rows: Vec<RowSpec>,
    /// Where each row was scrolled sideways.
    scrolls: Vec<ScrollHandle>,
    /// The header was over them.
    under_header: bool,
    since: Instant,
}

impl Leaving {
    /// What the Home shows now, fading out from `now`; `None` when it shows no row.
    pub fn of(shell: &Shell, now: Instant) -> Option<Self> {
        let Laid { rows, header, .. } = laid_out(shell);
        if rows.is_empty() {
            return None;
        }
        let scrolls = (0..rows.len())
            .map(|at| {
                let scroll = ScrollHandle::new();
                if let Some(was) = shell.home.rows.get(at) {
                    scroll.set_offset(was.offset());
                }
                scroll
            })
            .collect();
        Some(Self {
            rows,
            scrolls,
            under_header: header && !shell.home.featured().is_empty(),
            since: now,
        })
    }

    /// How much of it shows at `now`: from 1 to 0, eased like the header's titles.
    fn level(&self, now: Instant) -> f32 {
        let t = now.saturating_duration_since(self.since).as_secs_f32()
            / motion::crossfade().as_secs_f32();
        1. - motion::ease_out(t)
    }

    fn over(&self, now: Instant) -> bool {
        now.saturating_duration_since(self.since) >= motion::crossfade()
    }
}

/// The rows fading out, if a change of server is under way; forgotten once it is over.
fn leaving_rows(
    shell: &mut Shell,
    width: f32,
    window_height: f32,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Option<AnyElement> {
    let now = cx.background_executor().now();
    let leaving = shell
        .home
        .leaving
        .take()
        .filter(|leaving| !leaving.over(now))?;
    window.request_animation_frame();
    let scrolled = -f32::from(shell.home.scroll.offset().y);
    let top = if leaving.under_header {
        hero_height(window_height) + 12.
    } else {
        104.
    };
    let mut y = top;
    let mut shown = Vec::new();
    for (index, (spec, scroll)) in leaving.rows.iter().zip(&leaving.scrolls).enumerate() {
        let near = home_page::row_in_view(y, spec.height(), scrolled, window_height);
        let row = titles_row(
            shell,
            spec,
            LEAVING + index,
            scroll,
            near,
            width,
            false,
            window,
            cx,
        );
        shown.push(row.into_any_element());
        y += spec.height() + BETWEEN_ROWS;
    }
    let layer = div()
        .id("home-leaving")
        .debug_selector(|| "home-leaving".into())
        .absolute()
        .top_0()
        .left_0()
        .right_0()
        .opacity(leaving.level(now))
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(BETWEEN_ROWS))
                .pt(px(top))
                .children(shown),
        )
        // Fading out, they answer nothing; the wheel still scrolls the page.
        .child(div().absolute().inset_0().block_mouse_except_scroll());
    shell.home.leaving = Some(leaving);
    Some(layer.into_any_element())
}

/// How tall the header is in a window of this height.
pub(super) fn hero_height(window_height: f32) -> f32 {
    (window_height * 0.72).clamp(460., 760.)
}

pub fn render(shell: &mut Shell, window: &mut Window, cx: &mut Context<Shell>) -> impl IntoElement {
    let Laid {
        rows: specs,
        tile,
        header,
        all_hidden,
    } = laid_out(shell);
    // The header's time runs while it is drawn.
    if header {
        shell.start_hero_ticker(window, cx);
        shell.ask_hero_images(cx);
    }
    let viewport = window.viewport_size();
    let (width, window_height) = (f32::from(viewport.width), f32::from(viewport.height));
    let hero_height = hero_height(window_height);
    // A header hidden is a header with nothing to show.
    let features = if header {
        shell.home.featured().len()
    } else {
        0
    };
    let offline = shell.home.offline.is_some();
    let hero_wanted = !offline
        && header
        && (features > 0 || matches!(shell.home.features, Some(Loadable::Loading)));
    // Under the pill bar when there is no header.
    let top = if hero_wanted { hero_height } else { 104. };

    let scrolls = shell.home.rows_for(specs.len());
    shell.scrolls.push(shell.home.scroll.clone());
    shell.scrolls.extend(scrolls.iter().cloned());
    let scrolled = -f32::from(shell.home.scroll.offset().y);
    let mut y = top + 12.;
    let mut shown: Vec<AnyElement> = Vec::new();
    // The watchlist's tile (#339), where the viewer put it: under Continue watching at first.
    for (index, (spec, scroll)) in specs.iter().zip(&scrolls).enumerate() {
        if tile == Some(index) {
            shown.push(super::watchlist::tile(shell, BETWEEN_ROWS, window, cx));
            y += super::watchlist::TILE_HEIGHT + BETWEEN_ROWS;
        }
        let near = home_page::row_in_view(y, spec.height(), scrolled, window_height);
        // A row comes in with a fade when its titles are here, instead of appearing at once.
        shown.push(
            titles_row(shell, spec, index, scroll, near, width, true, window, cx)
                .with_animation(
                    ("home-row-in", spec.slot),
                    Animation::new(motion::page()).with_easing(motion::ease_out),
                    |row, t| row.opacity(t),
                )
                .into_any_element(),
        );
        y += spec.height() + BETWEEN_ROWS;
    }
    if tile.is_some_and(|at| at >= specs.len()) {
        shown.push(super::watchlist::tile(shell, BETWEEN_ROWS, window, cx));
    }

    let loading = (!offline && shell.home.resume.is_none())
        || [
            matches!(shell.home.resume, Some(Loadable::Loading)),
            matches!(shell.home.latest, Some(Loadable::Loading)),
        ]
        .contains(&true);
    let leaving = leaving_rows(shell, width, window_height, window, cx);
    // Nothing of the page is here yet: its shape. The rows before stay until they faded out.
    let waits = !offline
        && !all_hidden
        && shown.is_empty()
        && features == 0
        && leaving.is_none()
        && (loading || hero_wanted);
    if waits || shell.shapes.held() {
        let level = shell.shapes.wait(cx.background_executor().now());
        let rows = home_layout::shapes(shell.home_layout());
        return shape(level, width, window_height, hero_wanted, &rows).into_any_element();
    }
    let empty = shown.is_empty() && !hero_wanted && leaving.is_none();
    let status = if !empty {
        None
    } else if offline {
        Some("Offline, and nothing is downloaded.")
    } else if all_hidden {
        Some("Every row of the Home is hidden.")
    } else {
        Some("Nothing to show yet.")
    };
    // Not a blank page: the way back to the rows.
    let edit = (empty && all_hidden).then(|| {
        theme::ghost_button("home-edit", None, "Edit Home", window, cx)
            .debug_selector(|| "home-edit".into())
            .on_click(cx.listener(|shell, _, _, cx| shell.open_settings(cx)))
    });

    // With no server and nothing downloaded, the mark says the server is lost, and Try again
    // asks it at once.
    let lost = (empty && offline).then(|| {
        let asking = shell.asking_server();
        div()
            .px(px(EDGE))
            .flex()
            .flex_col()
            .items_start()
            .gap(px(16.))
            .child(super::lost_mark(shell, "home", asking, 56., window))
            .child(
                theme::ghost_button("home-try-again", None, "Try again", window, cx)
                    .debug_selector(|| "home-try-again".into())
                    .on_click(cx.listener(|shell, _, _, cx| shell.try_server_again(cx))),
            )
    });

    let header = if features > 0 {
        Some(shell.hero_view.clone().into_any_element())
    } else if hero_wanted {
        // The header is on its way: its room is kept, so that nothing moves when it comes.
        Some(div().w_full().h(px(hero_height)).into_any_element())
    } else {
        None
    };

    div()
        .id("home-page")
        .size_full()
        .relative()
        .overflow_hidden()
        .track_scroll(&shell.home.scroll)
        .on_scroll_wheel(
            cx.listener(|shell, event, window, cx| shell.scroll_home(event, window, cx)),
        )
        // Under the header and the new rows, drawn after them.
        .children(leaving)
        .children(header)
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(BETWEEN_ROWS))
                .pt(px(if hero_wanted { 12. } else { 104. }))
                .pb(px(64.))
                .children(status.map(|status| {
                    div()
                        .when(all_hidden, |line| {
                            line.debug_selector(|| "home-every-row-hidden".into())
                        })
                        .px(px(EDGE))
                        .flex()
                        .flex_col()
                        .items_start()
                        .gap(px(16.))
                        .child(note(status))
                        .children(edit)
                }))
                .children(lost)
                .children(shown),
        )
        .into_any_element()
}

/// The Home's shape while nothing of it is here: its header and the header's lines when one is
/// on its way, and its `rows` of wide cards and of posters, at their sizes, in their order.
fn shape(
    level: Option<f32>,
    width: f32,
    window_height: f32,
    hero_wanted: bool,
    rows: &[Shape],
) -> impl IntoElement {
    let hero = hero_wanted.then(|| {
        let text = div()
            .absolute()
            .left(px(HERO_INSET))
            .bottom(px(TEXT_BOTTOM))
            .w(px(HERO_TEXT_WIDTH))
            .flex()
            .flex_col()
            .gap(px(14.))
            .child(shapes::text_line(HERO_TEXT_WIDTH * 0.6, 44., 50.))
            .child(shapes::text_line(HERO_TEXT_WIDTH * 0.4, 13., 18.))
            .child(shapes::text_line(HERO_TEXT_WIDTH, 15., 23.))
            .child(shapes::text_line(HERO_TEXT_WIDTH * 0.7, 15., 23.))
            .child(
                div()
                    .flex()
                    .gap(px(10.))
                    .pt(px(6.))
                    .child(shapes::block(150., theme::BUTTON_HEIGHT, theme::RADIUS))
                    .child(shapes::block(130., theme::BUTTON_HEIGHT, theme::RADIUS)),
            );
        div()
            .debug_selector(|| "shape-hero".into())
            .w_full()
            .bg(shapes::ground())
            .child(hero_frame(None, hero_height(window_height)).child(text))
    });
    fn wide(card: f32) -> Div {
        shapes::card(card, card * 9. / 16., UNDER_WIDE, WIDE_TITLE)
    }
    let row = |card: f32, body: f32, cards: fn(f32) -> Div| {
        div()
            .flex()
            .flex_col()
            .gap(px(UNDER_HEADING))
            .child(div().h(px(HEADING)).px(px(EDGE)).child(shapes::heading()))
            .child(
                div()
                    .flex()
                    .gap(px(GAP))
                    .px(px(EDGE))
                    .h(px(body))
                    .overflow_hidden()
                    .children((0..shapes::in_room(width - EDGE, card, GAP)).map(|_| cards(card))),
            )
    };
    shapes::frame(level).overflow_hidden().children(hero).child(
        div()
            .flex()
            .flex_col()
            .gap(px(BETWEEN_ROWS))
            .pt(px(if hero_wanted { 12. } else { 104. }))
            .children(rows.iter().map(|shape| match shape {
                Shape::Wide => row(WIDE, WIDE * 9. / 16. + WIDE_CAPTION, wide),
                Shape::Posters => row(
                    ROW_POSTER,
                    ROW_POSTER * 1.5 + POSTER_CAPTION,
                    shapes::poster,
                ),
            })),
    )
}

/// What went wrong, in a pill at the foot of the page.
pub fn pill(why: &'static str) -> Div {
    div()
        .debug_selector(|| format!("pill {why}"))
        .absolute()
        .bottom(px(28.))
        .left(px(EDGE))
        .px(px(14.))
        .py(px(10.))
        .rounded(px(theme::RADIUS))
        .border_1()
        .border_color(theme::line())
        .bg(theme::panel())
        .text_size(px(13.))
        .text_color(theme::danger())
        .child(why)
}

// The header.

/// The header as a view of its own: its time makes it redraw 30 times a second, and nothing
/// else on the page has to be built again for that. The shell tells it when what it shows
/// changes (`Shell::notify_hero`). It only reads the shell: a write to the shell during a draw
/// (an image asked, a listener) has the whole page built again with it. Its pictures are asked
/// by `Shell::ask_hero_images`, its clicks reach the shell through a weak handle.
pub struct HeroView {
    shell: WeakEntity<Shell>,
    logos: hero::Logos,
    /// How tall the text of the title on show was last drawn: where its top is, for the fade
    /// under the bar.
    text_height: Rc<Cell<f32>>,
}

impl HeroView {
    pub fn new(shell: WeakEntity<Shell>) -> Self {
        Self {
            shell,
            logos: hero::Logos::default(),
            text_height: Rc::default(),
        }
    }

    /// The logos of the titles of a session that ended.
    pub fn forget_logos(&mut self) {
        self.logos.keep_only(&[]);
    }

    #[cfg(test)]
    pub fn logos_len(&self) -> usize {
        self.logos.len()
    }
}

impl Render for HeroView {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let Some(shell) = self.shell.upgrade() else {
            return div().into_any_element();
        };
        let height = hero_height(f32::from(window.viewport_size().height));
        // The header's time is the executor's, the one that ticks it: the same one the tests drive.
        let now = cx.background_executor().now();
        let (features, frame) = {
            let shell = shell.read(cx);
            #[cfg(feature = "harness")]
            shell.note_frame();
            #[cfg(any(test, feature = "harness"))]
            shell.draws.borrow_mut().hero.push(now);
            let Some(features) = shell.home.shared_features().filter(|f| !f.is_empty()) else {
                return div().into_any_element();
            };
            let carousel = &shell.home.carousel;
            let frame = Frame {
                current: carousel.current().min(features.len() - 1),
                blend: carousel.blend(now),
                crossfading: carousel.crossfading(now),
                progress: carousel.progress(now),
                busy: shell.home.busy,
                backdrops: features
                    .iter()
                    .map(|f| shell.peek_image(f.backdrop.as_ref(), images::BACKDROP))
                    .collect(),
                logos: features
                    .iter()
                    .map(|f| shell.peek_image(f.logo.as_ref(), images::LOGO))
                    .collect(),
                font: shell.font(),
                pictures: shell.pictures.clone(),
                scrolled: -f32::from(shell.home.scroll.offset().y),
            };
            (features, frame)
        };
        self.logos.keep_only(&features);
        let target = self.shell.clone();
        let mut view = Draw {
            frame,
            target: &target,
            logos: &mut self.logos,
            text_height: self.text_height.clone(),
        };
        view.hero(&features, height, window, cx).into_any_element()
    }
}

/// What the shell holds that one draw of the header needs, read once.
struct Frame {
    /// The title shown, and the one fading out under it if a change is under way.
    current: usize,
    blend: hero::Blend,
    crossfading: bool,
    progress: f32,
    busy: bool,
    /// The pictures of each title, when they are here.
    backdrops: Vec<Option<Arc<RenderImage>>>,
    logos: Vec<Option<Arc<RenderImage>>>,
    font: Option<SharedString>,
    /// Where the header says its picture is drawn.
    pictures: crate::curtain::Drawn,
    /// How far the Home is scrolled down.
    scrolled: f32,
}

/// One draw of the header: it holds what it read of the shell, and writes nothing to it.
struct Draw<'a> {
    frame: Frame,
    /// Where the clicks go.
    target: &'a WeakEntity<Shell>,
    logos: &'a mut hero::Logos,
    text_height: Rc<Cell<f32>>,
}

impl Draw<'_> {
    fn hero(
        &mut self,
        features: &Rc<[Feature]>,
        height: f32,
        window: &mut Window,
        cx: &mut Context<HeroView>,
    ) -> impl IntoElement {
        let (current, blend) = (self.frame.current, self.frame.blend);
        if self.frame.crossfading {
            window.request_animation_frame();
        }
        let (text_out, text_in) = hero::text_levels(blend.level);
        // The text fades out as the page takes it up to the floating bar.
        let rest = height - TEXT_BOTTOM - self.text_height.get();
        let under_bar = hero::text_under_bar(rest, self.frame.scrolled);
        let (text_out, text_in) = (text_out * under_bar, text_in * under_bar);

        let leaving = blend.leaving.filter(|at| *at < features.len());
        let backdrop = |at: usize, level: f32| {
            div()
                .absolute()
                .inset_0()
                .opacity(level)
                .child(hero_frame(self.frame.backdrops[at].clone(), height))
        };
        let mut layers: Vec<AnyElement> = Vec::new();
        if let Some(leaving) = leaving {
            layers.push(backdrop(leaving, 1.).into_any_element());
        }
        layers.push(backdrop(current, blend.level).into_any_element());
        if let Some(leaving) = leaving {
            layers.push(
                self.slide_text(features, leaving, text_out, false, window, cx)
                    .into_any_element(),
            );
        }
        layers.push(
            self.slide_text(features, current, text_in, under_bar > 0., window, cx)
                .into_any_element(),
        );

        let target = self.target.clone();
        let marks = (features.len() > 1).then(|| self.marks(features.len(), window, cx));
        // The way into the player grows from the backdrop on show.
        let mark = crate::curtain::mark(
            &self.frame.pictures,
            HERO.into(),
            &features[current].id,
            self.frame.backdrops[current].clone(),
        );
        div()
            .id("hero")
            .debug_selector(|| HERO.into())
            .relative()
            .w_full()
            .h(px(height))
            .overflow_hidden()
            .on_hover(move |hovered: &bool, window, cx: &mut App| {
                let hovered = *hovered;
                target
                    .update(cx, |shell, cx| shell.hover_hero(hovered, window, cx))
                    .ok();
            })
            .children(layers)
            .child(mark)
            .children(marks)
            // The header comes in with a fade the first time it is drawn.
            .with_animation(
                "hero-in",
                Animation::new(motion::page()).with_easing(motion::ease_out),
                |header, t| header.opacity(t),
            )
    }

    /// The text of the `at`th title, `level` of the way in. Only the title on show answers a
    /// click, and a click names its title: the header may have changed by the time it comes.
    fn slide_text(
        &mut self,
        features: &[Feature],
        at: usize,
        level: f32,
        live: bool,
        window: &mut Window,
        cx: &mut Context<HeroView>,
    ) -> Div {
        let feature = &features[at];
        let headline = match hero::headline(feature) {
            Headline::Logo(logo) => self.logo_or_title(&logo, at, &feature.title, window),
            Headline::Text(title) => title_text(title).into_any_element(),
        };
        // One id for each button of each title and of each of its two states.
        let id = |name: &'static str| (name, at * 2 + usize::from(live));
        let play = theme::primary_button(
            id("play"),
            Some(IconName::Play),
            hero::play_label(feature),
            window,
            cx,
        )
        .when(live, |button| {
            let target = self.target.clone();
            let what = home_page::play_target(feature);
            button.on_click(move |_, window, cx| {
                let what = what.clone();
                target
                    .update(cx, |shell, cx| {
                        shell.clicked_on(HERO);
                        shell.play_from_home(what, window, cx)
                    })
                    .ok();
            })
        });
        let more = theme::ghost_button(id("more"), Some(IconName::Plus), "More info", window, cx)
            .when(live, |button| {
                let target = self.target.clone();
                let (kind, item) = (feature.kind, feature.id.clone());
                button.on_click(move |_, _, cx| {
                    let item = item.clone();
                    target
                        .update(cx, |shell, cx| shell.open_feature(kind, item, cx))
                        .ok();
                })
            });
        let busy = self.frame.busy;
        let measured = self.text_height.clone();
        div()
            .absolute()
            .left(px(HERO_INSET))
            .bottom(px(TEXT_BOTTOM))
            .w(px(HERO_TEXT_WIDTH))
            .opacity(level)
            .flex()
            .flex_col()
            .gap(px(14.))
            .child(kind_chip(hero::kind_label(feature)))
            .child(div().py(px(6.)).child(headline))
            .child(meta_line(
                hero::meta(feature),
                self.frame.font.clone(),
                window,
            ))
            .children(feature.overview.clone().map(|overview| {
                div()
                    .max_w(px(500.))
                    .text_size(px(15.))
                    .line_height(px(23.))
                    .text_color(rgba(0xf4f4f5d9))
                    .line_clamp(3)
                    .child(overview)
            }))
            .child(
                div()
                    .pt(px(8.))
                    .flex()
                    .gap(px(10.))
                    .when(busy, |row| row.opacity(0.6))
                    .child(play)
                    .child(more),
            )
            .when(at == self.frame.current, |text| {
                text.child(
                    canvas(
                        move |bounds, _, _| measured.set(f32::from(bounds.size.height)),
                        |_, _, _, _| {},
                    )
                    .absolute()
                    .size_full(),
                )
            })
    }

    /// The logo, at the size it fits in the room given, once it is here, taking over from the
    /// title; the title in text until then, so that the header is never empty while the logo
    /// comes.
    fn logo_or_title(
        &mut self,
        logo: &ImageRef,
        at: usize,
        title: &str,
        window: &mut Window,
    ) -> AnyElement {
        let drawn = self.frame.logos[at].clone().and_then(|image| {
            let size = image.size(0);
            let fit = hero::logo_fit((size.width.0 as f32, size.height.0 as f32))?;
            Some((image, fit))
        });
        match drawn {
            // It fades in when it comes, once: not again each time its title comes back.
            Some((image, (w, h))) => {
                let level = self.logos.level(&logo.item, Instant::now());
                if level < 1. {
                    window.request_animation_frame();
                }
                logo_over_title(
                    img(image).w(px(w)).h(px(h)).object_fit(ObjectFit::Contain),
                    title_text(title.to_string()),
                    HERO_TEXT_WIDTH,
                    level,
                )
                .into_any_element()
            }
            None => title_text(title.to_string()).into_any_element(),
        }
    }

    /// A mark for each title under the header, in line with its text: a dot, and for the title
    /// shown a pill that fills as its time runs. A click on one shows its title.
    fn marks(&self, count: usize, window: &mut Window, cx: &mut Context<HeroView>) -> Div {
        let (current, progress, blend) =
            (self.frame.current, self.frame.progress, self.frame.blend);
        let shades = theme::Shades {
            rest: rgba(0xffffff40),
            hover: rgba(0xffffff80),
            press: rgba(0xffffffa6),
        };
        div()
            .absolute()
            .left(px(HERO_INSET - MARK_PAD))
            .bottom(px(30.))
            .flex()
            .items_center()
            .children((0..count).map(|index| {
                let width = hero::mark_width(index, current, blend);
                let mark = theme::eased(("hero-track", index), shades, window, cx)
                    .debug_selector(move || format!("hero-mark {index}"))
                    .w(px(width))
                    .h(px(hero::DOT))
                    .rounded_full()
                    .overflow_hidden()
                    .children((index == current).then(|| {
                        super::progress_fill()
                            .h_full()
                            .w(relative(progress))
                            .rounded_full()
                    }));
                let target = self.target.clone();
                // The mark is small, its click is not.
                div()
                    .id(("hero-mark", index))
                    .flex_none()
                    .px(px(MARK_PAD))
                    .h(px(28.))
                    .flex()
                    .items_center()
                    .cursor_pointer()
                    .on_click(move |_, _, cx| {
                        target
                            .update(cx, |shell, cx| shell.jump_hero(index, cx))
                            .ok();
                    })
                    .child(mark)
            }))
    }
}

/// Around each mark of the header, part of its click.
const MARK_PAD: f32 = 8.;

fn title_text(title: String) -> Div {
    div()
        .text_size(px(60.))
        .line_height(px(64.))
        .font_weight(FontWeight::BOLD)
        .child(title)
}

/// `● Movie` over the title.
fn kind_chip(label: &'static str) -> Div {
    div().flex().child(
        div()
            .flex()
            .items_center()
            .gap(px(8.))
            .px(px(12.))
            .py(px(6.))
            .rounded_full()
            .border_1()
            .border_color(theme::line())
            .bg(rgba(0x141416cc))
            .text_size(px(11.))
            .font_weight(FontWeight::BOLD)
            .child(div().size(px(7.)).rounded_full().bg(theme::accent()))
            .child(label),
    )
}

// The rows.

#[allow(
    clippy::too_many_arguments,
    reason = "one row's state, read once per frame"
)]
fn titles_row(
    shell: &mut Shell,
    spec: &RowSpec,
    index: usize,
    scroll: &ScrollHandle,
    near: bool,
    width: f32,
    see_all: bool,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Div {
    let list = spec.list.clone();
    let library = spec.caption.clone();
    let see_all_link = theme::eased(("see-all", index), theme::Shades::veil(), window, cx)
        .role(Role::Button)
        .aria_label("See all")
        .aria_description(spec.list.heading())
        .flex()
        .items_center()
        .gap(px(6.))
        .px(px(10.))
        .py(px(5.))
        .rounded(px(theme::RADIUS))
        .text_size(px(13.))
        .text_color(theme::muted())
        .cursor_pointer()
        .on_click(
            cx.listener(move |shell, _, _, cx| shell.open_list(list.clone(), library.clone(), cx)),
        )
        .child("See all")
        .child(icon(IconName::ArrowRight, 14.));
    let heading = div()
        .h(px(HEADING))
        .flex()
        .items_center()
        .justify_between()
        .px(px(EDGE - 10.))
        .child(
            div()
                .pl(px(10.))
                .flex()
                .items_baseline()
                .gap(px(12.))
                .child(row_heading(spec.list.heading()))
                .children(spec.caption.clone().map(|caption| {
                    div()
                        .text_size(px(13.))
                        .text_color(theme::dim())
                        .child(caption)
                })),
        )
        .children((see_all && !matches!(spec.body, Body::Failed(_))).then_some(see_all_link));

    let body = match &spec.body {
        Body::Failed(why) => div().px(px(EDGE)).child(note(*why)).into_any_element(),
        Body::Wide(titles) => {
            let range = near_cards(scroll, width, WIDE, titles.len(), near);
            let name = SharedString::from(format!("home-wide-{index}"));
            let cards: Vec<_> = (0..titles.len())
                .map(|at| {
                    let id = (name.clone(), at);
                    let image = range
                        .contains(&at)
                        .then(|| shell.image(card_picture(&titles[at]), images::CARD, cx))
                        .flatten();
                    let pick = Pick::Row(Rc::clone(titles), at);
                    let offer = wide_offer(&titles[at], image, pick, WIDE, shell.a11y);
                    card(shell, id.into(), offer, cx)
                })
                .collect();
            cards_row(index, scroll, WIDE * 9. / 16. + WIDE_CAPTION, cards)
                .role(Role::List)
                .aria_label(spec.list.heading())
                .into_any_element()
        }
        Body::Posters(titles) => {
            let range = near_cards(scroll, width, ROW_POSTER, titles.len(), near);
            let name = SharedString::from(format!("home-poster-{index}"));
            let fresh = matches!(spec.list, ListKind::Latest(..));
            let cards: Vec<AnyElement> = titles
                .iter()
                .enumerate()
                .map(|(at, title)| {
                    let id = (name.clone(), at);
                    poster_card(shell, title, id, range.contains(&at), fresh, cx)
                })
                .collect();
            cards_row(index, scroll, ROW_POSTER * 1.5 + POSTER_CAPTION, cards)
                .role(Role::List)
                .aria_label(spec.list.heading())
                .into_any_element()
        }
    };
    let named = spec.list.heading();
    let caption = spec.caption.as_deref();
    div()
        .debug_selector(move || match caption {
            // The rows of the libraries share their heading.
            Some(caption) => format!("home-row {named} {caption}"),
            None => format!("home-row {named}"),
        })
        .flex()
        .flex_col()
        .gap(px(UNDER_HEADING))
        .child(heading)
        .child(body)
}

/// The number of the suggestion row, apart from the Home's own rows.
const SUGGESTION: usize = 1000;

/// A row of the Home to watch instead, under a page that holds nothing: the full list `empty`
/// (never offered back), My list or Collections (`None`). It has no "See all": a full list does
/// not open over another.
pub(super) fn suggestion_row(
    shell: &mut Shell,
    empty: Option<&ListKind>,
    scroll: &ScrollHandle,
    width: f32,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> Option<Div> {
    shell.scrolls.push(scroll.clone());
    let mut specs = rows(shell);
    specs.retain(|spec| !matches!(spec.body, Body::Failed(_)));
    let kinds: Vec<ListKind> = specs.iter().map(|spec| spec.list.clone()).collect();
    let spec = specs.swap_remove(home_page::suggested(empty, &kinds)?);
    let heading = spec.list.heading();
    Some(
        titles_row(
            shell, &spec, SUGGESTION, scroll, true, width, false, window, cx,
        )
        .debug_selector(move || format!("suggested: {heading}")),
    )
}

/// The cards of a row near enough the window for their pictures to be asked.
fn near_cards(
    scroll: &ScrollHandle,
    width: f32,
    card: f32,
    count: usize,
    near: bool,
) -> std::ops::Range<usize> {
    if !near {
        return 0..0;
    }
    home_page::cards_in_view(-f32::from(scroll.offset().x), width, card, GAP, EDGE, count)
}

/// Cards side by side, under the window's edges: the row scrolls sideways only. Its height is
/// given, so that a card without its picture yet takes the room it will.
fn cards_row<E: IntoElement>(
    index: usize,
    scroll: &ScrollHandle,
    height: f32,
    cards: Vec<E>,
) -> Stateful<Div> {
    div()
        .id(("home-row", index))
        .flex()
        .gap(px(GAP))
        .px(px(EDGE))
        .h(px(height))
        .overflow_hidden()
        .track_scroll(scroll)
        .children(cards)
}

fn poster_card(
    shell: &mut Shell,
    title: &Title,
    id: (SharedString, usize),
    near: bool,
    fresh: bool,
    cx: &mut Context<Shell>,
) -> AnyElement {
    if !near {
        // Not asked yet: the room it will take, nothing more.
        return div()
            .id(id)
            .w(px(ROW_POSTER))
            .flex_none()
            .into_any_element();
    }
    match title {
        Title::Film(film) => mixed_poster(shell, film, ROW_POSTER, id, cx).into_any_element(),
        Title::Series(series) => {
            // `fresh`: a row of Recently added.
            series_card(shell, series, ROW_POSTER, fresh, id, cx).into_any_element()
        }
        // Posters are for what a library gained or what is downloaded: never an episode.
        Title::Episode(_) => div().into_any_element(),
    }
}

/// Where a card's title is read from when it is clicked: the card holds no copy of it, which
/// would be made again at every frame.
#[derive(Clone)]
pub enum Pick {
    /// The `at`th title of a row of the Home.
    Row(Rc<[Title]>, usize),
    /// The `at`th title of the full list, which must still be `id`: the list may have been
    /// refreshed since the card was drawn.
    Listed(usize, ItemId),
}

impl Pick {
    pub fn title(&self, list: Option<&Grid<Title>>) -> Option<Title> {
        match self {
            Self::Row(titles, at) => titles.get(*at).cloned(),
            Self::Listed(at, id) => list?.film(*at).filter(|title| title.id() == id).cloned(),
        }
    }
}

/// The picture of a wide card: the backdrop, else the poster.
pub(super) fn card_picture(title: &Title) -> Option<&ImageRef> {
    match title {
        Title::Film(film) => film.backdrop.as_ref().or(film.poster.as_ref()),
        Title::Episode(episode) => episode
            .item
            .backdrop
            .as_ref()
            .or(episode.item.poster.as_ref()),
        Title::Series(series) => series.backdrop.as_ref().or(series.poster.as_ref()),
    }
}

/// A wide card: the picture, how far the viewer went, the title and a line; the pointer over the
/// picture brings a veil and a play button. A click opens the page of the title, the button
/// plays it. Neither reads the title from the card, which holds no copy of it: they read it
/// where `pick` says. `a11y`: see `card_name`.
pub(super) fn wide_offer(
    title: &Title,
    image: Option<Arc<RenderImage>>,
    pick: Pick,
    width: f32,
    a11y: bool,
) -> Offer {
    let height = width * 9. / 16.;
    let (heading, detail) = home_page::card_lines(title);
    let label = super::card_name(a11y, &heading, detail.as_deref());
    let left = home_page::time_left(title);
    let progress = home_page::progress(title);
    let shown = image.clone();
    let draw = move |layer: Stateful<Div>, _: f32| {
        let picture_box = div()
            .relative()
            .w(px(width))
            .h(px(height))
            .rounded(px(theme::RADIUS_LARGE))
            .overflow_hidden()
            .bg(theme::panel())
            .children(picture(image.clone(), theme::RADIUS_LARGE))
            .child(
                div()
                    .absolute()
                    .left_0()
                    .right_0()
                    .bottom_0()
                    .h(px(70.))
                    .bg(linear_gradient(
                        0.,
                        linear_color_stop(rgba(0x000000b3), 0.),
                        linear_color_stop(rgba(0x00000000), 1.),
                    )),
            )
            .children(progress.map(|fraction| {
                div()
                    .absolute()
                    .left(px(14.))
                    .bottom(px(14.))
                    .child(progress_bar(fraction, width - 28.))
            }))
            .child(layer);
        div()
            .w(px(width))
            .flex()
            .flex_col()
            .gap(px(UNDER_WIDE))
            .child(picture_box)
            .child(
                div()
                    .debug_selector(|| "card-caption".into())
                    .flex()
                    .flex_col()
                    .gap(px(CAPTION_GAP))
                    .child(
                        div()
                            .flex()
                            .justify_between()
                            .gap(px(12.))
                            .child(
                                caption_text(WIDE_TITLE, heading.clone())
                                    .font_weight(FontWeight::SEMIBOLD),
                            )
                            .children(left.clone().map(|left| {
                                caption_text(CAPTION_DETAIL, left)
                                    .flex_none()
                                    .text_color(theme::muted())
                            })),
                    )
                    .children(detail.clone().map(|detail| {
                        caption_text(CAPTION_DETAIL, detail).text_color(theme::dim())
                    })),
            )
    };
    Offer {
        open: Open::Pick(pick.clone()),
        image: shown,
        play: Play::Pick(pick),
        quick: None,
        draw: Rc::new(draw),
        label,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::films;
    use bobine::provider::Page;
    use gpui_kit::ElementId;

    fn titles(count: usize) -> Vec<Title> {
        films(count).into_iter().map(Title::Film).collect()
    }

    #[test]
    fn a_click_on_a_card_of_a_row_reads_its_title_from_the_row() {
        let row: Rc<[Title]> = Rc::from(titles(3));
        assert_eq!(
            Pick::Row(Rc::clone(&row), 1).title(None),
            Some(row[1].clone())
        );
        assert_eq!(Pick::Row(row, 3).title(None), None);
    }

    #[test]
    fn a_click_on_a_card_of_the_full_list_reads_its_title_from_the_list() {
        let mut grid: Grid<Title> = Grid::default();
        let all = titles(3);
        grid.loaded(
            grid.epoch(),
            0,
            Page {
                items: all.clone(),
                total: 3,
            },
        );
        let pick = |at: usize| Pick::Listed(at, all[at].id().clone());
        assert_eq!(pick(2).title(Some(&grid)), Some(all[2].clone()));
        assert_eq!(
            Pick::Listed(3, all[2].id().clone()).title(Some(&grid)),
            None
        );
        assert_eq!(pick(0).title(None), None);
    }

    #[test]
    fn a_click_on_a_card_whose_place_now_holds_another_title_opens_nothing() {
        let mut grid: Grid<Title> = Grid::default();
        let all = titles(3);
        grid.loaded(
            grid.epoch(),
            0,
            Page {
                items: all.clone(),
                total: 3,
            },
        );
        let drawn = Pick::Listed(1, all[2].id().clone());
        assert_eq!(drawn.title(Some(&grid)), None);
    }

    /// A card in a row of the Home, in the room the row keeps for it.
    struct InRow(Rc<dyn Fn() -> AnyElement>);

    impl Render for InRow {
        fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
            div().size_full().child((self.0)())
        }
    }

    /// Where the caption of `card` is drawn, and the row around it, `room` high.
    fn caption_in_room(
        room: f32,
        card: impl Fn() -> AnyElement + 'static,
        cx: &mut gpui_kit::TestAppContext,
    ) -> (
        gpui_kit::Bounds<gpui_kit::Pixels>,
        gpui_kit::Bounds<gpui_kit::Pixels>,
    ) {
        let card = Rc::new(card);
        let window = cx.add_window(move |_, _| {
            let card = Rc::clone(&card);
            InRow(Rc::new(move || {
                let card = div().id("card").flex_none().child(card());
                cards_row(0, &ScrollHandle::new(), room, vec![card])
                    .debug_selector(|| "room".into())
                    .into_any_element()
            }))
        });
        let mut visual = gpui_kit::VisualTestContext::from_window(window.into(), cx);
        visual.run_until_parked();
        let caption = visual.debug_bounds("card-caption").expect("the caption");
        let room = visual.debug_bounds("room").expect("the room");
        (caption, room)
    }

    /// Each mark of the header is at least 24 px wide to click, even the smallest dot.
    #[test]
    fn every_hero_mark_is_at_least_24_px_wide_to_click() {
        let rest = hero::Blend {
            leaving: None,
            level: 1.,
        };
        let smallest = hero::mark_width(1, 0, rest);
        assert!(
            smallest + 2. * MARK_PAD >= 24.,
            "a mark's click is {}px wide",
            smallest + 2. * MARK_PAD
        );
    }

    /// The caption under a poster of a row, and under a wide card, sits whole in the room the
    /// row keeps: its two lines take the height of their text, descenders included.
    #[gpui_kit::test]
    fn no_caption_under_any_card_is_clipped(cx: &mut gpui_kit::TestAppContext) {
        let mut film = films(1).remove(0);
        film.year = Some(2019);
        let poster = film.clone();
        let (caption, room) = caption_in_room(
            ROW_POSTER * 1.5 + POSTER_CAPTION,
            move || {
                let name = ElementId::from(("poster", 0usize));
                super::super::film_look(&poster, None, ROW_POSTER, &name, false, None, false)
                    .draw(None, 1.)
                    .into_any_element()
            },
            cx,
        );
        assert!(
            caption.bottom() <= room.bottom(),
            "the poster's caption ends at {:?}, its room at {:?}",
            caption.bottom(),
            room.bottom()
        );
        let wide = Title::Film(film);
        let (caption, room) = caption_in_room(
            WIDE * 9. / 16. + WIDE_CAPTION,
            move || {
                let pick = Pick::Row(Rc::from(vec![wide.clone()]), 0);
                let offer = wide_offer(&wide, None, pick, WIDE, false);
                (offer.draw)(div().id("layer"), 1.).into_any_element()
            },
            cx,
        );
        assert!(
            caption.bottom() <= room.bottom(),
            "the wide card's caption ends at {:?}, its room at {:?}",
            caption.bottom(),
            room.bottom()
        );
    }
}
