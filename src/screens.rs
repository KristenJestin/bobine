//! The screens, and the pieces several of them show: posters, the rows under a heading, the
//! messages of a page that is loading or failed.

mod card;
mod collection_detail;
mod discover;
pub mod downloads;
mod film_detail;
pub mod help;
mod home;
mod home_list;
mod library;
mod lists;
mod login;
mod person;
pub mod player;
pub mod playlist;
mod request;
pub mod search;
mod seerr_collection;
mod series_detail;
pub mod settings;
mod shapes;
pub mod skip;
pub mod stats;
mod watchlist;
#[cfg(test)]
pub use watchlist::TILE_HEIGHT as WATCHLIST_TILE_HEIGHT;

pub use card::{Card, Cards, Offer, Open, Play, Quick, open_card, play_card};
#[cfg(test)]
pub use film_detail::{FILM_TRAILER, SERIES_TRAILER};
pub use home::pill as notice_pill;
pub use home::{HeroView, Leaving};
#[cfg(test)]
pub use request::REQUEST_TRAILER;
pub use series_detail::up_next_card;

use std::rc::Rc;
use std::sync::Arc;
use std::time::Instant;

use bobine::provider::{Favourite, Film, ItemId, Series};
use bobine::requests::MediaKind;
use gpui_kit::prelude::*;
use gpui_kit::{
    AnyElement, Context, Div, ElementId, FontWeight, IntoElement, ObjectFit, RenderImage,
    SharedString, Stateful, Window, div, img, px, rgba,
};

use crate::film_page;
use crate::home_page::PlayTarget;
use crate::icons::{IconName, icon, with_stars};
use crate::images;
use crate::navigation::Screen;
use crate::poster_actions::Marks;
use crate::series_page;
use crate::shell::Shell;
use crate::theme;
use crate::watchlist::Shown;

/// The widest a row of a list or an episode may be: past it, a title and its buttons would be a
/// whole screen apart.
pub(crate) const CONTENT_WIDTH: f32 = 1000.;

pub fn render(
    shell: &mut Shell,
    screen: Screen,
    window: &mut Window,
    cx: &mut Context<Shell>,
) -> AnyElement {
    match screen {
        Screen::Login => login::render(shell, window, cx).into_any_element(),
        Screen::Home => home::render(shell, window, cx).into_any_element(),
        Screen::Library => library::render(shell, window, cx).into_any_element(),
        Screen::FilmDetail => film_detail::render(shell, window, cx).into_any_element(),
        Screen::Person => person::render(shell, window, cx).into_any_element(),
        Screen::Player => player::empty(cx).into_any_element(),
        Screen::Series => library::render_series(shell, window, cx).into_any_element(),
        Screen::SeriesDetail => series_detail::render(shell, window, cx).into_any_element(),
        Screen::HomeList => home_list::render(shell, window, cx).into_any_element(),
        Screen::Collections => lists::render_collections(shell, window, cx).into_any_element(),
        Screen::CollectionDetail => collection_detail::render(shell, window, cx).into_any_element(),
        Screen::MyList => lists::render_lists(shell, window, cx).into_any_element(),
        Screen::Favorites => lists::render_my_list(shell, window, cx).into_any_element(),
        Screen::Playlist => playlist::render(shell, window, cx).into_any_element(),
        Screen::Watchlist => watchlist::render(shell, window, cx).into_any_element(),
        Screen::Settings => settings::render(shell, window, cx).into_any_element(),
        Screen::Stats => stats::render(shell, window, cx).into_any_element(),
        Screen::Discover => discover::render(shell, window, cx).into_any_element(),
        Screen::Request => request::render(shell, window, cx).into_any_element(),
        Screen::SeerrCollection => seerr_collection::render(shell, window, cx).into_any_element(),
        Screen::Downloads => downloads::render(shell, window, cx).into_any_element(),
    }
}

/// The frame of a screen with only a few things to show: centred.
fn centered() -> Div {
    div()
        .size_full()
        .flex()
        .flex_col()
        .items_center()
        .justify_center()
        .gap(px(14.))
}

/// The whole body of a screen with nothing else to offer.
fn empty_screen(title: &'static str) -> impl IntoElement {
    centered().child(
        div()
            .text_size(px(28.))
            .font_weight(FontWeight::SEMIBOLD)
            .child(title),
    )
}

