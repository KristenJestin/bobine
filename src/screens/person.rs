//! What a person took part in, reached from a search: their photo and name, then the films and
//! the series, as posters.

use bobine::provider::SeriesHit;
use bobine::requests::MediaKind;
use gpui_kit::prelude::*;
use std::rc::Rc;

use std::sync::Arc;

use gpui_kit::{
    AnyElement, Context, Div, FontWeight, IntoElement, RenderImage, ScrollHandle, Stateful, Window,
    div, px,
};

use super::card::{Offer, Open, Play, Quick};
use super::{
    UNDER_POSTER, card, card_name, kind_mark, mixed_poster, note, picture, poster_caption,
    row_heading, shapes, with_kind,
};
use crate::film_page;
use crate::home_page::PlayTarget;
use crate::images;
use crate::lists::plural;
use crate::shell::{Loadable, Shell};
use crate::theme;

const EDGE: f32 = 40.;
const POSTER: f32 = 160.;
const PHOTO: f32 = 88.;

pub fn render(shell: &mut Shell, window: &mut Window, cx: &mut Context<Shell>) -> impl IntoElement {
    let Some(page) = shell.people.last() else {
        return div().into_any_element();
    };
    let (name, photo_ref, scroll) = (page.name.clone(), page.photo.clone(), page.scroll.clone());
    let titles = match &page.titles {
        Loadable::Ready(titles) if !shell.shapes.held() => Some(Ok(titles.clone())),
        Loadable::Failed(why) => Some(Err(*why)),
        _ => None,
    };
    shell.scrolls.push(scroll.clone());
    let photo = shell.image(photo_ref.as_ref(), images::PHOTO, cx);
    // The name and the photo are here already: only the titles wait.
    let Some(titles) = titles else {
        let level = shell.shapes.wait(cx.background_executor().now());
        let width = f32::from(window.viewport_size().width);
        let section = div()
            .flex()
            .flex_col()
            .gap(px(16.))
            .child(shapes::heading())
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .gap_x(px(16.))
                    .gap_y(px(24.))
                    .children(
                        (0..shapes::in_room(width - 2. * EDGE, POSTER, 16.))
                            .map(|_| shapes::poster(POSTER)),
                    ),
            );
        return page_of(
            name,
            photo,
            &scroll,
            Some(
                shapes::text_line(120., 14., 20.)
                    .opacity(level.unwrap_or(0.))
                    .into_any_element(),
            ),
            vec![
                shapes::frame(level)
                    .h_auto()
                    .child(section)
                    .into_any_element(),
            ],
        );
    };

    let (counts, body) = match titles {
        Ok(titles) => {
            let mut sections: Vec<Div> = Vec::new();
            let counts = counts(titles.films.len(), titles.series.len());
            if !titles.films.is_empty() {
                let cards: Vec<_> = titles
                    .films
                    .iter()
                    .enumerate()
                    .map(|(index, film)| {
                        mixed_poster(shell, film, POSTER, ("person-film", index), cx)
                            .into_any_element()
                    })
                    .collect();
                sections.push(section("Movies", cards));
            }
            if !titles.series.is_empty() {
                let cards: Vec<_> = titles
                    .series
                    .iter()
                    .enumerate()
                    .map(|(index, series)| series_card(shell, series, index, cx).into_any_element())
                    .collect();
                sections.push(section("Series", cards));
            }
            if sections.is_empty() {
                sections.push(div().child(note("No titles for this person.")));
            }
            (Some(counts), sections)
        }
        Err(why) => (None, vec![div().child(note(why))]),
    };
    let counts = counts.map(|counts| {
        div()
            .text_size(px(14.))
            .text_color(theme::dim())
            .child(counts)
            .into_any_element()
    });
    let body = body
        .into_iter()
        .map(IntoElement::into_any_element)
        .collect();
    page_of(name, photo, &scroll, counts, body)
}

