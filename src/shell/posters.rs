//! The buttons a poster shows under the pointer: "My list" and "Watched" change at once and ask
//! the server; a refusal puts them back and the window says so for a moment.

use std::time::Duration;

use bobine::provider::{ItemId, ProviderError};
use gpui_kit::prelude::*;
use gpui_kit::{AnyElement, App, Context, ElementId, Entity, Window};

use super::Shell;
use super::pages::Loadable;
use crate::favourite::ListPage;
use crate::navigation::Screen;
use crate::poster_actions::{self, Action};
use crate::screens::{self, Card, Offer};

/// How long a message of the window stays before it fades out.
const NOTICE_FOR: Duration = Duration::from_secs(4);

impl Shell {
    /// The card `id`, a view of its own.
    pub fn card(&mut self, id: &ElementId, offer: Offer, cx: &mut Context<Self>) -> Entity<Card> {
        self.cards.view(id, offer, cx)
    }

    /// A press on "My list" or "Watched" of a poster; `listed`: what the poster's list says.
    pub fn press_poster(
        &mut self,
        item: ItemId,
        action: Action,
        listed: bool,
        cx: &mut Context<Self>,
    ) {
        let Some(wanted) = self.marks.press(&item, action, listed) else {
            return;
        };
        cx.notify();
        let asked = item.clone();
        self.ask(
            cx,
            move |server| poster_actions::ask(server, &asked, action, wanted),
            move |shell, answer, cx| shell.poster_answered(&item, action, wanted, answer, cx),
        );
    }

    fn poster_answered(
        &mut self,
        item: &ItemId,
        action: Action,
        wanted: bool,
        answer: Result<(), ProviderError>,
        cx: &mut Context<Self>,
    ) {
        if let Err(error) = &answer {
            // An expired session brings the login back.
            self.failed(error.clone(), cx);
        }
        if let Some(said) = self.marks.answered(item, action, wanted, &answer) {
            self.show_notice(said, cx);
            return;
        }
        // The pages of the same title show the change too.
        match action {
            Action::MyList => {
                for page in &mut self.details {
                    if &page.id == item {
                        page.button().0.follow(wanted);
                    }
                }
                for page in &mut self.series_pages {
                    if &page.id == item {
                        page.button().0.follow(wanted);
                    }
                }
                if self.navigator.current() == Screen::Favorites {
                    self.load_my_list(cx);
                }
            }
            Action::Watched => {
                for page in &mut self.details {
                    if &page.id == item
                        && let Loadable::Ready(detail) = &mut page.detail
                    {
                        detail.film.watched = wanted;
                        if wanted {
                            detail.film.resume = None;
                        }
                    }
                }
            }
        }
    }

    /// Says `said` over the page for a moment, then fades it out.
    pub fn show_notice(&mut self, said: &'static str, cx: &mut Context<Self>) {
        self.notice = Some(said);
        let timer = cx.background_executor().timer(NOTICE_FOR);
        self.notice_timer = Some(cx.spawn(async move |this, cx| {
            timer.await;
            this.update(cx, |shell, cx| {
                shell.notice = None;
                cx.notify();
            })
            .ok();
        }));
        cx.notify();
    }

    /// The message of the window, over a page, as much of it as shows now.
    pub(super) fn notice_pill(
        &mut self,
        screen: Screen,
        window: &mut Window,
        cx: &App,
    ) -> Option<AnyElement> {
        // The executor's clock, which the tests drive with `advance_clock`.
        let now = cx.background_executor().now();
        // Over the player too: a command of the launcher may be refused while a movie plays.
        let wanted = self.notice.filter(|_| screen != Screen::Login);
        let drawn = self.notice_fade.follow(wanted, now);
        if self.notice_fade.moving(now) {
            window.request_animation_frame();
        }
        let (said, level) = drawn?;
        Some(screens::notice_pill(said).opacity(level).into_any_element())
    }
}

#[cfg(test)]
mod tests {
    use std::rc::Rc;
    use std::sync::Arc;
    use std::time::Instant;

    use bobine::provider::{Connector, MediaServer};
    use gpui_kit::SharedString;
    use gpui_kit::{
        Bounds, Modifiers, Pixels, TestAppContext, VisualTestContext, WindowHandle, point, px, size,
    };

    use super::*;
    use crate::fake::FakeServer;
    use crate::home_page::{self, PlayTarget};
    use crate::navigation::NavEntry;
    use crate::screens::{Open, Play, Quick};
    use crate::series_page;

    /// The Home of a server whose playbacks are refused once asked (no player starts), in a
    /// window tall enough for its rows of posters to be drawn.
    fn home(
        cx: &mut TestAppContext,
    ) -> (
        FakeServer,
        WindowHandle<Shell>,
        &'static mut VisualTestContext,
    ) {
        home_with(cx, |_| {})
    }

    /// The Home of `home`, of a server first changed by `change`.
    fn home_with(
        cx: &mut TestAppContext,
        change: impl FnOnce(&mut crate::fake::State),
    ) -> (
        FakeServer,
        WindowHandle<Shell>,
        &'static mut VisualTestContext,
    ) {
        let server = FakeServer::new(6, true);
        server.state.lock().unwrap().play_error =
            Some(ProviderError::Unreachable("refused".into()));
        change(&mut server.state.lock().unwrap());
        let connector: Arc<dyn Connector> = Arc::new(server.clone());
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
        let cx = VisualTestContext::from_window(*window, cx).into_mut();
        cx.simulate_resize(size(px(1600.), px(3000.)));
        cx.run_until_parked();
        (server, window, cx)
    }

    /// The first poster of a Home row whose play button starts what `wanted` accepts.
    fn poster(
        window: &WindowHandle<Shell>,
        cx: &mut VisualTestContext,
        wanted: impl Fn(&PlayTarget) -> bool,
    ) -> (ElementId, ItemId) {
        let shell = window.root(cx).unwrap();
        cx.read(|cx| {
            let shell = shell.read(cx);
            let mut found: Vec<(ElementId, ItemId)> = shell
                .cards
                .ids()
                .into_iter()
                .filter(|id| id.to_string().contains("home-poster"))
                .filter_map(|id| {
                    let offer = shell.cards.offer(&id)?;
                    match (offer.play, offer.quick) {
                        (Play::Target(target), Some(quick)) if wanted(&target) => {
                            Some((id, quick.item))
                        }
                        _ => None,
                    }
                })
                .collect();
            found.sort_by_key(|(id, _)| id.to_string());
            found.into_iter().next().expect("a poster on the Home")
        })
    }