/// A line of a page: loading, empty, or what went wrong.
fn note(text: impl Into<gpui_kit::SharedString>) -> Div {
    div()
        .flex()
        .items_center()
        .gap(px(8.))
        .text_size(px(13.))
        .text_color(theme::dim())
        .child(div().size(px(7.)).rounded_full().bg(theme::accent()))
        .child(text.into())
}

/// A row's heading: `Continue watching`, `Cast`, `Similar titles`.
fn row_heading(title: impl Into<gpui_kit::SharedString>) -> Div {
    div()
        .text_size(px(18.))
        .font_weight(FontWeight::SEMIBOLD)
        .child(title.into())
}

/// An image filling its box, once it is here; the box's own colour until then. The box does
/// not clip its children to its rounded corners: the image is rounded by `radius` itself.
fn picture(image: Option<Arc<RenderImage>>, radius: f32) -> Option<AnyElement> {
    image.map(|image| {
        img(image)
            .rounded(px(radius))
            .absolute()
            .inset_0()
            .size_full()
            .object_fit(ObjectFit::Cover)
            .into_any_element()
    })
}

/// A small dark pill over a poster.
fn badge(text: impl Into<gpui_kit::SharedString>) -> Div {
    let text: gpui_kit::SharedString = text.into();
    div()
        .px(px(7.))
        .py(px(3.))
        .rounded(px(6.))
        .bg(rgba(0x09090acc))
        .text_size(px(11.))
        .font_weight(FontWeight::SEMIBOLD)
        .child(with_stars(&text, 11.))
}

/// What a poster shows top right.
#[derive(Clone)]
enum Corner {
    Nothing,
    /// A check: the film is watched.
    Watched,
    /// How many episodes are left to watch.
    Count(String),
}

/// The heart of a favourite and the bookmark of a title of the watchlist (#363), in the bottom
/// right corner of a poster's picture: the rating is top left, the other corner's mark top right,
/// and the kind bottom left.
#[derive(Clone, Copy, Default)]
struct Pins {
    heart: bool,
    bookmark: bool,
}

/// Between a poster's bottom and its pins, and its kind: above its progress line when it has one.
const PINS_BOTTOM: f32 = 8.;
const PINS_OVER_PROGRESS: f32 = 16.;

/// The mark of the poster `id` that says, bottom left, whether it is a movie or a series (#386),
/// as the phone's does: on the pins' line, `raised` with them above a progress line, showing
/// `level` of the way as the poster's other marks do. Nothing when the kind is not known.
fn kind_mark(kind: Option<MediaKind>, id: &ElementId, raised: bool, level: f32) -> Option<Div> {
    let kind = kind.filter(|_| level > 0.)?;
    let (name, mark) = match kind {
        MediaKind::Movie => (IconName::Movie, "movie-mark"),
        MediaKind::Tv => (IconName::Television, "series-mark"),
    };
    // A rounded square, not a disc: it reads apart from the pins, in their dark fill.
    Some(
        div()
            .debug_selector(|| format!("{mark} {id}"))
            .absolute()
            .left(px(8.))
            .bottom(px(if raised {
                PINS_OVER_PROGRESS
            } else {
                PINS_BOTTOM
            }))
            .size(px(22.))
            .rounded(px(6.))
            .flex()
            .items_center()
            .justify_center()
            .bg(rgba(0x09090acc))
            .text_color(theme::text())
            .opacity(level)
            .child(icon(name, 13.)),
    )
}

/// The card's name for assistive technology with its kind after it, where its poster wears the
/// mark: "Movie" or "Series", before what its pins say.
fn with_kind(kind: Option<MediaKind>, label: Option<SharedString>) -> Option<SharedString> {
    match (label, kind) {
        (Some(label), Some(MediaKind::Movie)) => Some(format!("{label}, Movie").into()),
        (Some(label), Some(MediaKind::Tv)) => Some(format!("{label}, Series").into()),
        (label, _) => label,
    }
}

