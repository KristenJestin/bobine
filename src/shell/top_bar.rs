//! The desktop's top bar (#383): Back, the pages and the tools, three capsules at the top of every
//! page, measured where they are drawn.

use std::sync::Arc;

use bobine::provider::ItemId;
use gpui_kit::{
    Bounds, Context, Modifiers, Pixels, TestAppContext, VisualTestContext, WindowHandle, px, size,
};

use crate::fake::{FILM, FakeServer, SERIES};
use crate::navigation::{NavEntry, Screen};
use crate::shell::Shell;

/// The pages' entries a window without a request server shows.
const ENTRIES: [&str; 5] = [
    "nav Home",
    "nav Movies",
    "nav Series",
    "nav Collections",
    "nav Lists",
];
const TOOLS: [&str; 3] = ["nav-search", "nav Downloads", "nav-account"];

fn signed_in(cx: &mut TestAppContext) -> WindowHandle<Shell> {
    let server = FakeServer::new(6, true);
    let connector: Arc<dyn bobine::provider::Connector> = Arc::new(server);
    let window = cx.add_window(|_, cx| {
        crate::keys::bind(cx);
        Shell::new(
            None,
            Box::new(move || Ok(connector)),
            None,
            Arc::new(crate::fake::MemoryKeyring::default()),
            cx,
        )
    });
    cx.run_until_parked();
    window
}

/// The window as drawn now, with whatever still moves where it is at this instant.
fn drawn(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> &'static mut VisualTestContext {
    let visual = VisualTestContext::from_window((*window).into(), cx).into_mut();
    visual.run_until_parked();
    visual
}

/// Back's move and the page's slide go by the real clock: drawn again once both are over.
fn settled(visual: &mut VisualTestContext) {
    std::thread::sleep(crate::motion::curtain() + crate::motion::page());
    visual.update(|window, _| window.refresh());
    visual.run_until_parked();
}

fn bounds(visual: &mut VisualTestContext, selector: &'static str) -> Bounds<Pixels> {
    visual
        .debug_bounds(selector)
        .unwrap_or_else(|| panic!("{selector} was not drawn"))
}

fn click(visual: &mut VisualTestContext, selector: &'static str) {
    let at = bounds(visual, selector).center();
    visual.simulate_mouse_move(at, None, Modifiers::none());
    visual.simulate_click(at, Modifiers::none());
    visual.run_until_parked();
}

fn screen(window: &WindowHandle<Shell>, cx: &mut TestAppContext) -> Screen {
    window
        .update(cx, |shell, _, _| shell.navigator.current())
        .unwrap()
}

fn go(
    window: &WindowHandle<Shell>,
    cx: &mut TestAppContext,
    to: fn(&mut Shell, &mut Context<Shell>),
) {
    window.update(cx, |shell, _, cx| to(shell, cx)).unwrap();
    cx.run_until_parked();
}

fn home(shell: &mut Shell, cx: &mut Context<Shell>) {
    shell.select(NavEntry::Home, cx);
}

fn film(shell: &mut Shell, cx: &mut Context<Shell>) {
    shell.open_film(ItemId(FILM.into()), cx);
}

/// The same, to a fraction of a pixel.
fn near(a: f32, b: f32) -> bool {
    (a - b).abs() < 0.5
}

fn same_place(a: Bounds<Pixels>, b: Bounds<Pixels>) -> bool {
    near(f32::from(a.left()), f32::from(b.left()))
        && near(f32::from(a.top()), f32::from(b.top()))
        && near(f32::from(a.size.width), f32::from(b.size.width))
        && near(f32::from(a.size.height), f32::from(b.size.height))
}

fn inside(inner: Bounds<Pixels>, outer: Bounds<Pixels>) -> bool {
    inner.left() >= outer.left()
        && inner.right() <= outer.right()
        && inner.top() >= outer.top()
        && inner.bottom() <= outer.bottom()
}

