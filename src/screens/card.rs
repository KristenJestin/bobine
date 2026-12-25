//! A card that answers the pointer: a poster, or a wide card of the Home. The pointer over its
//! picture brings a veil, a play button in the middle and, on a poster, the "Favorite",
//! "Watched" and "Add to playlist" buttons in a corner; a click anywhere else opens the title's
//! page. Each card is a view of its own, kept by the shell for each card drawn: the pointer
//! coming, going and moving over it redraws that card alone, not the page around it, however
//! long the rows.

use std::cell::Cell;
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::Arc;
use std::time::Instant;

use bobine::provider::{Episode, ItemId};
use bobine::requests::{MediaKind, TmdbId};
use gpui_kit::prelude::*;
use gpui_kit::{
    AnyElement, App, Bounds, Context, Div, ElementId, Entity, IntoElement, Pixels, Render,
    RenderImage, Rgba, Role, SharedString, Stateful, Toggled, WeakEntity, Window, canvas, div, px,
    rgb, rgba,
};

use super::home::Pick;
use crate::curtain::Picture;
use crate::home_page::PlayTarget;
use crate::icons::{IconName, icon};
use crate::motion::{self, Fade};
use crate::poster_actions::{Action, Marks};
use crate::shell::Shell;
use crate::theme;

/// What a click on the card opens.
#[derive(Clone)]
pub enum Open {
    Film(ItemId),
    /// The series, and the season to open it on.
    Series(ItemId, Option<ItemId>),
    /// The title is read where the card's row holds it, when the card is clicked.
    Pick(Pick),
    /// The row around the card takes the click: nothing opens here. The episode tells this card
    /// from the one before it in the same place.
    Row(ItemId),
    /// A title of the request server: its page, in the library or to request.
    Discovered(MediaKind, TmdbId),
    /// The watchlist's tile of the Home: its page.
    Watchlist,
    /// Keep, beside a watched title of the watchlist: back to watch.
    Keep(ItemId),
}

impl Open {
    /// The title the card stands for, as text: what tells two cards of a place apart for
    /// assistive technology.
    pub(super) fn media(&self) -> Option<String> {
        match self {
            Open::Discovered(kind, tmdb) => Some(format!("{kind:?}-{tmdb}")),
            _ => self.item().map(|item| item.0.clone()),
        }
    }

    /// The title the card stands for.
    fn item(&self) -> Option<&ItemId> {
        match self {
            Open::Film(id)
            | Open::Series(id, _)
            | Open::Row(id)
            | Open::Keep(id)
            | Open::Pick(Pick::Listed(_, id)) => Some(id),
            Open::Pick(Pick::Row(titles, at)) => titles.get(*at).map(|title| title.id()),
            Open::Discovered(..) | Open::Watchlist => None,
        }
    }
}

/// What the play button starts.
#[derive(Clone)]
pub enum Play {
    /// The title is read where the card's row holds it, when the button is pressed.
    Pick(Pick),
    Target(PlayTarget),
    /// An episode of the series page, which plays as the page does and comes back to it.
    Episode(Box<Episode>),
    /// The title cannot be played: the card has no play button.
    Nothing,
}

/// A button of the corner: what the title's list says, and what the button shows now.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Shown {
    pub listed: bool,
    pub now: bool,
}

/// The buttons of a poster's corner.
#[derive(Clone)]
pub struct Quick {
    pub item: ItemId,
    /// A series goes in a playlist as its episodes.
    pub series: bool,
    pub my_list: Shown,
    pub watched: Shown,
}

impl Quick {
    /// The buttons of `item`, as its list says it stands and as the presses since left it.
    pub fn new(marks: &Marks, item: &ItemId, series: bool, in_list: bool, watched: bool) -> Self {
        let shown = |action, listed| Shown {
            listed,
            now: marks.shown(item, action, listed),
        };
        Self {
            item: item.clone(),
            series,
            my_list: shown(Action::MyList, in_list),
            watched: shown(Action::Watched, watched),
        }
    }
}