impl Pins {
    /// The pins of the poster `id`, showing `level` of the way as the poster's other marks do;
    /// `raised` above a progress line.
    fn corner(self, id: &ElementId, raised: bool, level: f32) -> Option<Div> {
        if !(self.heart || self.bookmark) || level <= 0. {
            return None;
        }
        // A small dark disc, filled as the rating is, around a light icon.
        let disc = |name: IconName| {
            div()
                .size(px(22.))
                .rounded_full()
                .flex()
                .items_center()
                .justify_center()
                .bg(rgba(0x09090acc))
                .child(icon(name, 12.))
        };
        Some(
            div()
                .absolute()
                .right(px(8.))
                .bottom(px(if raised {
                    PINS_OVER_PROGRESS
                } else {
                    PINS_BOTTOM
                }))
                .flex()
                .gap(px(4.))
                .opacity(level)
                .when(self.bookmark, |pins| {
                    pins.child(
                        disc(IconName::Bookmark)
                            .debug_selector(|| format!("bookmark-mark {id}"))
                            .text_color(theme::text()),
                    )
                })
                .when(self.heart, |pins| {
                    // The colour of "Favorite" pressed.
                    pins.child(
                        disc(IconName::Heart)
                            .debug_selector(|| format!("heart-mark {id}"))
                            .text_color(theme::accent()),
                    )
                }),
        )
    }

    /// The card's name for assistive technology, with what its pins say after it, as the
    /// phone's do.
    fn said(self, label: Option<SharedString>) -> Option<SharedString> {
        label.map(|label| {
            let mut said = label.to_string();
            if self.heart {
                said.push_str(", Favorite");
            }
            if self.bookmark {
                said.push_str(", ");
                said.push_str(crate::watchlist::IN_WATCHLIST);
            }
            said.into()
        })
    }
}

/// What the posters of a page show beyond their picture, chosen by the page for all of them.
#[derive(Clone, Copy)]
struct Shows {
    /// A favourite shows its heart: not on a page of favourites, where every title has it.
    hearts: bool,
    /// A poster says whether it is a movie or a series: not on a page of one kind.
    kinds: bool,
}

impl Shows {
    /// Movies and series side by side: the Home, a person's titles, a collection.
    const MIXED: Self = Self {
        hearts: true,
        kinds: true,
    };
    /// A library's own page, the similar titles: every poster is of one kind.
    const ONE_KIND: Self = Self {
        hearts: true,
        kinds: false,
    };
    /// The favorites.
    const FAVOURITES: Self = Self {
        hearts: false,
        kinds: true,
    };
}

/// What the posters of a page know of their titles beyond what their lists say: the presses
/// since, and the watchlist as last read. Nothing here is asked of the server.
#[derive(Clone, Copy)]
struct Known<'a> {
    marks: &'a Marks,
    /// None while the watchlist is not known yet, or none is chosen: no bookmark then.
    watchlist: Option<&'a Shown>,
    shows: Shows,
}

impl<'a> Known<'a> {
    fn of(shell: &'a Shell, shows: Shows) -> Self {
        Self {
            marks: &shell.marks,
            watchlist: shell.watchlist_view.shown.as_ref(),
            shows,
        }
    }

    /// The kind a poster of `kind` says, if the page wants it said.
    fn kind(self, kind: MediaKind) -> Option<MediaKind> {
        self.shows.kinds.then_some(kind)
    }

    /// The pins of `item`, `favourite` as its heart button shows it now.
    fn pins(self, item: &ItemId, favourite: bool) -> Pins {
        Pins {
            heart: self.shows.hearts && favourite,
            bookmark: self.watchlist.is_some_and(|shown| {
                (self.marks).in_watchlist(item, crate::watchlist::holds(shown, item))
            }),
        }
    }
}

/// A poster as it is drawn, read out of its title once per draw of the page.
#[derive(Clone)]
struct Look {
    name: ElementId,
    image: Option<Arc<RenderImage>>,
    rating: Option<String>,
    corner: Corner,
    width: f32,
    /// The film of the page, in its collection.
    outlined: bool,
    /// How far the viewer went, over the foot of the poster.
    progress: Option<f32>,
    pins: Pins,
    /// Whether it is a movie or a series, bottom left (#386): none on a page of one kind.
    kind: Option<MediaKind>,
    title: String,
    caption: String,
}

