//! The pieces a page's shape is drawn with while it waits (`crate::shapes`): each is the element
//! the page draws, at its size, with a grey ground instead of its picture or its text.

use gpui_kit::prelude::*;
use gpui_kit::{Div, Rgba, Role, Stateful, div, px};

use super::{CAPTION_DETAIL, CAPTION_GAP, CAPTION_TITLE, UNDER_POSTER, caption_line};
use crate::theme;

/// What a screen reader hears of a page waiting, once.
pub(super) const LOADING: &str = "Loading…";

/// The grey of a shape.
pub(super) fn ground() -> Rgba {
    theme::line()
}

/// The shape of a page: `shown` of the way (nothing before the page waited a short moment),
/// said "Loading…" once to a screen reader; its pieces say nothing.
pub(super) fn frame(shown: Option<f32>) -> Stateful<Div> {
    div()
        .id("page-shape")
        .debug_selector(|| "page-shape".into())
        .role(Role::Status)
        .aria_label(LOADING)
        .size_full()
        .relative()
        .opacity(shown.unwrap_or(0.))
}

/// A picture's room.
pub(super) fn block(width: f32, height: f32, radius: f32) -> Div {
    div()
        .flex_none()
        .w(px(width))
        .h(px(height))
        .rounded(px(radius))
        .bg(ground())
}

/// A line of text `size` px high drawn at `line_height`, `width` long.
pub(super) fn text_line(width: f32, size: f32, line_height: f32) -> Div {
    div()
        .flex_none()
        .h(px(line_height))
        .flex()
        .items_center()
        .child(block(width, size, size / 2.))
}

/// A poster `width` wide and its caption, like `Look::draw`.
pub(super) fn poster(width: f32) -> Div {
    card(width, width * 1.5, UNDER_POSTER, CAPTION_TITLE).debug_selector(|| "shape-poster".into())
}

/// A picture `width` by `height` and a caption of `title` px under it, `under` apart.
pub(super) fn card(width: f32, height: f32, under: f32, title: f32) -> Div {
    div()
        .flex_none()
        .w(px(width))
        .flex()
        .flex_col()
        .gap(px(under))
        .child(block(width, height, theme::RADIUS))
        .child(
            div()
                .flex()
                .flex_col()
                .gap(px(CAPTION_GAP))
                .child(text_line(width * 0.75, title, caption_line(title)))
                .child(text_line(
                    width * 0.4,
                    CAPTION_DETAIL,
                    caption_line(CAPTION_DETAIL),
                )),
        )
}

/// As many of `card` as `room` shows side by side, `gap` apart: a row's shape, cut at the edge.
pub(super) fn in_room(room: f32, card: f32, gap: f32) -> usize {
    ((room + gap) / (card + gap)).ceil().max(1.) as usize
}

/// A row's heading, a line of `row_heading`'s 18 px.
pub(super) fn heading() -> Div {
    text_line(180., 18., 28.)
}

#[cfg(test)]
mod tests {
    use std::time::Duration;

    use bobine::provider::ItemId;
    use gpui_kit::{Bounds, Pixels, TestAppContext, VisualTestContext, WindowHandle};

    use super::super::film_detail::tests::{NARROW, bounds, drawn_at, signed_in};
    use crate::fake::{FILM, FakeServer};
    use crate::grid::{self, GAP, MARGIN};
    use crate::navigation::NavEntry;
    use crate::shell::Shell;

    const WIDE: f32 = 1440.;
    const HEIGHT: f32 = 810.;