/// Draws the card around the layer the pointer brings, which goes over its picture, with its
/// marks showing as much as the second argument says: 1 in full, 0 not at all.
pub type Draw = Rc<dyn Fn(Stateful<Div>, f32) -> Div>;

/// What the card shows and offers, given by the shell at each of its draws.
#[derive(Clone)]
pub struct Offer {
    pub open: Open,
    /// The picture the card shows: the way into the player grows from it.
    pub image: Option<Arc<RenderImage>>,
    pub play: Play,
    pub quick: Option<Quick>,
    pub draw: Draw,
    /// The card's name for assistive technology ("title, year"), given only while one listens
    /// (`Window::is_a11y_active`): a card without it is no node of the tree.
    pub label: Option<SharedString>,
}

/// A card. Like the Home's header, it only reads the shell: it is drawn again with it, while the
/// shell never touches the card, which would make the card's every change redraw the shell.
pub struct Card {
    shell: WeakEntity<Shell>,
    /// Where the shell keeps what the card offers.
    name: ElementId,
    fade: Fade,
    /// The keyboard's focus ring around the picture.
    ring: Fade,
    /// Where the picture was last drawn, for the arrows.
    place: Place,
}

/// Where a card's picture was last drawn on the window.
type Place = Rc<Cell<Option<Bounds<Pixels>>>>;

impl Card {
    /// How much the layer shows at `now`.
    #[cfg(test)]
    pub fn hovered(&self, now: Instant) -> f32 {
        self.fade.level(now)
    }
}

/// A card drawn: its view, what it offers, and the shell's draw that drew it last.
struct Kept {
    view: Entity<Card>,
    offer: Offer,
    drawn: u64,
    place: Place,
}

/// The cards drawn: one view for each, forgotten once its card is no longer drawn.
#[derive(Default)]
pub struct Cards {
    views: HashMap<ElementId, Kept>,
    frame: u64,
}

impl Cards {
    /// A new draw of the shell begins: the cards not drawn by the last one go.
    pub fn new_frame(&mut self) {
        let last = self.frame;
        self.views.retain(|_, kept| kept.drawn == last);
        self.frame += 1;
    }

    /// The card `id`, showing and offering `offer`.
    pub fn view(&mut self, id: &ElementId, offer: Offer, cx: &mut Context<Shell>) -> Entity<Card> {
        let frame = self.frame;
        // Another title in the same place is another card: the pointer and the buttons of the
        // one before are not its own.
        if let Some(kept) = self.views.get_mut(id)
            && kept.offer.open.item() == offer.open.item()
        {
            kept.drawn = frame;
            kept.offer = offer;
            return kept.view.clone();
        }
        let shell = cx.weak_entity();
        let name = id.clone();
        let place = Place::default();
        let view = cx.new(|_| Card {
            shell,
            name,
            fade: Fade::new(motion::quick()),
            ring: Fade::new(motion::quick()),
            place: place.clone(),
        });
        let kept = Kept {
            view: view.clone(),
            offer,
            drawn: frame,
            place,
        };
        self.views.insert(id.clone(), kept);
        view
    }

    /// What the card `id` offers, as the shell's last draw gave it.
    pub fn offer(&self, id: &ElementId) -> Option<Offer> {
        self.views.get(id).map(|kept| kept.offer.clone())
    }

    /// The picture of the card `id`, as the last draw left it: where the way into the player
    /// grows from, and where the way out goes back to. The shell asks it while it draws as well,
    /// before the cards have been given again: the draw before still stands then.
    pub fn picture(&self, id: &ElementId) -> Option<Picture> {
        let kept = (self.views.get(id)).filter(|kept| kept.drawn + 1 >= self.frame)?;
        Some(Picture {
            at: id.clone(),
            item: kept.offer.open.item()?.clone(),
            image: kept.offer.image.clone()?,
            bounds: kept.place.get()?,
        })
    }