impl Look {
    /// The poster, with `layer` over its picture and its marks showing `marks` of the way.
    fn draw(&self, layer: Option<Stateful<Div>>, marks: f32) -> Div {
        let width = self.width;
        div()
            .w(px(width))
            .flex()
            .flex_col()
            .gap(px(UNDER_POSTER))
            .child(
                poster_image(
                    &self.name,
                    self.image.clone(),
                    self.rating.clone(),
                    self.corner.clone(),
                    width,
                    self.outlined,
                    marks,
                )
                .children(self.progress.map(|fraction| {
                    div()
                        .debug_selector(|| format!("progress-mark {}", self.name))
                        .absolute()
                        .left(px(8.))
                        .bottom(px(8.))
                        .child(progress_bar(fraction, width - 20.))
                }))
                .children(kind_mark(
                    self.kind,
                    &self.name,
                    self.progress.is_some(),
                    marks,
                ))
                .children((self.pins).corner(&self.name, self.progress.is_some(), marks))
                .children(layer),
            )
            .child(poster_caption(self.title.clone(), self.caption.clone()))
    }
}

/// A film as the grid and the rows show it: the poster, its rating top left, a check when
/// watched, the title and the year below. `progress`: how far the viewer went, over the foot of
/// the poster.
fn film_look(
    film: &Film,
    image: Option<Arc<RenderImage>>,
    width: f32,
    name: &ElementId,
    outlined: bool,
    progress: Option<f32>,
    watched: bool,
) -> Look {
    let mut caption: Vec<String> = film.year.iter().map(i32::to_string).collect();
    if outlined {
        caption.push("this movie".into());
    }
    Look {
        name: name.clone(),
        image,
        rating: film_page::rating(film),
        corner: if watched {
            Corner::Watched
        } else {
            Corner::Nothing
        },
        width,
        outlined,
        progress,
        pins: Pins::default(),
        kind: None,
        title: film.title.clone(),
        caption: caption.join(" · "),
    }
}

/// A series as its grid and rows show it: like a film, with the episodes left to watch top
/// right (a check once all are watched) and its years below. `fresh` is for the Recently added
/// row, where a season handed for its series says which one is new.
fn series_look(
    series: &Series,
    image: Option<Arc<RenderImage>>,
    width: f32,
    name: &ElementId,
    watched: bool,
    fresh: bool,
) -> Look {
    Look {
        name: name.clone(),
        image,
        rating: series
            .community_rating
            .map(|rating| format!("★ {rating:.1}")),
        corner: if watched {
            Corner::Watched
        } else {
            series_page::badge(series).map_or(Corner::Nothing, Corner::Count)
        },
        width,
        outlined: false,
        progress: None,
        pins: Pins::default(),
        kind: None,
        title: series.title.clone(),
        caption: series_page::card_detail(series, fresh).unwrap_or_default(),
    }
}

/// A card's name for assistive technology, "title, year", built only while one listens
/// (`a11y`).
fn card_name(a11y: bool, heading: &str, detail: Option<&str>) -> Option<SharedString> {
    a11y.then(|| match detail {
        Some(detail) => format!("{heading}, {detail}").into(),
        None => heading.to_owned().into(),
    })
}

/// The card of a film poster: a click opens the film, its layer plays it, puts it in the list
/// and marks it watched. `a11y`: see `card_name`.
fn film_offer(
    known: Known,
    film: &Film,
    image: Option<Arc<RenderImage>>,
    width: f32,
    name: &ElementId,
    with_progress: bool,
    a11y: bool,
) -> Offer {
    let quick = Quick::new(known.marks, &film.id, false, film.favourite, film.watched);
    let progress = with_progress.then(|| known.marks.progress(film)).flatten();
    let pins = known.pins(&film.id, quick.my_list.now);
    let kind = known.kind(MediaKind::Movie);
    let look = Look {
        pins,
        kind,
        ..film_look(
            film,
            image.clone(),
            width,
            name,
            false,
            progress,
            quick.watched.now,
        )
    };
    Offer {
        open: Open::Film(film.id.clone()),
        image,
        play: Play::Target(PlayTarget::Film(film.id.clone())),
        quick: Some(quick),
        draw: Rc::new(move |layer, marks| look.draw(Some(layer), marks)),
        label: pins.said(with_kind(
            kind,
            card_name(
                a11y,
                &film.title,
                film.year.map(|year| year.to_string()).as_deref(),
            ),
        )),
    }
}