/// The page around its titles: the photo, the name and `counts` under it, then `body`.
fn page_of(
    name: String,
    photo: Option<Arc<RenderImage>>,
    scroll: &ScrollHandle,
    counts: Option<AnyElement>,
    body: Vec<AnyElement>,
) -> AnyElement {
    div()
        .id("person-page")
        .size_full()
        .overflow_y_scroll()
        .track_scroll(scroll)
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(32.))
                // Under the back link, itself under the pill bar.
                .pt(px(120.))
                .px(px(EDGE))
                .pb(px(64.))
                .child(
                    div()
                        .flex()
                        .items_center()
                        .gap(px(20.))
                        .child(
                            div()
                                .relative()
                                .flex_none()
                                .size(px(PHOTO))
                                .rounded_full()
                                .overflow_hidden()
                                .flex()
                                .items_center()
                                .justify_center()
                                .bg(theme::line())
                                .text_size(px(26.))
                                .font_weight(FontWeight::SEMIBOLD)
                                .text_color(theme::muted())
                                .child(film_page::initials(&name))
                                .children(picture(photo, PHOTO / 2.)),
                        )
                        .child(
                            div()
                                .flex()
                                .flex_col()
                                .gap(px(6.))
                                .child(
                                    div()
                                        .text_size(px(28.))
                                        .font_weight(FontWeight::SEMIBOLD)
                                        .child(name),
                                )
                                .children(counts),
                        ),
                )
                .children(body),
        )
        .into_any_element()
}

/// A heading and its titles, wrapping onto as many lines as they need.
/// `2 movies · 1 series`, under the person's name.
fn counts(films: usize, series: usize) -> String {
    format!(
        "{} · {}",
        plural(films, "movie", "movies"),
        plural(series, "series", "series")
    )
}

fn section(title: &'static str, cards: Vec<gpui_kit::AnyElement>) -> Div {
    div()
        .flex()
        .flex_col()
        .gap(px(16.))
        .child(row_heading(title))
        .child(
            div()
                .flex()
                .flex_wrap()
                .gap_x(px(16.))
                .gap_y(px(24.))
                .children(cards),
        )
}

/// A series as a poster: it opens the series page, its layer plays its next episode. A person's
/// titles do not say whether they are in the list or watched: the layer has no other button.
fn series_card(
    shell: &mut Shell,
    series: &SeriesHit,
    index: usize,
    cx: &mut Context<Shell>,
) -> Stateful<Div> {
    let image = shell.image(series.poster.as_ref(), images::POSTER, cx);
    let (title, year) = (
        series.title.clone(),
        series.year.map(|year| year.to_string()).unwrap_or_default(),
    );
    let id: gpui_kit::ElementId = ("person-series", index).into();
    // Beside the person's movies, it says it is a series, in words as in its mark.
    let label = with_kind(
        Some(MediaKind::Tv),
        card_name(
            shell.a11y,
            &title,
            (!year.is_empty()).then_some(year.as_str()),
        ),
    );
    let name = id.clone();
    let shown = image.clone();
    let draw = move |layer: Stateful<Div>, marks: f32| {
        div()
            .w(px(POSTER))
            .flex()
            .flex_col()
            .gap(px(UNDER_POSTER))
            .child(
                div()
                    .relative()
                    .w(px(POSTER))
                    .h(px(POSTER * 1.5))
                    .rounded(px(theme::RADIUS))
                    .overflow_hidden()
                    .bg(theme::panel())
                    .children(picture(image.clone(), theme::RADIUS))
                    .children(kind_mark(Some(MediaKind::Tv), &name, false, marks))
                    .child(layer),
            )
            .child(poster_caption(title.clone(), year.clone()))
    };
    let offer = Offer {
        open: Open::Series(series.id.clone(), None),
        image: shown,
        play: Play::Target(PlayTarget::Series(series.id.clone())),
        // A series found through one of the person's episodes says nothing of its state.
        quick: series
            .favourite
            .zip(series.watched)
            .map(|(in_list, watched)| Quick::new(&shell.marks, &series.id, true, in_list, watched)),
        draw: Rc::new(draw),
        label,
    };
    card(shell, id, offer, cx)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_count_of_a_person_page_says_2_movies() {
        assert_eq!(counts(2, 1), "2 movies · 1 series");
        assert_eq!(counts(1, 0), "1 movie · 0 series");
    }
}