    /// The cards of the last draw, and where their pictures were: one drawn by the draw before
    /// it is still kept, at a place it is no longer at.
    pub fn places(&self) -> Vec<(ElementId, Bounds<Pixels>)> {
        self.views
            .iter()
            .filter(|(_, kept)| kept.drawn == self.frame)
            .filter_map(|(id, kept)| Some((id.clone(), kept.place.get()?)))
            .collect()
    }

    /// The card `id` draws again.
    pub fn notify(&self, id: &ElementId, cx: &mut App) {
        if let Some(kept) = self.views.get(id) {
            cx.notify(kept.view.entity_id());
        }
    }

    #[cfg(test)]
    pub fn ids(&self) -> Vec<ElementId> {
        self.views.keys().cloned().collect()
    }

    #[cfg(test)]
    pub fn find(&self, id: &ElementId) -> Option<Entity<Card>> {
        self.views.get(id).map(|kept| kept.view.clone())
    }
}

/// What a click on a card opens; Enter on the card the ring is on.
pub fn open_card(shell: &mut Shell, open: Open, cx: &mut Context<Shell>) {
    match open {
        Open::Film(id) => shell.open_film(id, cx),
        Open::Series(id, season) => shell.open_series_on(id, season, cx),
        Open::Pick(pick) => {
            if let Some(title) = pick.title(shell.list.as_ref().map(|l| &l.grid)) {
                shell.open_title(&title, cx);
            }
        }
        Open::Row(_) => {}
        Open::Discovered(kind, tmdb) => shell.open_discovered(kind, tmdb, cx),
        Open::Watchlist => shell.open_watchlist(cx),
        Open::Keep(id) => shell.keep_watched(id, cx),
    }
}

/// What the play button of the card `at` starts; P on the card the ring is on.
pub fn play_card(
    shell: &mut Shell,
    at: &ElementId,
    play: Play,
    window: &mut Window,
    cx: &mut Context<Shell>,
) {
    shell.clicked_on(at.clone());
    let target = match play {
        Play::Nothing => None,
        Play::Episode(episode) => return shell.play_episode(*episode, window, cx),
        Play::Target(target) => Some(target),
        Play::Pick(pick) => pick
            .title(shell.list.as_ref().map(|list| &list.grid))
            .map(|title| PlayTarget::of(&title)),
    };
    match target {
        Some(target) => shell.play_from_home(target, window, cx),
        None => shell.forget_click(),
    }
}

/// The keyboard's focus ring: a coral line just inside the picture's edge.
fn ring_outline(name: &ElementId, level: f32) -> Div {
    div()
        .debug_selector(|| format!("card-ring {name}"))
        .absolute()
        .inset_0()
        .rounded(px(theme::RADIUS))
        .border_2()
        .border_color(theme::brand())
        .opacity(level)
}