/// The card of a series poster: a click opens the series (on its new season, for a card of
/// one), its layer plays its next episode, puts it in the list and marks all of it watched. A
/// card of a new season, or of a lone episode, does not know whether its series is in the list
/// or watched: it has no button for them, nor a heart. `a11y`: see `card_name`.
fn series_offer(
    known: Known,
    series: &Series,
    image: Option<Arc<RenderImage>>,
    width: f32,
    name: &ElementId,
    fresh: bool,
    a11y: bool,
) -> Offer {
    let quick = series
        .favourite
        .zip(series.watched)
        .map(|(in_list, watched)| Quick::new(known.marks, &series.id, true, in_list, watched));
    let watched = quick.as_ref().is_some_and(|quick| quick.watched.now);
    let favourite = quick.as_ref().is_some_and(|quick| quick.my_list.now);
    let pins = known.pins(&series.id, favourite);
    let kind = known.kind(MediaKind::Tv);
    let look = Look {
        pins,
        kind,
        ..series_look(series, image.clone(), width, name, watched, fresh)
    };
    Offer {
        image,
        open: Open::Series(
            series.id.clone(),
            series.season.as_ref().map(|season| season.id.clone()),
        ),
        play: Play::Target(PlayTarget::Series(series.id.clone())),
        quick,
        draw: Rc::new(move |layer, marks| look.draw(Some(layer), marks)),
        label: pins.said(with_kind(
            kind,
            card_name(a11y, &series.title, series_page::years(series).as_deref()),
        )),
    }
}

/// The id of the card `id` in the tree of assistive technology. It holds the title the card
/// stands for, not only its place: another title in the same place is another node, not the
/// same one renamed.
fn card_node(id: &ElementId, open: &Open) -> ElementId {
    match open.media() {
        Some(media) => ElementId::from((id.clone(), media)),
        None => id.clone(),
    }
}

/// The card `id`, a view of its own, in its place on the page.
fn card(shell: &mut Shell, id: ElementId, offer: Offer, cx: &mut Context<Shell>) -> Stateful<Div> {
    let node = card_node(&id, &offer.open);
    let view = shell.card(&id, offer, cx);
    div().id(node).flex_none().child(view)
}

/// How a film poster is drawn.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Poster {
    /// On a page of one kind, a library's or the similar titles: it does not say it is a movie.
    Plain,
    /// Among series, as on the Home: it says it is a movie.
    Mixed,
    /// The film of the page, in its collection, which opens nothing.
    Outlined,
    /// With how far the viewer went, over its foot.
    Started,
    /// On a page of favourites, where every title has the heart: none shows it.
    Favourite,
}

/// A film poster on a page of one kind; `outlined`: the film of the page, in its collection,
/// which opens nothing.
fn poster(
    shell: &mut Shell,
    film: &Film,
    width: f32,
    id: impl Into<ElementId>,
    outlined: bool,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let kind = if outlined {
        Poster::Outlined
    } else {
        Poster::Plain
    };
    film_card(shell, film, width, id, kind, cx)
}

/// A film poster among series: the Home's rows, a person's titles.
fn mixed_poster(
    shell: &mut Shell,
    film: &Film,
    width: f32,
    id: impl Into<ElementId>,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    film_card(shell, film, width, id, Poster::Mixed, cx)
}

/// A film with, over the foot of its poster, how far the viewer went when it is started.
fn started_poster(
    shell: &mut Shell,
    film: &Film,
    width: f32,
    id: impl Into<ElementId>,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    film_card(shell, film, width, id, Poster::Started, cx)
}

/// A favourite as a poster of a page of favourites: no heart, every title there has it.
fn favourite_poster(
    shell: &mut Shell,
    favourite: &Favourite,
    width: f32,
    (film, series): (&'static str, &'static str),
    at: usize,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    match favourite {
        Favourite::Film(item) => film_card(shell, item, width, (film, at), Poster::Favourite, cx),
        Favourite::Series(item) => series_card_of(
            shell,
            item,
            width,
            false,
            Shows::FAVOURITES,
            (series, at),
            cx,
        ),
    }
}