    /// A Home whose Recently added lists the first series by its third season, new, as a
    /// server does when a series gains a season: the card, and the series it stands for.
    fn home_with_a_new_season(
        cx: &mut TestAppContext,
    ) -> (
        FakeServer,
        WindowHandle<Shell>,
        &'static mut VisualTestContext,
        ElementId,
        ItemId,
    ) {
        let series = crate::fake::series().remove(0);
        let season = FakeServer::new(0, true).seasons(&series.id).unwrap()[2].clone();
        let (server, window, cx) = home_with(cx, |state| {
            state.series[0].season = Some(season);
            // A season says nothing of its series' state.
            state.series[0].favourite = None;
            state.series[0].watched = None;
        });
        let shell = window.root(cx).unwrap();
        let id = cx.read(|cx| {
            let shell = shell.read(cx);
            shell
                .cards
                .ids()
                .into_iter()
                .filter(|id| id.to_string().contains("home-poster"))
                .find(|id| {
                    shell
                        .cards
                        .offer(id)
                        .is_some_and(|offer| matches!(offer.open, Open::Series(_, Some(_))))
                })
                .expect("the card of the new season")
        });
        (server, window, cx, id, series.id)
    }

    fn film_with_resume(server: &FakeServer) -> impl Fn(&PlayTarget) -> bool {
        let started: Vec<ItemId> = server
            .state
            .lock()
            .unwrap()
            .films
            .iter()
            .filter(|f| f.resume.is_some())
            .map(|f| f.id.clone())
            .collect();
        move |target| matches!(target, PlayTarget::Film(id) if started.contains(id))
    }

    fn film_out_of_the_list(server: &FakeServer) -> impl Fn(&PlayTarget) -> bool {
        let listed = server.state.lock().unwrap().favourites.clone();
        move |target| matches!(target, PlayTarget::Film(id) if !listed.contains(id))
    }

    fn a_series(target: &PlayTarget) -> bool {
        matches!(target, PlayTarget::Series(_))
    }

    /// Where the element named `what` of the card `id` was drawn.
    fn bounds(cx: &mut VisualTestContext, what: &str, id: &ElementId) -> Bounds<Pixels> {
        let selector: &'static str = Box::leak(format!("{what} {id}").into_boxed_str());
        cx.debug_bounds(selector)
            .unwrap_or_else(|| panic!("{selector} was not drawn"))
    }

    /// Where the element named `what` of the card `id` was drawn, if it was.
    fn bounds_of(cx: &mut VisualTestContext, what: &str, id: &ElementId) -> Option<Bounds<Pixels>> {
        let selector: &'static str = Box::leak(format!("{what} {id}").into_boxed_str());
        cx.debug_bounds(selector)
    }

    /// The pointer over the card `id`, which brings its buttons.
    fn hover(cx: &mut VisualTestContext, id: &ElementId) {
        let card = bounds(cx, "card-hover", id);
        cx.simulate_mouse_move(card.center(), None, Modifiers::none());
        cx.run_until_parked();
    }

    fn click(cx: &mut VisualTestContext, what: &str, id: &ElementId) {
        hover(cx, id);
        let at = bounds(cx, what, id).center();
        cx.simulate_mouse_move(at, None, Modifiers::none());
        cx.simulate_click(at, Modifiers::none());
        cx.run_until_parked();
    }

    /// How much the layer of the card `id` shows once its fade is over.
    fn veil(window: &WindowHandle<Shell>, cx: &mut VisualTestContext, id: &ElementId) -> f32 {
        let shell = window.root(cx).unwrap();
        cx.read(|cx| {
            let view = shell.read(cx).cards.find(id).unwrap();
            view.read(cx)
                .hovered(Instant::now() + Duration::from_secs(5))
        })
    }

    fn quick(window: &WindowHandle<Shell>, cx: &mut VisualTestContext, id: &ElementId) -> Quick {
        let shell = window.root(cx).unwrap();
        cx.read(|cx| shell.read(cx).cards.offer(id).unwrap().quick.unwrap())
    }

    fn screen(window: &WindowHandle<Shell>, cx: &mut VisualTestContext) -> Screen {
        window
            .read_with(cx, |shell, _| shell.navigator.current())
            .unwrap()
    }

    /// How many times the shell was drawn, and each card.
    fn draws(
        window: &WindowHandle<Shell>,
        cx: &mut VisualTestContext,
    ) -> (usize, std::collections::HashMap<ElementId, usize>) {
        window
            .read_with(cx, |shell, _| {
                let draws = shell.draws.borrow();
                let mut cards = std::collections::HashMap::new();
                for (id, _) in &draws.cards {
                    *cards.entry(id.clone()).or_default() += 1;
                }
                (draws.shell.len(), cards)
            })
            .unwrap()
    }

    #[gpui_kit::test]
    fn the_pointer_over_a_poster_shows_the_veil_and_the_buttons_and_leaving_hides_them(
        cx: &mut TestAppContext,
    ) {
        let (_, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, |_| true);
        assert_eq!(veil(&window, cx, &id), 0.);
        let card = bounds(cx, "card-hover", &id);

        hover(cx, &id);
        assert_eq!(veil(&window, cx, &id), 1.);
        // The play button in the middle, the three buttons in the top right corner.
        let play = bounds(cx, "card-play", &id);
        assert!(card.contains(&play.center()));
        for button in ["card-my-list", "card-watched", "card-playlist"] {
            let button = bounds(cx, button, &id);
            assert!(
                button.top() < card.top() + px(40.) && button.right() > card.right() - px(120.)
            );
        }

        cx.simulate_mouse_move(point(px(5.), px(5.)), None, Modifiers::none());
        cx.run_until_parked();
        assert_eq!(veil(&window, cx, &id), 0.);
    }

    #[gpui_kit::test]
    fn only_the_card_under_the_pointer_is_drawn_again(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, |_| true);
        let card = bounds(cx, "card-hover", &id);
        // Between two posters of the row.
        let aside = point(card.right() + px(8.), card.center().y);
        cx.simulate_mouse_move(aside, None, Modifiers::none());
        cx.run_until_parked();
        let notified = Rc::new(std::cell::Cell::new(0));
        let shell = window.root(cx).unwrap();
        cx.update(|_, cx| {
            let notified = Rc::clone(&notified);
            cx.observe(&shell, move |_, _| notified.set(notified.get() + 1))
                .detach();
        });
        let (shell_before, cards_before) = draws(&window, cx);

        // In, over the play button and the corner's buttons, and out.
        cx.simulate_mouse_move(card.center(), None, Modifiers::none());
        cx.run_until_parked();
        for at in [
            bounds(cx, "card-my-list", &id).center(),
            bounds(cx, "card-watched", &id).center(),
            aside,
        ] {
            cx.simulate_mouse_move(at, None, Modifiers::none());
            cx.run_until_parked();
        }