impl Render for Card {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let now = Instant::now();
        let Some(shell) = self.shell.upgrade() else {
            return div().into_any_element();
        };
        let (offer, ringed) = {
            let shell = shell.read(cx);
            #[cfg(any(test, feature = "harness"))]
            shell
                .draws
                .borrow_mut()
                .cards
                .push((self.name.clone(), now));
            (shell.cards.offer(&self.name), shell.ring.on(&self.name))
        };
        let Some(offer) = offer else {
            return div().into_any_element();
        };
        self.ring.set(ringed, now);
        let ring = self.ring.level(now);
        if self.ring.moving(now) {
            window.request_animation_frame();
        }
        let level = self.fade.level(now);
        if self.fade.moving(now) {
            window.request_animation_frame();
        }
        // The buttons come with the pointer: unseen, they would take the clicks that open the
        // page. Assistive technology has no pointer: they are there, unseen, while it listens,
        // and let the pointer through to the card.
        let unseen = !self.fade.visible(now);
        let shown = !unseen || window.is_a11y_active();
        // On a narrow poster the corner's buttons would cover its marks: they give way as the
        // buttons come. They follow the fade, not the buttons, which assistive technology keeps
        // there unseen.
        let marks = if offer.quick.is_some() {
            1. - level
        } else {
            1.
        };
        let play = (shown && !matches!(offer.play, Play::Nothing))
            .then(|| self.play_button(offer.play, unseen, window, cx));
        let quick = (offer.quick)
            .filter(|_| shown)
            .map(|quick| self.corner(quick, unseen, window, cx));
        let name = &self.name;
        let layer = div()
            .id("card-hover")
            .debug_selector(|| format!("card-hover {name}"))
            .absolute()
            .inset_0()
            .flex()
            .items_center()
            .justify_center()
            // A veil of black that comes with the pointer.
            .bg(rgba((0x66 as f32 * level) as u32))
            .on_hover(cx.listener(|card, hovered: &bool, _, cx| {
                card.fade.set(*hovered, Instant::now());
                cx.notify();
            }))
            .children(play.map(|play| play.opacity(level)))
            .children(quick.map(|quick| quick.opacity(level)))
            .children((ring > 0.).then(|| ring_outline(name, ring)))
            .child({
                let place = self.place.clone();
                canvas(move |bounds, _, _| place.set(Some(bounds)), |_, _, _, _| {})
                    .absolute()
                    .size_full()
            });
        let shell = self.shell.clone();
        let open = offer.open;
        (offer.draw)(layer, marks)
            .id("card")
            .when_some(offer.label, |card, label| {
                card.role(Role::Link).aria_label(label)
            })
            .cursor_pointer()
            .on_click(move |_, _, cx| {
                let open = open.clone();
                shell
                    .update(cx, |shell, cx| open_card(shell, open, cx))
                    .ok();
            })
            .into_any_element()
    }
}