fn film_card(
    shell: &mut Shell,
    film: &Film,
    width: f32,
    id: impl Into<ElementId>,
    kind: Poster,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let image = shell.image(film.poster.as_ref(), images::POSTER, cx);
    let id = id.into();
    if kind == Poster::Outlined {
        // It opens nothing and plays nothing.
        let look = film_look(film, image, width, &id, true, None, film.watched);
        return div().id(id).flex_none().child(look.draw(None, 1.));
    }
    let a11y = shell.a11y;
    let shows = match kind {
        Poster::Plain | Poster::Outlined => Shows::ONE_KIND,
        // A collection may hold series.
        Poster::Mixed | Poster::Started => Shows::MIXED,
        Poster::Favourite => Shows::FAVOURITES,
    };
    let known = Known::of(shell, shows);
    let offer = film_offer(
        known,
        film,
        image,
        width,
        &id,
        kind == Poster::Started,
        a11y,
    );
    card(shell, id, offer, cx)
}

/// A series poster on a page of one kind, a library's or the similar series: it does not say it
/// is a series.
fn series_poster(
    shell: &mut Shell,
    series: &Series,
    width: f32,
    id: impl Into<ElementId>,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    series_card_of(shell, series, width, false, Shows::ONE_KIND, id, cx)
}

/// A series poster among movies, as on the Home; `fresh`: see `series_look`.
fn series_card(
    shell: &mut Shell,
    series: &Series,
    width: f32,
    fresh: bool,
    id: impl Into<ElementId>,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    series_card_of(shell, series, width, fresh, Shows::MIXED, id, cx)
}

/// A series poster, showing what its page `shows`.
fn series_card_of(
    shell: &mut Shell,
    series: &Series,
    width: f32,
    fresh: bool,
    shows: Shows,
    id: impl Into<ElementId>,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let image = shell.image(series.poster.as_ref(), images::POSTER, cx);
    let id = id.into();
    let offer = series_offer(
        Known::of(shell, shows),
        series,
        image,
        width,
        &id,
        fresh,
        shell.a11y,
    );
    card(shell, id, offer, cx)
}

/// The picture of the poster `id`, with its marks showing `marks` of the way.
fn poster_image(
    id: &ElementId,
    image: Option<Arc<RenderImage>>,
    rating: Option<String>,
    corner: Corner,
    width: f32,
    outlined: bool,
    marks: f32,
) -> Div {
    let round = |child: Div| {
        child
            .absolute()
            .top(px(8.))
            .right(px(8.))
            .h(px(22.))
            .min_w(px(22.))
            .rounded_full()
            .flex()
            .items_center()
            .justify_center()
            .bg(theme::accent())
            .text_color(theme::background())
            .opacity(marks)
    };
    // Hidden, the marks are not drawn at all.
    let (rating, corner) = if marks > 0. {
        (rating, corner)
    } else {
        (None, Corner::Nothing)
    };
    div()
        .relative()
        .w(px(width))
        .h(px(width * 1.5))
        .rounded(px(theme::RADIUS))
        .overflow_hidden()
        .bg(theme::panel())
        .border_2()
        .border_color(if outlined {
            theme::text()
        } else {
            rgba(0x00000000)
        })
        .children(picture(image, theme::RADIUS))
        .children(rating.map(|rating| {
            badge(rating)
                .debug_selector(|| format!("rating-mark {id}"))
                .absolute()
                .top(px(8.))
                .left(px(8.))
                .opacity(marks)
        }))
        .children(match corner {
            Corner::Nothing => None,
            Corner::Watched => Some(
                round(div())
                    .debug_selector(|| format!("watched-mark {id}"))
                    .child(icon(IconName::Check, 13.)),
            ),
            Corner::Count(count) => Some(
                round(div())
                    .debug_selector(|| format!("count-mark {id}"))
                    .px(px(7.))
                    .text_size(px(12.))
                    .font_weight(FontWeight::BOLD)
                    .child(count),
            ),
        })
}

/// The text sizes of a card's caption: its title, and the line under it.
const CAPTION_TITLE: f32 = 13.;
const CAPTION_DETAIL: f32 = 12.;
/// Between the two lines of a caption.
const CAPTION_GAP: f32 = 2.;
/// Between a card's picture and its caption: a poster's, and a wide card's.
const UNDER_POSTER: f32 = 8.;
const UNDER_WIDE: f32 = 10.;

/// The height of a line of caption text of `size`, descenders included: the lines are drawn at
/// it and the rows keep room from it, so the room is the text's whatever its size.
const fn caption_line(size: f32) -> f32 {
    (size * 1.4).ceil()
}