    /// The window held on its pages' shapes, drawn once they showed.
    fn shapes_of(
        window: &WindowHandle<Shell>,
        width: f32,
        cx: &mut TestAppContext,
    ) -> &'static mut VisualTestContext {
        window
            .update(cx, |shell, _, cx| {
                shell.shapes.hold();
                cx.notify();
            })
            .unwrap();
        let visual = drawn_at(window, width, cx);
        cx.executor().advance_clock(Duration::from_millis(400));
        visual.update(|window, _| window.refresh());
        visual.run_until_parked();
        visual
    }

    fn shape(visual: &mut VisualTestContext, selector: &str) -> Bounds<Pixels> {
        bounds(visual, selector.into())
    }

    fn assert_near(got: Pixels, wanted: f32, what: &str) {
        let got = f32::from(got);
        assert!((got - wanted).abs() < 0.5, "{what}: {got}, not {wanted}");
    }

    #[gpui_kit::test]
    fn the_home_shows_its_shape_at_the_size_of_its_header_and_rows(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        let visual = shapes_of(&window, WIDE, cx);
        assert!(visual.debug_bounds("page-shape").is_some(), "no shape");
        let hero = shape(visual, "shape-hero");
        assert_near(
            hero.size.height,
            super::super::home::hero_height(HEIGHT),
            "header",
        );
        let poster = shape(visual, "shape-poster");
        assert_near(
            poster.size.width,
            super::super::film_detail::ROW_POSTER,
            "poster",
        );
    }

    #[gpui_kit::test]
    fn a_library_shows_the_shape_of_its_grid_at_the_size_of_its_posters(cx: &mut TestAppContext) {
        for width in [WIDE, NARROW] {
            let server = FakeServer::new(6, true);
            let (window, _dir) = signed_in(&server, cx);
            window
                .update(cx, |shell, _, cx| shell.select(NavEntry::Films, cx))
                .unwrap();
            cx.run_until_parked();
            let visual = shapes_of(&window, width, cx);
            let columns = grid::columns(width);
            let wanted = (width - 2. * MARGIN - GAP * (columns - 1) as f32) / columns as f32;
            let poster = shape(visual, "shape-poster");
            assert_near(poster.size.width, wanted, "poster");
            assert!(
                visual.debug_bounds("grid-heading").is_some(),
                "the heading stays"
            );
        }
    }

    #[gpui_kit::test]
    fn a_film_shows_its_shape_at_the_size_of_its_header(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        window
            .update(cx, |shell, _, cx| shell.open_film(ItemId(FILM.into()), cx))
            .unwrap();
        cx.run_until_parked();
        let visual = shapes_of(&window, WIDE, cx);
        let hero = shape(visual, "shape-hero");
        let wanted = super::super::film_detail::hero_height(HEIGHT);
        assert_near(hero.size.height, wanted, "header");
        assert!(visual.debug_bounds("film-play").is_none(), "the page shows");
    }

    #[gpui_kit::test]
    fn a_series_shows_its_shape_at_the_size_of_its_header(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        window
            .update(cx, |shell, _, cx| {
                shell.open_series(ItemId(crate::fake::SERIES.into()), cx)
            })
            .unwrap();
        cx.run_until_parked();
        let visual = shapes_of(&window, WIDE, cx);
        let hero = shape(visual, "shape-hero");
        let wanted = super::super::series_detail::hero_height(HEIGHT);
        assert_near(hero.size.height, wanted, "header");
        let still = shape(visual, "shape-still");
        assert_near(
            still.size.width,
            super::super::series_detail::STILL_WIDTH,
            "still",
        );
    }

    #[gpui_kit::test]
    fn loading_stays_for_a_screen_reader_once(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        let visual = shapes_of(&window, WIDE, cx);
        // The one node that says it is the whole page's; its pieces say nothing.
        let frame = shape(visual, "page-shape");
        assert_near(frame.size.width, WIDE, "the shape's frame");
    }

    #[gpui_kit::test]
    fn a_page_ready_within_a_short_moment_shows_no_shape(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        window
            .update(cx, |shell, _, cx| shell.open_film(ItemId(FILM.into()), cx))
            .unwrap();
        cx.run_until_parked();
        let visual = drawn_at(&window, WIDE, cx);
        assert!(visual.debug_bounds("page-shape").is_none());
        assert!(visual.debug_bounds("film-play").is_some());
    }

    #[gpui_kit::test]
    fn no_frame_is_asked_once_the_page_is_here(cx: &mut TestAppContext) {
        let server = FakeServer::new(6, true);
        let (window, _dir) = signed_in(&server, cx);
        window
            .update(cx, |shell, _, cx| shell.open_film(ItemId(FILM.into()), cx))
            .unwrap();
        cx.run_until_parked();
        drawn_at(&window, WIDE, cx);
        let shell = window.root(cx).unwrap();
        let now = cx.executor().now();
        let moving = cx.read(|cx| shell.read(cx).shapes.moving(now));
        assert!(
            !moving,
            "the page is here and the shapes still ask for frames"
        );
    }
}