/// 52 px high, 18 px from the top of the window.
fn floats_at_the_top(capsule: Bounds<Pixels>) -> bool {
    near(f32::from(capsule.top()), 18.) && near(f32::from(capsule.size.height), 52.)
}

#[gpui_kit::test]
fn a_root_page_shows_the_pages_and_the_tools_and_no_back(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    let roots: [fn(&mut Shell, &mut Context<Shell>); 2] =
        [home, |shell, cx| shell.select(NavEntry::Films, cx)];
    for root in roots {
        go(&window, cx, root);
        let visual = drawn(&window, cx);
        settled(visual);
        let at = screen(&window, cx);
        for capsule in ["pill-bar", "tool-bar"] {
            let drawn = bounds(visual, capsule);
            assert!(floats_at_the_top(drawn), "{capsule} on {at:?}: {drawn:?}");
        }
        assert!(
            visual.debug_bounds("back-link").is_none(),
            "no Back on {at:?}"
        );
    }
}

#[gpui_kit::test]
fn a_titles_page_brings_back_left_of_the_pages_and_moves_nothing(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    let visual = drawn(&window, cx);
    settled(visual);
    let (pages, tools) = (bounds(visual, "pill-bar"), bounds(visual, "tool-bar"));
    go(&window, cx, film);
    let visual = drawn(&window, cx);
    settled(visual);
    assert_eq!(screen(&window, cx), Screen::FilmDetail);
    let back = bounds(visual, "back-link");
    assert!(
        near(f32::from(back.size.width), 52.) && near(f32::from(back.size.height), 52.),
        "a round button as high as the capsules: {back:?}"
    );
    assert!(
        near(f32::from(pages.left() - back.right()), 9.),
        "9 px left of the pages: {back:?}, {pages:?}"
    );
    assert!(
        near(f32::from(back.top()), f32::from(pages.top())),
        "{back:?} at the pages' height"
    );
    assert!(
        same_place(bounds(visual, "pill-bar"), pages),
        "the pages did not move"
    );
    assert!(
        same_place(bounds(visual, "tool-bar"), tools),
        "the tools did not move"
    );
}

#[gpui_kit::test]
fn back_returns_where_the_link_did_on_every_page_that_had_it(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    let pages: [fn(&mut Shell, &mut Context<Shell>); 3] = [
        film,
        |shell, cx| shell.open_series(ItemId(SERIES.into()), cx),
        |shell, cx| shell.open_person(crate::fake::people()[0].clone(), cx),
    ];
    for open in pages {
        go(&window, cx, home);
        go(&window, cx, open);
        let opened = screen(&window, cx);
        let visual = drawn(&window, cx);
        click(visual, "back-link");
        assert_eq!(screen(&window, cx), Screen::Home, "Back from {opened:?}");
    }
}

#[gpui_kit::test]
fn from_one_page_with_back_to_another_back_does_not_come_in_again(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    go(&window, cx, film);
    let visual = drawn(&window, cx);
    settled(visual);
    let before = bounds(visual, "back-link");
    go(&window, cx, |shell, cx| {
        shell.open_person(crate::fake::people()[0].clone(), cx)
    });
    assert_eq!(screen(&window, cx), Screen::Person);
    // Drawn at once: an entrance would still be on its way, its circle smaller.
    let visual = drawn(&window, cx);
    let after = bounds(visual, "back-link");
    assert!(
        near(f32::from(after.size.width), 52.),
        "Back is whole at once: {after:?}"
    );
    assert!(
        same_place(after, before),
        "{after:?} where it was, {before:?}"
    );
}

#[gpui_kit::test]
fn back_on_a_root_page_goes_away_with_its_move_then_is_gone(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    go(&window, cx, film);
    let visual = drawn(&window, cx);
    settled(visual);
    let at = bounds(visual, "back-link").center();
    window
        .update(cx, |shell, _, cx| assert!(shell.go_back(cx)))
        .unwrap();
    let visual = drawn(&window, cx);
    assert_eq!(screen(&window, cx), Screen::Home);
    assert!(
        visual.debug_bounds("back-link").is_some(),
        "Back leaves with its move"
    );
    settled(visual);
    assert!(
        visual.debug_bounds("back-link").is_none(),
        "then it is gone"
    );
    visual.simulate_mouse_move(at, None, Modifiers::none());
    visual.simulate_click(at, Modifiers::none());
    visual.run_until_parked();
    assert_eq!(
        screen(&window, cx),
        Screen::Home,
        "a click there goes nowhere"
    );
}