/// The height of a caption whose title is `title` px: its two lines and the gap between.
const fn caption_height(title: f32) -> f32 {
    caption_line(title) + CAPTION_GAP + caption_line(CAPTION_DETAIL)
}

/// A line of a card's caption, cut with an ellipsis rather than wrapped: a caption is two lines.
fn caption_text(size: f32, text: impl IntoElement) -> Div {
    div()
        .text_size(px(size))
        .line_height(px(caption_line(size)))
        .truncate()
        .child(text)
}

fn poster_caption(title: String, caption: String) -> Div {
    div()
        .debug_selector(|| "card-caption".into())
        .flex()
        .flex_col()
        .gap(px(CAPTION_GAP))
        .child(caption_text(CAPTION_TITLE, title).font_weight(FontWeight::SEMIBOLD))
        .child(caption_text(CAPTION_DETAIL, caption).text_color(theme::dim()))
}

/// What has been done of a bar: the brand's coral, sized and shaped by the bar around it.
fn progress_fill() -> Div {
    div().bg(theme::brand())
}

/// A thin bar: how far the viewer went.
fn progress_bar(fraction: f32, width: f32) -> Div {
    div()
        .w(px(width))
        .h(px(3.))
        .rounded_full()
        .bg(rgba(0xffffff33))
        .child(bar_fill(fraction, width))
}

/// The done part of a bar of `width`: the share `fraction` of it, in the brand's coral.
fn bar_fill(fraction: f32, width: f32) -> Div {
    progress_fill()
        .h_full()
        .w(px(width * fraction.clamp(0., 1.)))
        .rounded_full()
}

/// The mark of a page whose server cannot be reached (#361), `side` wide, `key` naming its page:
/// lost, the arc empties and the ball swings, then hangs still; while the server is `asking`ed
/// again, the ball climbs back and waits.
fn lost_mark(shell: &mut Shell, key: &str, asking: bool, side: f32, window: &mut Window) -> Div {
    let seconds = shell
        .reel
        .seconds(&format!("{key} lost {asking}"), Instant::now());
    if seconds.is_some_and(|seconds| crate::reel::unreachable_moves(asking, seconds)) {
        window.request_animation_frame();
    }
    crate::reel::mark(&crate::reel::unreachable_pose(asking, seconds), side)
}

#[cfg(test)]
mod tests {
    use bobine::provider::ItemId;

    use super::*;

    #[test]
    fn a_title_replacing_another_in_the_same_place_is_another_node() {
        let place = ElementId::from(("home-list-card", 3usize));
        let node = |title: &str| card_node(&place, &Open::Film(ItemId(title.into())));
        assert_ne!(node("film-a"), node("film-b"));
        assert_eq!(node("film-a"), node("film-a"));
        // The same title in two places is two nodes: ids stay unique on a page.
        let other = ElementId::from(("home-list-card", 4usize));
        assert_ne!(
            node("film-a"),
            card_node(&other, &Open::Film(ItemId("film-a".into())))
        );
    }

    #[test]
    fn the_heart_and_the_bookmark_are_read_out_with_the_title() {
        let name = || card_name(true, "Station Nord", Some("2023"));
        let said = |heart, bookmark| Pins { heart, bookmark }.said(name());
        assert_eq!(
            said(true, true).as_deref(),
            Some("Station Nord, 2023, Favorite, In your watchlist")
        );
        assert_eq!(
            said(true, false).as_deref(),
            Some("Station Nord, 2023, Favorite")
        );
        assert_eq!(
            said(false, true).as_deref(),
            Some("Station Nord, 2023, In your watchlist")
        );
        assert_eq!(said(false, false).as_deref(), Some("Station Nord, 2023"));
        // Nothing is said while no assistive technology listens.
        assert_eq!(
            Pins {
                heart: true,
                bookmark: true
            }
            .said(card_name(false, "Station Nord", None)),
            None
        );
    }