        let (shell_after, cards_after) = draws(&window, cx);
        let drawn = |cards: &std::collections::HashMap<ElementId, usize>, card: &ElementId| {
            cards.get(card).copied().unwrap_or(0)
        };
        assert!(
            drawn(&cards_after, &id) - drawn(&cards_before, &id) >= 4,
            "the card must have been drawn"
        );
        let others: Vec<&ElementId> = cards_after
            .keys()
            .filter(|card| *card != &id && drawn(&cards_after, card) != drawn(&cards_before, card))
            .collect();
        assert!(
            others.is_empty(),
            "other cards were drawn again: {others:?}"
        );
        assert_eq!(notified.get(), 0, "the shell was notified");
        assert_eq!(shell_after - shell_before, 0, "the shell was built again");
    }

    #[gpui_kit::test]
    fn the_play_button_of_a_film_plays_it_from_its_resume_point(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, film_with_resume(&server));
        click(cx, "card-play", &id);
        let plays = server.state.lock().unwrap().record.plays.clone();
        assert_eq!(plays.len(), 1);
        assert_eq!(plays[0].0, film);
        // What the button started plays from where the viewer stopped.
        let resume = server
            .state
            .lock()
            .unwrap()
            .films
            .iter()
            .find(|f| f.id == film)
            .and_then(|f| f.resume)
            .unwrap();
        let started = home_page::start(
            &server,
            &PlayTarget::Film(film),
            crate::player::settings::Quality::Original,
        )
        .unwrap();
        assert_eq!(started.plan.start, resume);
        assert_eq!(screen(&window, cx), Screen::Home, "the page was opened");
    }

    #[gpui_kit::test]
    fn the_play_button_of_a_series_plays_its_next_episode(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, series) = poster(&window, cx, a_series);
        let next = series_page::next_to_play(&server, &series)
            .unwrap()
            .expect("a next episode");
        click(cx, "card-play", &id);
        let plays = server.state.lock().unwrap().record.plays.clone();
        assert_eq!(plays.len(), 1);
        assert_eq!(plays[0].0, next.item.id);
        assert_eq!(screen(&window, cx), Screen::Home, "the page was opened");
    }

    #[gpui_kit::test]
    fn the_corner_of_a_poster_opens_add_to_playlist_under_its_button(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, |target| matches!(target, PlayTarget::Film(_)));
        click(cx, "card-playlist", &id);
        let button = bounds(cx, "card-playlist", &id);
        let (item, anchor) = window
            .read_with(cx, |shell, _| {
                let menu = shell.playlist_menu.as_ref().expect("the menu opened");
                (menu.picker.item.clone(), menu.anchor)
            })
            .unwrap();
        assert_eq!(item, film);
        assert_eq!(anchor, Some(button));
        let menu = cx.debug_bounds("playlist-menu").expect("the menu is drawn");
        assert!(menu.top() >= button.bottom(), "under its button");
        assert_eq!(screen(&window, cx), Screen::Home, "the page was opened");
    }

    #[gpui_kit::test]
    fn my_list_adds_and_removes(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, film_out_of_the_list(&server));
        assert!(!quick(&window, cx, &id).my_list.now);

        click(cx, "card-my-list", &id);
        assert!(quick(&window, cx, &id).my_list.now);
        assert!(server.state.lock().unwrap().favourites.contains(&film));

        click(cx, "card-my-list", &id);
        assert!(!quick(&window, cx, &id).my_list.now);
        assert!(!server.state.lock().unwrap().favourites.contains(&film));
        assert_eq!(
            server.state.lock().unwrap().record.favourite_calls,
            [(film.clone(), true), (film, false)]
        );
        assert_eq!(screen(&window, cx), Screen::Home, "the page was opened");
    }

    #[gpui_kit::test]
    fn a_refused_my_list_change_is_put_back_and_told(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, film_out_of_the_list(&server));
        server.state.lock().unwrap().favourite_fails = true;

        click(cx, "card-my-list", &id);

        assert!(!quick(&window, cx, &id).my_list.now);
        assert!(!server.state.lock().unwrap().favourites.contains(&film));
        let said = window.read_with(cx, |shell, _| shell.notice).unwrap();
        assert_eq!(said, Some("Favorite could not be changed."));
        // It goes by itself.
        cx.executor()
            .advance_clock(NOTICE_FOR + Duration::from_millis(10));
        cx.run_until_parked();
        assert_eq!(window.read_with(cx, |shell, _| shell.notice).unwrap(), None);
    }

    #[gpui_kit::test]
    fn a_title_no_favorite_shows_an_outlined_heart_on_its_posters_button_filled_once_pressed(
        cx: &mut TestAppContext,
    ) {
        let (server, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, film_out_of_the_list(&server));
        hover(cx, &id);
        assert!(
            drawn(cx, "HeartOutline card-my-list", &id),
            "the Favorite of a title no favorite is not an outlined heart"
        );
        assert!(
            !drawn(cx, "Heart card-my-list", &id),
            "the Favorite of a title no favorite is a filled heart"
        );

        click(cx, "card-my-list", &id);
        assert!(
            drawn(cx, "Heart card-my-list", &id),
            "pressed, the heart of Favorite is not filled"
        );
    }

    #[gpui_kit::test]
    fn a_refused_favorite_outlines_the_heart_of_the_posters_button_again(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, film_out_of_the_list(&server));
        server.state.lock().unwrap().favourite_fails = true;

        click(cx, "card-my-list", &id);
        assert!(
            drawn(cx, "HeartOutline card-my-list", &id),
            "refused, the heart of Favorite is not outlined again"
        );
        assert!(!drawn(cx, "Heart card-my-list", &id));
    }

    #[gpui_kit::test]
    fn a_favorite_shows_a_filled_heart_on_its_posters_button(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        let id = card_of(&window, cx, "home-poster", "film-2");
        hover(cx, &id);
        assert!(
            drawn(cx, "Heart card-my-list", &id),
            "the Favorite of a favorite is not a filled heart"
        );
        assert!(!drawn(cx, "HeartOutline card-my-list", &id));
    }

    #[gpui_kit::test]
    fn watched_marks_and_unmarks_and_the_mark_on_the_card_follows(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, film_with_resume(&server));
        assert!(!quick(&window, cx, &id).watched.now);
        assert!(cx.debug_bounds(watched_mark(&id)).is_none());

        click(cx, "card-watched", &id);
        assert!(quick(&window, cx, &id).watched.now);
        let watched = |server: &FakeServer| {
            let state = server.state.lock().unwrap();
            state.films.iter().find(|f| f.id == film).unwrap().watched
        };
        assert!(watched(&server));
        // The check of a watched film, top right, drawn without the row being asked again.
        assert!(cx.debug_bounds(watched_mark(&id)).is_some());

        click(cx, "card-watched", &id);
        assert!(!quick(&window, cx, &id).watched.now);
        assert!(!watched(&server));
        assert!(cx.debug_bounds(watched_mark(&id)).is_none());
        assert_eq!(screen(&window, cx), Screen::Home, "the page was opened");
    }

    fn watched_mark(id: &ElementId) -> &'static str {
        Box::leak(format!("watched-mark {id}").into_boxed_str())
    }

    #[gpui_kit::test]
    fn watched_on_a_series_marks_the_whole_series(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, series) = poster(&window, cx, a_series);
        click(cx, "card-watched", &id);
        assert!(quick(&window, cx, &id).watched.now);
        assert_eq!(
            server.state.lock().unwrap().record.watched,
            [(series.clone(), true)]
        );
        let state = server.state.lock().unwrap();
        assert!(
            state
                .episodes
                .iter()
                .filter(|e| e.series == series)
                .all(|e| e.item.watched)
        );
    }

    #[gpui_kit::test]
    fn a_poster_of_a_library_plays_and_a_refusal_is_told_there(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Films, cx))
            .unwrap();
        cx.run_until_parked();
        let id = ElementId::from(("film", 0_usize));
        let film = window
            .read_with(cx, |shell, _| {
                let offer = shell.cards.offer(&id).expect("the first film of the grid");
                offer.quick.unwrap().item
            })
            .unwrap();

        click(cx, "card-play", &id);

        let plays = server.state.lock().unwrap().record.plays.clone();
        assert_eq!(plays.len(), 1);
        assert_eq!(plays[0].0, film);
        assert_eq!(screen(&window, cx), Screen::Library);
        let said = window.read_with(cx, |shell, _| shell.notice).unwrap();
        assert!(said.is_some(), "the refusal was not told");
    }

    #[gpui_kit::test]
    fn a_click_on_a_button_never_opens_the_page_and_a_click_elsewhere_does(
        cx: &mut TestAppContext,
    ) {
        let (_, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, |target| matches!(target, PlayTarget::Film(_)));
        for button in ["card-my-list", "card-watched"] {
            click(cx, button, &id);
            assert_eq!(
                screen(&window, cx),
                Screen::Home,
                "{button} opened the page"
            );
        }
        // On the veil, away from the buttons.
        let card = bounds(cx, "card-hover", &id);
        let at = point(card.left() + px(12.), card.bottom() - px(12.));
        cx.simulate_mouse_move(at, None, Modifiers::none());
        cx.simulate_click(at, Modifiers::none());
        cx.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::FilmDetail);
        let opened = window
            .read_with(cx, |shell, _| {
                shell.details.last().map(|page| page.id.clone())
            })
            .unwrap();
        assert_eq!(opened, Some(film));
    }

    #[gpui_kit::test]
    fn a_click_on_a_card_of_a_new_season_opens_its_series_on_that_season(cx: &mut TestAppContext) {
        let (_, window, cx, id, series) = home_with_a_new_season(cx);
        let card = bounds(cx, "card-hover", &id);
        let at = point(card.left() + px(12.), card.bottom() - px(12.));
        cx.simulate_mouse_move(at, None, Modifiers::none());
        cx.simulate_click(at, Modifiers::none());
        cx.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::SeriesDetail);
        let (opened, season) = window
            .read_with(cx, |shell, _| {
                let page = shell.series_pages.last().expect("the series page");
                (page.id.clone(), page.season)
            })
            .unwrap();
        assert_eq!(opened, series);
        // Unasked, the page lands on the second season, where the series is begun.
        assert_eq!(season, 2, "the page opens on the new season");
    }

    /// The card of a new season knows the season, not whether its series is in the list or
    /// watched: it has the veil and the play button, and no button in its corner.
    #[gpui_kit::test]
    fn a_card_of_a_new_season_plays_its_series_and_has_no_corner_buttons(cx: &mut TestAppContext) {
        let (server, window, cx, id, series) = home_with_a_new_season(cx);
        let card = bounds(cx, "card-hover", &id);
        cx.simulate_mouse_move(card.center(), None, Modifiers::none());
        cx.run_until_parked();
        assert_eq!(veil(&window, cx, &id), 1.);
        for button in ["card-my-list", "card-watched"] {
            let selector: &'static str = Box::leak(format!("{button} {id}").into_boxed_str());
            assert!(cx.debug_bounds(selector).is_none(), "{button} was drawn");
        }
        let next = series_page::next_to_play(&server, &series)
            .unwrap()
            .expect("a next episode");
        click(cx, "card-play", &id);
        let plays = server.state.lock().unwrap().record.plays.clone();
        assert_eq!(plays.len(), 1);
        assert_eq!(plays[0].0, next.item.id, "the series' next up plays");
        assert_eq!(screen(&window, cx), Screen::Home, "the page was opened");
    }

    /// A series listed through a lone new episode: whether it is in the list or watched is not
    /// known, so its card has the veil and the play button and no button in its corner.
    #[gpui_kit::test]
    fn a_card_of_a_lone_new_episode_has_no_corner_buttons(cx: &mut TestAppContext) {
        let (_, window, cx) = home_with(cx, |state| {
            state.series[0].favourite = None;
            state.series[0].watched = None;
        });
        let shell = window.root(cx).unwrap();
        let id = cx.read(|cx| {
            let shell = shell.read(cx);
            shell
                .cards
                .ids()
                .into_iter()
                .filter(|id| id.to_string().contains("home-poster"))
                .find(|id| {
                    shell.cards.offer(id).is_some_and(|offer| {
                        matches!(offer.play, Play::Target(PlayTarget::Series(_)))
                            && offer.quick.is_none()
                    })
                })
                .expect("the card of the series of a lone episode")
        });
        let card = bounds(cx, "card-hover", &id);
        cx.simulate_mouse_move(card.center(), None, Modifiers::none());
        cx.run_until_parked();
        assert_eq!(veil(&window, cx, &id), 1.);
        assert!(bounds_of(cx, "card-play", &id).is_some());
        for button in ["card-my-list", "card-watched"] {
            assert!(bounds_of(cx, button, &id).is_none(), "{button} was drawn");
        }
    }

    /// The window drawn once the card's fade is over: it runs on the real clock.
    fn faded(cx: &mut VisualTestContext) {
        std::thread::sleep(crate::motion::quick());
        cx.update(|window, _| window.refresh());
        cx.run_until_parked();
    }

    /// The pointer away from every card, once their fades are over.
    fn leave(cx: &mut VisualTestContext) {
        cx.simulate_mouse_move(point(px(5.), px(5.)), None, Modifiers::none());
        cx.run_until_parked();
        faded(cx);
    }

    #[gpui_kit::test]
    fn the_pointer_over_a_poster_with_a_rating_hides_the_rating_once_the_buttons_are_there(
        cx: &mut TestAppContext,
    ) {
        let (_, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, |_| true);
        assert!(
            bounds_of(cx, "rating-mark", &id).is_some(),
            "the poster shows no rating"
        );

        hover(cx, &id);
        faded(cx);

        for button in ["card-my-list", "card-watched", "card-playlist"] {
            assert!(
                bounds_of(cx, button, &id).is_some(),
                "{button} is not there"
            );
        }
        assert!(
            bounds_of(cx, "rating-mark", &id).is_none(),
            "the rating is still drawn under the corner's buttons"
        );
    }

    #[gpui_kit::test]
    fn the_pointer_leaving_a_poster_brings_its_rating_back_as_it_was(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, |_| true);
        let before = bounds(cx, "rating-mark", &id);
        hover(cx, &id);
        faded(cx);

        leave(cx);

        assert_eq!(
            bounds_of(cx, "rating-mark", &id),
            Some(before),
            "the rating is not back where it was"
        );
    }

    #[gpui_kit::test]
    fn a_poster_without_buttons_keeps_its_rating_under_the_pointer(cx: &mut TestAppContext) {
        let (_, _, cx, id, _) = home_with_a_new_season(cx);
        let before = bounds(cx, "rating-mark", &id);

        hover(cx, &id);
        faded(cx);

        assert!(bounds_of(cx, "card-my-list", &id).is_none());
        assert_eq!(
            bounds_of(cx, "rating-mark", &id),
            Some(before),
            "the rating of a poster without buttons went away under the pointer"
        );
    }

    #[gpui_kit::test]
    fn the_mark_of_the_other_corner_is_never_seen_under_a_button(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        // A film marked watched, the pointer still over it: its check.
        let (film, _) = poster(&window, cx, film_with_resume(&server));
        click(cx, "card-watched", &film);
        faded(cx);
        assert!(
            bounds_of(cx, "watched-mark", &film).is_none(),
            "the check is drawn under the corner's buttons"
        );
        leave(cx);
        assert!(
            bounds_of(cx, "watched-mark", &film).is_some(),
            "the check is not back once the pointer left"
        );

        // A series with episodes left: their count.
        let shell = window.root(cx).unwrap();
        let mut series: Vec<ElementId> = cx.read(|cx| {
            let cards = &shell.read(cx).cards;
            (cards.ids().into_iter())
                .filter(|id| id.to_string().contains("home-poster"))
                .filter(|id| cards.offer(id).is_some_and(|offer| offer.quick.is_some()))
                .collect()
        });
        series.sort_by_key(|id| id.to_string());
        let series = (series.into_iter())
            .find(|id| bounds_of(cx, "count-mark", id).is_some())
            .expect("a series poster with episodes left");
        let before = bounds(cx, "count-mark", &series);
        hover(cx, &series);
        faded(cx);
        assert!(
            bounds_of(cx, "count-mark", &series).is_none(),
            "the count of episodes left is drawn under the corner's buttons"
        );
        leave(cx);
        assert_eq!(
            bounds_of(cx, "count-mark", &series),
            Some(before),
            "the count is not back where it was"
        );
    }

    #[gpui_kit::test]
    fn a_mark_then_a_refresh_with_another_server_truth_shows_the_servers_value(
        cx: &mut TestAppContext,
    ) {
        let (server, window, cx) = home(cx);
        let (id, film) = poster(&window, cx, film_with_resume(&server));
        click(cx, "card-watched", &id);
        assert!(quick(&window, cx, &id).watched.now);
        // Unmarked since, from another device.
        {
            let mut state = server.state.lock().unwrap();
            state
                .films
                .iter_mut()
                .find(|f| f.id == film)
                .unwrap()
                .watched = false;
        }
        window
            .update(cx, |shell, _, cx| shell.load_home(cx))
            .unwrap();
        cx.run_until_parked();
        assert!(!quick(&window, cx, &id).watched.now);
    }

    #[gpui_kit::test]
    fn a_series_marked_watched_then_an_episode_unmarked_on_its_page_is_unwatched_on_its_poster(
        cx: &mut TestAppContext,
    ) {
        let (server, window, cx) = home(cx);
        let (id, series) = poster(&window, cx, a_series);
        click(cx, "card-watched", &id);
        assert!(quick(&window, cx, &id).watched.now);
        window
            .update(cx, |shell, _, cx| shell.open_series(series.clone(), cx))
            .unwrap();
        cx.run_until_parked();
        let episode = server
            .state
            .lock()
            .unwrap()
            .episodes
            .iter()
            .find(|e| e.series == series)
            .cloned()
            .unwrap();
        window
            .update(cx, |shell, _, cx| shell.toggle_episode_watched(episode, cx))
            .unwrap();
        cx.run_until_parked();
        window.update(cx, |shell, _, cx| shell.go_back(cx)).unwrap();
        cx.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::Home);
        assert!(
            !quick(&window, cx, &id).watched.now,
            "the poster still says watched"
        );
    }

    /// The buttons show with the pointer: before it came, a click where they will be opens the
    /// page, as a click anywhere else on the card does.
    #[gpui_kit::test]
    fn a_click_on_a_cards_centre_or_corner_without_hover_opens_the_page(cx: &mut TestAppContext) {
        for corner in [false, true] {
            let (server, window, cx) = home(cx);
            let (id, film) = poster(&window, cx, |target| matches!(target, PlayTarget::Film(_)));
            let card = bounds(cx, "card-hover", &id);
            let at = if corner {
                point(card.right() - px(20.), card.top() + px(20.))
            } else {
                card.center()
            };
            // The pointer never moved over it: a page that came under it.
            cx.simulate_click(at, Modifiers::none());
            cx.run_until_parked();
            assert_eq!(screen(&window, cx), Screen::FilmDetail, "corner: {corner}");
            let opened = window
                .read_with(cx, |shell, _| {
                    shell.details.last().map(|page| page.id.clone())
                })
                .unwrap();
            assert_eq!(opened, Some(film));
            let record = &server.state.lock().unwrap().record;
            assert!(record.plays.is_empty() && record.favourite_calls.is_empty());
            assert!(record.watched.is_empty());
        }
    }

    fn pill_drawn(cx: &mut VisualTestContext, said: &str) -> bool {
        let selector: &'static str = Box::leak(format!("pill {said}").into_boxed_str());
        cx.debug_bounds(selector).is_some()
    }

    fn notice(window: &WindowHandle<Shell>, cx: &mut VisualTestContext) -> Option<&'static str> {
        window.read_with(cx, |shell, _| shell.notice).unwrap()
    }

    #[gpui_kit::test]
    fn a_play_refused_from_a_library_poster_leaves_no_error_on_the_home(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Films, cx))
            .unwrap();
        cx.run_until_parked();
        click(cx, "card-play", &ElementId::from(("film", 0_usize)));
        let said = notice(&window, cx).expect("the refusal was told");
        assert!(
            pill_drawn(cx, said),
            "the refusal was not shown on the library"
        );
        cx.executor()
            .advance_clock(NOTICE_FOR + Duration::from_secs(1));
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Home, cx))
            .unwrap();
        cx.run_until_parked();
        assert_eq!(screen(&window, cx), Screen::Home);
        assert!(!pill_drawn(cx, said), "the Home shows an old refusal");
    }

    #[gpui_kit::test]
    fn on_the_home_a_refused_play_then_a_refused_change_show_one_pill(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, _) = poster(&window, cx, film_out_of_the_list(&server));
        click(cx, "card-play", &id);
        let refused_play = notice(&window, cx).expect("the refused play was told");
        assert!(pill_drawn(cx, refused_play));
        server.state.lock().unwrap().favourite_fails = true;
        click(cx, "card-my-list", &id);
        cx.executor().advance_clock(Duration::from_secs(1));
        cx.run_until_parked();
        assert!(pill_drawn(cx, crate::favourite::FAILED));
        assert!(!pill_drawn(cx, refused_play), "two pills over each other");
    }

    #[gpui_kit::test]
    fn a_play_refused_from_a_poster_of_a_film_page_is_told_there(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let film = server.state.lock().unwrap().films[0].id.clone();
        window
            .update(cx, |shell, _, cx| shell.open_film(film, cx))
            .unwrap();
        cx.run_until_parked();
        let id = ElementId::from((SharedString::from("Similar titles-film"), 0_usize));
        click(cx, "card-play", &id);
        assert_eq!(screen(&window, cx), Screen::FilmDetail);
        let said = notice(&window, cx).expect("the refusal was told");
        assert!(
            pill_drawn(cx, said),
            "the refusal was not shown on the page"
        );
    }

    /// A film changed from a poster, then changed again elsewhere: the collection row of a film
    /// page, asked after, says what the server holds now, not what the old mark says.
    #[gpui_kit::test]
    fn the_collection_row_of_a_film_page_shows_what_the_server_says_over_an_old_mark(
        cx: &mut TestAppContext,
    ) {
        // Enough films for the saga to hold another than the one of the page.
        let (server, window, cx) = home_with(cx, |state| state.films = crate::fake::films(10));
        let saga = server.collection(&ItemId("saga".into())).unwrap();
        let watched = saga
            .films
            .iter()
            .find(|film| film.watched)
            .unwrap()
            .id
            .clone();
        window
            .update(cx, |shell, _, _| {
                shell.marks.follow(&watched, Action::Watched, false)
            })
            .unwrap();
        let film = server.state.lock().unwrap().films[0].id.clone();
        window
            .update(cx, |shell, _, cx| shell.open_film(film, cx))
            .unwrap();
        cx.run_until_parked();
        let shown = window
            .read_with(cx, |shell, _| {
                shell.marks.shown(&watched, Action::Watched, true)
            })
            .unwrap();
        assert!(shown, "the old mark still hides what the server says");
    }

    #[gpui_kit::test]
    fn a_series_of_a_person_page_has_my_list_and_watched(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let person = server.state.lock().unwrap().people[0].clone();
        window
            .update(cx, |shell, _, cx| shell.open_person(person, cx))
            .unwrap();
        cx.run_until_parked();
        let id = ElementId::from(("person-series", 0_usize));
        let series = quick(&window, cx, &id).item;
        assert!(!quick(&window, cx, &id).watched.now);
        click(cx, "card-watched", &id);
        assert!(quick(&window, cx, &id).watched.now);
        assert_eq!(
            server.state.lock().unwrap().record.watched,
            [(series, true)]
        );
        assert_eq!(screen(&window, cx), Screen::Person, "the page was opened");
    }

    /// A card whose place now holds another title is a new card: the fades of the old one's
    /// veil and buttons are not carried over to it.
    #[gpui_kit::test]
    fn a_card_whose_title_changes_starts_afresh(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let (id, first) = poster(&window, cx, |target| matches!(target, PlayTarget::Film(_)));
        hover(cx, &id);
        assert_eq!(veil(&window, cx, &id), 1.);
        let shell = window.root(cx).unwrap();
        let before = cx.read(|cx| shell.read(cx).cards.find(&id).unwrap().entity_id());

        // The library gained a film since: the row moves along, another film in this place.
        {
            let mut state = server.state.lock().unwrap();
            let at = state.films.iter().position(|f| f.id == first).unwrap();
            let gained = state.films.pop().unwrap();
            state.films.insert(at, gained);
        }
        window
            .update(cx, |shell, _, cx| shell.load_home(cx))
            .unwrap();
        cx.run_until_parked();
        assert_ne!(quick(&window, cx, &id).item, first);
        let after = cx.read(|cx| shell.read(cx).cards.find(&id).unwrap().entity_id());
        assert_ne!(before, after, "the old card was kept");
    }

    /// The playlist "Watchlist" chosen as the watchlist: film-0, film-1, series-1 and series-2
    /// are in it, and series-1 is a favourite too.
    fn choose_watchlist(state: &mut crate::fake::State) {
        state.preferences.insert(
            bobine_core::watchlist::PLAYLIST_KEY.into(),
            "playlist-watchlist".into(),
        );
    }

    /// The cards drawn whose id holds `name`, in order.
    fn cards_named(
        window: &WindowHandle<Shell>,
        cx: &mut VisualTestContext,
        name: &str,
    ) -> Vec<ElementId> {
        let shell = window.root(cx).unwrap();
        let mut found: Vec<ElementId> = cx.read(|cx| {
            let cards = &shell.read(cx).cards;
            (cards.ids().into_iter())
                .filter(|id| id.to_string().contains(name))
                .filter(|id| cards.offer(id).is_some())
                .collect()
        });
        found.sort_by_key(|id| id.to_string());
        found
    }

    /// The first card whose id holds `name` that stands for the title `item`.
    fn card_of(
        window: &WindowHandle<Shell>,
        cx: &mut VisualTestContext,
        name: &str,
        item: &str,
    ) -> ElementId {
        let shell = window.root(cx).unwrap();
        let cards = cards_named(window, cx, name);
        cx.read(|cx| {
            let shell = shell.read(cx);
            cards.into_iter().find(|id| {
                let quick = shell.cards.offer(id).and_then(|offer| offer.quick);
                quick.is_some_and(|quick| quick.item.0 == item)
            })
        })
        .unwrap_or_else(|| panic!("no card {name} of {item}"))
    }

    fn drawn(cx: &mut VisualTestContext, what: &str, id: &ElementId) -> bool {
        bounds_of(cx, what, id).is_some()
    }

    #[gpui_kit::test]
    fn a_poster_at_rest_shows_a_heart_on_a_favourite_a_bookmark_on_a_title_of_the_watchlist_and_both_when_both(
        cx: &mut TestAppContext,
    ) {
        let (_, window, cx) = home_with(cx, choose_watchlist);
        let heart = card_of(&window, cx, "home-poster", "film-2");
        let bookmark = card_of(&window, cx, "home-poster", "film-1");
        let both = card_of(&window, cx, "home-poster", "series-1");
        let none = card_of(&window, cx, "home-poster", "film-3");

        assert!(
            drawn(cx, "heart-mark", &heart),
            "a favourite shows no heart"
        );
        assert!(
            !drawn(cx, "bookmark-mark", &heart),
            "a title out of the watchlist shows a bookmark"
        );
        assert!(
            drawn(cx, "bookmark-mark", &bookmark),
            "a title of the watchlist shows no bookmark"
        );
        assert!(
            !drawn(cx, "heart-mark", &bookmark),
            "a title that is no favourite shows a heart"
        );
        for what in ["heart-mark", "bookmark-mark"] {
            assert!(
                !drawn(cx, what, &none),
                "{what} on a title neither a favourite nor in the watchlist"
            );
        }

        // Both, small, in the bottom right corner, the bookmark at the heart's left, clear of
        // the rating top left.
        let picture = bounds(cx, "card-hover", &both);
        let heart = bounds(cx, "heart-mark", &both);
        let bookmark = bounds(cx, "bookmark-mark", &both);
        assert!(
            heart.right() <= picture.right()
                && heart.left() > picture.center().x
                && heart.top() > picture.center().y,
            "the heart is not in the bottom right corner: {heart:?} in {picture:?}"
        );
        assert!(
            bookmark.right() <= heart.left() && bookmark.top() > picture.center().y,
            "the bookmark is not at the heart's left: {bookmark:?}, {heart:?}"
        );
        assert!(heart.size.width < px(30.), "the heart is not small");
        assert!(bounds(cx, "rating-mark", &both).bottom() < bookmark.top());
    }

    #[gpui_kit::test]
    fn under_the_pointer_the_buttons_take_the_place_of_the_heart_and_the_bookmark(
        cx: &mut TestAppContext,
    ) {
        let (_, window, cx) = home_with(cx, choose_watchlist);
        let id = card_of(&window, cx, "home-poster", "series-1");
        let before = (
            bounds_of(cx, "heart-mark", &id),
            bounds_of(cx, "bookmark-mark", &id),
        );
        assert!(
            before.0.is_some() && before.1.is_some(),
            "a favourite of the watchlist shows no heart and no bookmark at rest"
        );

        hover(cx, &id);
        faded(cx);

        for button in ["card-my-list", "card-watched", "card-playlist"] {
            assert!(drawn(cx, button, &id), "{button} is not there");
        }
        for what in ["heart-mark", "bookmark-mark"] {
            assert!(
                !drawn(cx, what, &id),
                "{what} is still drawn under the pointer"
            );
        }

        leave(cx);
        assert_eq!(
            (
                bounds_of(cx, "heart-mark", &id),
                bounds_of(cx, "bookmark-mark", &id)
            ),
            before,
            "the heart and the bookmark are not back where they were"
        );
    }

    #[gpui_kit::test]
    fn no_heart_on_the_favorites_and_no_bookmark_on_the_watchlist(cx: &mut TestAppContext) {
        let (_, window, cx) = home_with(cx, choose_watchlist);

        // The Favorites, and the row of them on the Lists: every title there is a favourite.
        window
            .update(cx, |shell, _, cx| shell.open_favorites(cx))
            .unwrap();
        cx.run_until_parked();
        let favorites = [
            cards_named(&window, cx, "list-film"),
            cards_named(&window, cx, "list-series"),
        ]
        .concat();
        assert!(!favorites.is_empty(), "the favorites were not drawn");
        for id in &favorites {
            assert!(
                !drawn(cx, "heart-mark", id),
                "a heart on the favorites: {id}"
            );
        }
        let series = card_of(&window, cx, "list-series", "series-1");
        assert!(
            drawn(cx, "bookmark-mark", &series),
            "a favourite of the watchlist shows no bookmark on the favorites"
        );
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::MyList, cx))
            .unwrap();
        cx.run_until_parked();
        let row = [
            cards_named(&window, cx, "lists-film"),
            cards_named(&window, cx, "lists-series"),
        ]
        .concat();
        assert!(!row.is_empty(), "the row of favorites was not drawn");
        for id in &row {
            assert!(
                !drawn(cx, "heart-mark", id),
                "a heart on the favorites' row: {id}"
            );
        }

        // The watchlist's page: every title there is in it.
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        let posters = cards_named(&window, cx, "watchlist-poster");
        assert!(
            !posters.is_empty(),
            "the watchlist's posters were not drawn"
        );
        for id in &posters {
            assert!(
                !drawn(cx, "bookmark-mark", id),
                "a bookmark on the watchlist: {id}"
            );
        }
    }

    #[gpui_kit::test]
    fn a_poster_with_a_progress_line_keeps_its_marks_above_it(cx: &mut TestAppContext) {
        // film-0 is started, in the watchlist, and made a favourite.
        let (_, window, cx) = home_with(cx, |state| {
            choose_watchlist(state);
            let film = ItemId("film-0".into());
            state.films[0].favourite = true;
            state.favourites.push(film);
        });
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        let id = card_of(&window, cx, "watchlist-poster", "film-0");
        assert!(
            drawn(cx, "heart-mark", &id),
            "a favourite shows no heart on the watchlist"
        );
        let progress = bounds(cx, "progress-mark", &id);
        let heart = bounds(cx, "heart-mark", &id);
        assert!(
            heart.bottom() <= progress.top(),
            "the heart is over the progress line: {heart:?}, {progress:?}"
        );
    }

    #[gpui_kit::test]
    fn with_no_watchlist_chosen_no_poster_shows_a_bookmark(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        for item in ["film-0", "film-1", "series-1", "series-2"] {
            let id = card_of(&window, cx, "home-poster", item);
            assert!(
                !drawn(cx, "bookmark-mark", &id),
                "{item} shows a bookmark with no watchlist chosen"
            );
        }
        // The heart does not wait for a watchlist.
        let id = card_of(&window, cx, "home-poster", "series-1");
        assert!(drawn(cx, "heart-mark", &id), "a favourite shows no heart");
    }

    /// The poster's menu of `item` opened, its watchlist's line pressed, and the menu closed.
    fn press_watchlist_line(window: &WindowHandle<Shell>, cx: &mut VisualTestContext, item: &str) {
        let item = ItemId(item.into());
        window
            .update(cx, |shell, _, cx| {
                shell.open_playlist_menu(item, false, false, None, cx)
            })
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, cx| shell.toggle_menu_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        window
            .update(cx, |shell, _, cx| shell.close_playlist_menu(cx))
            .unwrap();
        cx.run_until_parked();
        faded(cx);
    }

    #[gpui_kit::test]
    fn each_mark_follows_a_press_at_once_and_comes_back_if_the_server_refuses(
        cx: &mut TestAppContext,
    ) {
        let (server, window, cx) = home_with(cx, choose_watchlist);
        let id = card_of(&window, cx, "home-poster", "film-3");

        // The heart, from the poster's "Favorite".
        click(cx, "card-my-list", &id);
        leave(cx);
        assert!(
            drawn(cx, "heart-mark", &id),
            "the heart did not come with the press"
        );
        server.state.lock().unwrap().favourite_fails = true;
        click(cx, "card-my-list", &id);
        leave(cx);
        assert!(
            drawn(cx, "heart-mark", &id),
            "the heart did not come back once the server refused"
        );

        // The bookmark, from the watchlist's line of the poster's menu.
        press_watchlist_line(&window, cx, "film-3");
        assert!(
            drawn(cx, "bookmark-mark", &id),
            "the bookmark did not come with the press"
        );
        server.state.lock().unwrap().playlist_refusal = Some(ProviderError::Forbidden);
        press_watchlist_line(&window, cx, "film-3");
        assert!(
            drawn(cx, "bookmark-mark", &id),
            "the bookmark did not come back once the server refused"
        );
    }

    #[gpui_kit::test]
    fn a_movie_and_a_series_in_the_same_row_each_wear_their_kind(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        // The Home's rows.
        let film = card_of(&window, cx, "home-poster", "film-2");
        let series = card_of(&window, cx, "home-poster", "series-1");
        assert!(
            drawn(cx, "movie-mark", &film),
            "a movie of the Home wears no movie mark"
        );
        assert!(
            !drawn(cx, "series-mark", &film),
            "a movie of the Home wears a series mark"
        );
        assert!(
            drawn(cx, "series-mark", &series),
            "a series of the Home wears no series mark"
        );
        assert!(
            !drawn(cx, "movie-mark", &series),
            "a series of the Home wears a movie mark"
        );

        // The row of favorites on the Lists holds both.
        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::MyList, cx))
            .unwrap();
        cx.run_until_parked();
        let film = card_of(&window, cx, "lists-film", "film-2");
        let series = card_of(&window, cx, "lists-series", "series-1");
        assert!(
            drawn(cx, "movie-mark", &film) && !drawn(cx, "series-mark", &film),
            "the movie of the favorites' row does not wear the movie mark alone"
        );
        assert!(
            drawn(cx, "series-mark", &series) && !drawn(cx, "movie-mark", &series),
            "the series of the favorites' row does not wear the series mark alone"
        );
        // Bottom left, clear of the rating top left.
        let picture = bounds(cx, "card-hover", &series);
        let mark = bounds(cx, "series-mark", &series);
        assert!(
            mark.left() >= picture.left()
                && mark.right() < picture.center().x
                && mark.top() > picture.center().y
                && mark.bottom() <= picture.bottom(),
            "the series mark is not in the bottom left corner: {mark:?} in {picture:?}"
        );
        assert!(mark.size.width < px(30.), "the series mark is not small");
    }

    #[gpui_kit::test]
    fn no_kind_on_a_library_nor_on_similar_titles(cx: &mut TestAppContext) {
        let (server, window, cx) = home(cx);
        let shell = window.root(cx).unwrap();
        let built = |cx: &mut VisualTestContext, id: &ElementId| {
            cx.read(|cx| shell.read(cx).cards.offer(id).is_some())
        };

        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Films, cx))
            .unwrap();
        cx.run_until_parked();
        let film = ElementId::from(("film", 0_usize));
        assert!(built(cx, &film), "the movies' grid was not drawn");
        assert!(
            !drawn(cx, "movie-mark", &film),
            "a movie of its library wears the movie mark"
        );

        window
            .update(cx, |shell, _, cx| shell.select(NavEntry::Series, cx))
            .unwrap();
        cx.run_until_parked();
        let series = ElementId::from(("series", 0_usize));
        assert!(built(cx, &series), "the series' grid was not drawn");
        assert!(
            !drawn(cx, "series-mark", &series),
            "a series of its library wears the series mark"
        );

        let (film, series) = {
            let state = server.state.lock().unwrap();
            (state.films[0].id.clone(), state.series[0].id.clone())
        };
        window
            .update(cx, |shell, _, cx| shell.open_film(film, cx))
            .unwrap();
        cx.run_until_parked();
        let similar = ElementId::from((SharedString::from("Similar titles-film"), 0_usize));
        assert!(built(cx, &similar), "the similar titles were not drawn");
        assert!(
            !drawn(cx, "movie-mark", &similar),
            "a similar title wears the movie mark"
        );

        window
            .update(cx, |shell, _, cx| shell.open_series(series, cx))
            .unwrap();
        cx.run_until_parked();
        let similar = ElementId::from(("similar-series", 0_usize));
        assert!(built(cx, &similar), "the similar series were not drawn");
        assert!(
            !drawn(cx, "series-mark", &similar),
            "a similar series wears the series mark"
        );
    }

    #[gpui_kit::test]
    fn a_title_being_watched_wears_its_kind_above_its_progress_line(cx: &mut TestAppContext) {
        // film-0 is started; series-1 is in the watchlist too.
        let (_, window, cx) = home_with(cx, choose_watchlist);
        window
            .update(cx, |shell, _, cx| shell.open_watchlist(cx))
            .unwrap();
        cx.run_until_parked();
        let id = card_of(&window, cx, "watchlist-poster", "film-0");
        let picture = bounds(cx, "card-hover", &id);
        let progress = bounds(cx, "progress-mark", &id);
        let mark = bounds(cx, "movie-mark", &id);
        assert!(
            mark.bottom() <= progress.top(),
            "the movie mark is over the progress line: {mark:?}, {progress:?}"
        );
        assert!(
            mark.right() < picture.center().x && mark.top() > picture.center().y,
            "the movie mark is not in the bottom left corner: {mark:?} in {picture:?}"
        );
        // A series of the watchlist, by its episode or by itself, is a series.
        let series = card_of(&window, cx, "watchlist-poster", "series-1");
        assert!(
            drawn(cx, "series-mark", &series) && !drawn(cx, "movie-mark", &series),
            "a series of the watchlist does not wear the series mark"
        );
    }

    #[gpui_kit::test]
    fn under_the_pointer_the_kind_goes_and_comes_back(cx: &mut TestAppContext) {
        let (_, window, cx) = home(cx);
        let id = card_of(&window, cx, "home-poster", "series-1");
        let before = bounds_of(cx, "series-mark", &id);
        assert!(
            before.is_some(),
            "a series of the Home wears no series mark"
        );

        hover(cx, &id);
        faded(cx);
        assert!(
            drawn(cx, "card-my-list", &id),
            "the buttons did not come with the pointer"
        );
        assert!(
            !drawn(cx, "series-mark", &id),
            "the series mark is still drawn under the pointer"
        );

        leave(cx);
        assert_eq!(
            bounds_of(cx, "series-mark", &id),
            before,
            "the series mark is not back where it was"
        );
    }
}