impl Card {
    fn play_button(
        &self,
        play: Play,
        unseen: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Stateful<Div> {
        let (shell, name) = (self.shell.clone(), self.name.clone());
        let button = theme::eased(
            "play",
            theme::Shades {
                rest: rgb(0xffffff),
                hover: rgb(0xe4e4e7),
                press: rgb(0xd4d4d8),
            },
            window,
            cx,
        )
        .debug_selector(|| format!("card-play {}", self.name))
        .role(Role::Button)
        .aria_label("Play")
        .size(px(48.))
        .rounded_full()
        .flex()
        .items_center()
        .justify_center()
        .text_color(rgb(0x000000))
        .cursor_pointer()
        .child(icon(IconName::Play, 22.));
        // A click on the button plays; it never opens the page behind it.
        theme::on_press(button, unseen, move |_, window, cx| {
            cx.stop_propagation();
            let play = play.clone();
            shell
                .update(cx, |shell, cx| play_card(shell, &name, play, window, cx))
                .ok();
        })
    }

    /// "Favorite", "Watched" and "Add to playlist", side by side in the top right corner.
    fn corner(
        &self,
        quick: Quick,
        unseen: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> Div {
        let my_list = self.quick_button(
            Action::MyList,
            &quick,
            (IconName::Plus, IconName::CheckCircle),
            unseen,
            window,
            cx,
        );
        let watched = self.quick_button(
            Action::Watched,
            &quick,
            (IconName::Check, IconName::Check),
            unseen,
            window,
            cx,
        );
        let add = self.playlist_button(&quick, unseen, window, cx);
        div()
            .absolute()
            .top(px(8.))
            .right(px(8.))
            .flex()
            .gap(px(6.))
            .child(my_list)
            .child(watched)
            .child(add)
    }

    /// "Add to playlist": the menu opens under it.
    fn playlist_button(
        &self,
        quick: &Quick,
        unseen: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let (item, series, watched) = (quick.item.clone(), quick.series, quick.watched.now);
        let bounds: Rc<Cell<Option<Bounds<Pixels>>>> = Rc::default();
        let drawn = bounds.clone();
        let shell = self.shell.clone();
        let button = theme::eased(
            "playlist",
            theme::Shades {
                rest: rgba(0x09090acc),
                hover: rgba(0x2e2e33ee),
                press: rgba(0x3a3a40ee),
            },
            window,
            cx,
        )
        .debug_selector(|| format!("card-playlist {}", self.name))
        .role(Role::Button)
        .aria_label("Add to playlist")
        .size(px(30.))
        .rounded_full()
        .flex()
        .items_center()
        .justify_center()
        .cursor_pointer()
        .child(icon(IconName::ListPlus, 14.));
        // Like the play button, it never opens the page behind it.
        let button = theme::on_press(button, unseen, move |_, _, cx| {
            cx.stop_propagation();
            let item = item.clone();
            let at = bounds.get();
            shell
                .update(cx, |shell, cx| {
                    shell.open_playlist_menu(item, series, watched, at, cx)
                })
                .ok();
        });
        div()
            .relative()
            .child(button)
            .child(
                canvas(move |at, _, _| drawn.set(Some(at)), |_, _, _, _| {})
                    .absolute()
                    .inset_0(),
            )
            .into_any_element()
    }

    /// A small round button, filled with the accent while it is on; the change eases.
    fn quick_button(
        &self,
        action: Action,
        quick: &Quick,
        (off, on): (IconName, IconName),
        unseen: bool,
        window: &mut Window,
        cx: &mut Context<Self>,
    ) -> AnyElement {
        let (label, name, shown) = match action {
            Action::MyList => ("my-list", "Favorite", quick.my_list),
            Action::Watched => ("watched", "Watched", quick.watched),
        };
        let fade =
            window.use_keyed_state(SharedString::from(format!("{label}-fade")), cx, |_, _| {
                Fade::starting_at(motion::quick(), shown.now)
            });
        let now = Instant::now();
        fade.update(cx, |fade, _| fade.set(shown.now, now));
        let fade = *fade.read(cx);
        let level = fade.level(now);
        if fade.moving(now) {
            window.request_animation_frame();
        }
        let dark: Rgba = rgba(0x09090acc);
        let shell = self.shell.clone();
        let item = quick.item.clone();
        let size = 14.;
        let button = theme::eased(
            label,
            theme::Shades {
                rest: motion::mix(dark, theme::accent(), level),
                hover: motion::mix(rgba(0x2e2e33ee), theme::accent(), level),
                press: motion::mix(rgba(0x3a3a40ee), theme::accent(), level),
            },
            window,
            cx,
        )
        .debug_selector(|| format!("card-{label} {}", self.name))
        .role(Role::Button)
        .aria_label(name)
        .aria_toggled(Toggled::from(shown.now))
        .size(px(30.))
        .rounded_full()
        .flex()
        .items_center()
        .justify_center()
        .text_color(motion::mix(theme::text(), theme::background(), level))
        .cursor_pointer()
        .child(
            div()
                .relative()
                .size(px(size))
                .child(icon(off, size).absolute().inset_0().opacity(1. - level))
                .child(icon(on, size).absolute().inset_0().opacity(level)),
        );
        // Like the play button, it never opens the page behind it.
        theme::on_press(button, unseen, move |_, _, cx| {
            cx.stop_propagation();
            let item = item.clone();
            shell
                .update(cx, |shell, cx| {
                    shell.press_poster(item, action, shown.listed, cx)
                })
                .ok();
        })
        .into_any_element()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_keyboard_focus_ring_is_the_brand_coral() {
        let mut ring = ring_outline(&"card".into(), 1.);
        let mut coral = div().border_color(theme::brand());
        assert_eq!(
            format!("{:?}", ring.style().border_color),
            format!("{:?}", coral.style().border_color)
        );
    }
}