    #[test]
    fn the_kind_is_read_out_once_after_the_title_and_before_the_heart() {
        let name = || card_name(true, "Station Nord", Some("2023"));
        assert_eq!(
            with_kind(Some(MediaKind::Movie), name()).as_deref(),
            Some("Station Nord, 2023, Movie")
        );
        let heart = Pins {
            heart: true,
            bookmark: false,
        };
        assert_eq!(
            heart
                .said(with_kind(Some(MediaKind::Tv), name()))
                .as_deref(),
            Some("Station Nord, 2023, Series, Favorite")
        );
        // A poster that wears no mark says no kind.
        assert_eq!(
            with_kind(None, name()).as_deref(),
            Some("Station Nord, 2023")
        );
        // Nothing is said while no assistive technology listens.
        assert_eq!(
            with_kind(
                Some(MediaKind::Movie),
                card_name(false, "Station Nord", None)
            ),
            None
        );
    }

    #[test]
    fn a_poster_whose_kind_is_not_known_wears_no_kind_mark() {
        let id = ElementId::from(("poster", 0usize));
        assert!(kind_mark(None, &id, false, 1.).is_none());
        assert!(
            kind_mark(Some(MediaKind::Movie), &id, false, 1.).is_some(),
            "a movie wears no kind mark"
        );
        assert!(
            kind_mark(Some(MediaKind::Tv), &id, true, 1.).is_some(),
            "a series wears no kind mark"
        );
        // Hidden under the pointer, as the other marks are, it is not drawn at all.
        assert!(kind_mark(Some(MediaKind::Movie), &id, false, 0.).is_none());
    }

    /// A poster drawn alone in a window, with no layer over it.
    struct Alone(Look);

    impl gpui_kit::Render for Alone {
        fn render(&mut self, _: &mut Window, _: &mut Context<Self>) -> impl IntoElement {
            div().size_full().child(self.0.draw(None, 1.))
        }
    }

    #[gpui_kit::test]
    fn a_favourite_of_the_watchlist_being_watched_shows_its_four_marks_apart_on_the_narrowest_poster(
        cx: &mut gpui_kit::TestAppContext,
    ) {
        let film = crate::fake::films(1).remove(0);
        let name = ElementId::from(("poster", 0usize));
        // The rows' posters are the narrowest that wear the mark, as narrow as the grid's.
        let look = Look {
            pins: Pins {
                heart: true,
                bookmark: true,
            },
            kind: Some(MediaKind::Movie),
            ..film_look(
                &film,
                None,
                film_detail::ROW_POSTER,
                &name,
                false,
                Some(0.4),
                false,
            )
        };
        let window = cx.add_window(move |_, _| Alone(look));
        let mut visual = gpui_kit::VisualTestContext::from_window(window.into(), cx);
        visual.run_until_parked();
        let mut at = |selector: &'static str| {
            visual
                .debug_bounds(selector)
                .unwrap_or_else(|| panic!("{selector} was not drawn"))
        };
        let kind = at("movie-mark poster-0");
        let progress = at("progress-mark poster-0");
        let heart = at("heart-mark poster-0");
        let bookmark = at("bookmark-mark poster-0");
        let apart = |a: &gpui_kit::Bounds<gpui_kit::Pixels>,
                     b: &gpui_kit::Bounds<gpui_kit::Pixels>| {
            a.right() <= b.left()
                || b.right() <= a.left()
                || a.bottom() <= b.top()
                || b.bottom() <= a.top()
        };
        let marks = [
            ("the kind", kind),
            ("the progress line", progress),
            ("the heart", heart),
            ("the bookmark", bookmark),
        ];
        for (index, (one, a)) in marks.iter().enumerate() {
            for (other, b) in &marks[index + 1..] {
                assert!(apart(a, b), "{one} is over {other}: {a:?}, {b:?}");
            }
        }
        assert!(
            kind.bottom() <= progress.top(),
            "the kind is not above the progress line: {kind:?}, {progress:?}"
        );
        assert!(
            kind.right() <= bookmark.left() && kind.left() <= progress.left(),
            "the kind is not bottom left: {kind:?}, {bookmark:?}"
        );
        assert_eq!(
            kind.bottom(),
            heart.bottom(),
            "the kind does not stand on the pins' line"
        );
    }

    #[test]
    fn every_progress_bar_is_filled_with_the_brand_coral() {
        let mut fill = bar_fill(0.5, 100.);
        let mut coral = div().bg(theme::brand());
        assert_eq!(
            format!("{:?}", fill.style().background),
            format!("{:?}", coral.style().background)
        );
    }
}