#[gpui_kit::test]
fn the_tools_open_the_search_the_downloads_and_the_account_menu(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    let visual = drawn(&window, cx);
    let tools = bounds(visual, "tool-bar");
    for tool in TOOLS {
        let drawn = bounds(visual, tool);
        assert!(
            inside(drawn, tools),
            "{tool} in its capsule: {drawn:?} in {tools:?}"
        );
    }
    let search = bounds(visual, "nav-search");
    assert!(near(f32::from(search.size.width), 38.), "{search:?}");
    let account = bounds(visual, "nav-account");
    assert!(near(f32::from(account.size.width), 30.), "{account:?}");

    click(visual, "nav-search");
    let open = window
        .update(cx, |shell, _, _| shell.search_is_open())
        .unwrap();
    assert!(open, "the magnifier opens the search");
    visual.simulate_keystrokes("escape");
    // The palette fades out over the bar before the next click.
    settled(visual);

    click(visual, "nav Downloads");
    assert_eq!(screen(&window, cx), Screen::Downloads);

    let visual = drawn(&window, cx);
    click(visual, "nav-account");
    let account = bounds(visual, "nav-account");
    let line = bounds(visual, "account-settings");
    let width = visual.update(|window, _| window.viewport_size().width);
    assert!(
        line.top() > account.bottom(),
        "the menu opens under its button"
    );
    assert!(
        line.right() <= account.right() && line.right() <= width,
        "{line:?} inside the window, its right edge at the button's {account:?}"
    );
}

/// Narrow windows: the three capsules whole and inside the window, apart, the same with Back
/// as without, and every entry answers.
#[gpui_kit::test]
fn in_a_narrow_window_the_capsules_are_whole_apart_and_answer(cx: &mut TestAppContext) {
    let window = signed_in(cx);
    for width in [960., 640.] {
        let visual = drawn(&window, cx);
        visual.simulate_resize(size(px(width), px(900.)));
        go(&window, cx, home);
        let visual = drawn(&window, cx);
        settled(visual);
        let (pages, tools) = (bounds(visual, "pill-bar"), bounds(visual, "tool-bar"));
        go(&window, cx, film);
        let visual = drawn(&window, cx);
        settled(visual);
        let back = bounds(visual, "back-link");
        assert!(
            same_place(bounds(visual, "pill-bar"), pages),
            "at {width}: the pages stay"
        );
        assert!(
            same_place(bounds(visual, "tool-bar"), tools),
            "at {width}: the tools stay"
        );
        for (capsule, drawn) in [
            ("back-link", back),
            ("pill-bar", pages),
            ("tool-bar", tools),
        ] {
            assert!(
                f32::from(drawn.left()) >= 0. && f32::from(drawn.right()) <= width,
                "at {width}: {capsule} inside the window, {drawn:?}"
            );
        }
        assert!(
            back.right() <= pages.left(),
            "at {width}: {back:?} before {pages:?}"
        );
        assert!(
            pages.right() <= tools.left(),
            "at {width}: {pages:?} before {tools:?}"
        );
        for entry in ENTRIES {
            let drawn = bounds(visual, entry);
            assert!(
                inside(drawn, pages),
                "at {width}: {entry} {drawn:?} in {pages:?}"
            );
        }
        for tool in TOOLS {
            let drawn = bounds(visual, tool);
            assert!(
                inside(drawn, tools),
                "at {width}: {tool} {drawn:?} in {tools:?}"
            );
        }
        click(visual, "nav Lists");
        assert_eq!(
            screen(&window, cx),
            Screen::MyList,
            "at {width}: Lists answers"
        );
    }
}
