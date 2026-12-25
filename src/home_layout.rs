//! Which rows the Home shows and in which order (#375), apart from the window. The viewer's
//! choice is kept per account by names that stay, a library by its id: the phone's names
//! (`HomeLayout.kt`), so that the two read alike. Nothing here draws.

use std::collections::BTreeSet;

use serde::{Deserialize, Serialize};

pub const FEATURED: &str = "featured";
pub const CONTINUE_WATCHING: &str = "continue-watching";
/// The watchlist's tile (#338): only while a watchlist is chosen.
pub const WATCHLIST: &str = "watchlist";
pub const NEXT_UP: &str = "next-up";
pub const DOWNLOADED: &str = "downloaded";
/// What a library gained lately: `library:<id>`.
const LIBRARY: &str = "library:";

/// What the viewer chose: the rows' names in order, and those hidden. A name the Home does not
/// know now (a library away, a row of the phone's) stays in it, so that it holds when it is
/// back.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct HomeLayout {
    pub order: Vec<String>,
    pub hidden: BTreeSet<String>,
}

/// A row of the Home.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Row {
    /// The featured picture: the page's header, always first.
    Featured,
    ContinueWatching,
    Watchlist,
    NextUp,
    Downloaded,
    /// What the `n`th library of the server gained lately.
    Library(usize),
}

impl Row {
    /// Its name in the settings; `libraries` are the server's ids, in its order.
    pub fn name(self, libraries: &[&str]) -> String {
        match self {
            Row::Library(at) => format!("{LIBRARY}{}", libraries[at]),
            _ => self.fixed_name().to_string(),
        }
    }

    /// What Edit Home calls it; `names` are the libraries' names, in the server's order.
    pub fn label(self, names: &[&str]) -> String {
        match self {
            Row::Featured => "Featured picture".into(),
            Row::ContinueWatching => "Continue watching".into(),
            Row::Watchlist => crate::watchlist::NAME.into(),
            Row::NextUp => "Next up".into(),
            Row::Downloaded => "Downloaded".into(),
            Row::Library(at) => format!("Recently added in {}", names[at]),
        }
    }

    fn fixed_name(self) -> &'static str {
        match self {
            Row::Featured => FEATURED,
            Row::ContinueWatching => CONTINUE_WATCHING,
            Row::Watchlist => WATCHLIST,
            Row::NextUp => NEXT_UP,
            Row::Downloaded => DOWNLOADED,
            Row::Library(_) => LIBRARY,
        }
    }

    /// Whether it is named `name`, without making its name: the Home asks at every frame.
    fn is(self, name: &str, libraries: &[&str]) -> bool {
        match self {
            Row::Library(at) => name.strip_prefix(LIBRARY) == Some(libraries[at]),
            _ => name == self.fixed_name(),
        }
    }
}

/// The row named `name` on a Home of these `libraries`, with the `watchlist`'s tile or not.
fn named(name: &str, libraries: &[&str], watchlist: bool) -> Option<Row> {
    Some(match name {
        FEATURED => Row::Featured,
        CONTINUE_WATCHING => Row::ContinueWatching,
        WATCHLIST if watchlist => Row::Watchlist,
        NEXT_UP => Row::NextUp,
        DOWNLOADED => Row::Downloaded,
        _ => {
            let id = name.strip_prefix(LIBRARY)?;
            Row::Library(libraries.iter().position(|library| *library == id)?)
        }
    })
}

/// A row in its place, and whether the Home shows it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Slot {
    pub row: Row,
    pub shown: bool,
}

/// The rows of a Home whose server has `libraries` (their ids, in its order), in the order
/// `kept` says; none kept is today's Home, every row shown. The featured picture is first
/// whatever the order. A library `kept` does not name comes at the end, shown; one that left
/// the server is left out. The `watchlist`'s tile, while one is chosen, comes under Continue
/// watching until the viewer moves it.
pub fn slots(kept: Option<&HomeLayout>, libraries: &[&str], watchlist: bool) -> Vec<Slot> {
    let empty = HomeLayout::default();
    let kept = kept.unwrap_or(&empty);
    let mut rows = vec![Row::Featured];
    for row in kept
        .order
        .iter()
        .filter_map(|name| named(name, libraries, watchlist))
    {
        if !rows.contains(&row) {
            rows.push(row);
        }
    }
    let today = [Row::ContinueWatching, Row::NextUp, Row::Downloaded]
        .into_iter()
        .chain((0..libraries.len()).map(Row::Library));
    for row in today {
        if !rows.contains(&row) {
            rows.push(row);
        }
    }
    if watchlist && !rows.contains(&Row::Watchlist) {
        let under = rows.iter().position(|row| *row == Row::ContinueWatching);
        rows.insert(under.map_or(rows.len(), |at| at + 1), Row::Watchlist);
    }
    rows.into_iter()
        .map(|row| Slot {
            row,
            shown: !kept.hidden.iter().any(|name| row.is(name, libraries)),
        })
        .collect()
}

/// Whether the row at `at` can move one place up or down: the featured picture neither moves
/// nor is passed over.
pub fn can_move(slots: &[Slot], at: usize, up: bool) -> bool {
    let to = if up { at.checked_sub(1) } else { Some(at + 1) };
    let movable = |at: usize| slots.get(at).is_some_and(|slot| slot.row != Row::Featured);
    movable(at) && to.is_some_and(movable)
}

/// These rows, the one at `at` moved one place up or down when it can.
pub fn moved(slots: &[Slot], at: usize, up: bool) -> Vec<Slot> {
    let mut slots = slots.to_vec();
    if can_move(&slots, at, up) {
        slots.swap(at, if up { at - 1 } else { at + 1 });
    }
    slots
}

/// What to keep of these rows: their names in order, then those `kept` holds that they do not
/// know, which stay for when their row is back.
pub fn layout(slots: &[Slot], libraries: &[&str], kept: Option<&HomeLayout>) -> HomeLayout {
    let mut layout = HomeLayout {
        order: slots.iter().map(|slot| slot.row.name(libraries)).collect(),
        hidden: (slots.iter())
            .filter(|slot| !slot.shown)
            .map(|slot| slot.row.name(libraries))
            .collect(),
    };
    let known = |name: &str| slots.iter().any(|slot| slot.row.is(name, libraries));
    if let Some(kept) = kept {
        for name in &kept.order {
            if !known(name.as_str()) && !layout.order.contains(name) {
                layout.order.push(name.clone());
            }
        }
        let away = kept.hidden.iter().filter(|name| !known(name.as_str()));
        layout.hidden.extend(away.cloned());
    }
    layout
}

/// What a row of the Home's shape draws while the page waits.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Shape {
    Wide,
    Posters,
}

/// The rows of the Home's shape, in order: today's, a wide row for Continue watching and rows of
/// posters for what the libraries gained, three at most. A hidden row has none. Before the
/// libraries are known, those `kept` names stand for them, or two rows when it names none.
pub fn shapes(kept: Option<&HomeLayout>) -> Vec<Shape> {
    let order: &[String] = match kept {
        Some(kept) => &kept.order,
        None => &[],
    };
    let hidden = |name: &str| kept.is_some_and(|kept| kept.hidden.contains(name));
    let mut rows: Vec<(&str, Shape)> = Vec::new();
    for name in order {
        let shape = if name == CONTINUE_WATCHING {
            Shape::Wide
        } else if name.starts_with(LIBRARY) {
            Shape::Posters
        } else {
            continue;
        };
        if !rows.iter().any(|(placed, _)| *placed == name.as_str()) {
            rows.push((name.as_str(), shape));
        }
    }
    if !rows.iter().any(|(name, _)| *name == CONTINUE_WATCHING) {
        rows.push((CONTINUE_WATCHING, Shape::Wide));
    }
    if !order.iter().any(|name| name.starts_with(LIBRARY)) {
        rows.extend([(LIBRARY, Shape::Posters); 2]);
    }
    rows.into_iter()
        .filter(|&(name, _)| !hidden(name))
        .map(|(_, shape)| shape)
        .take(3)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIBRARIES: [&str; 2] = ["series", "films"];

    fn rows(slots: &[Slot]) -> Vec<Row> {
        slots.iter().map(|slot| slot.row).collect()
    }

    fn hidden(slots: &[Slot]) -> Vec<Row> {
        (slots.iter())
            .filter(|slot| !slot.shown)
            .map(|slot| slot.row)
            .collect()
    }

    fn kept(order: &[&str], hidden: &[&str]) -> HomeLayout {
        HomeLayout {
            order: order.iter().map(|name| name.to_string()).collect(),
            hidden: hidden.iter().map(|name| name.to_string()).collect(),
        }
    }

    #[test]
    fn never_changed_the_rows_and_their_order_are_todays() {
        let today = slots(None, &LIBRARIES, false);
        assert_eq!(
            rows(&today),
            [
                Row::Featured,
                Row::ContinueWatching,
                Row::NextUp,
                Row::Downloaded,
                Row::Library(0),
                Row::Library(1),
            ],
            "today's Home"
        );
        assert_eq!(
            hidden(&today),
            [],
            "every row shown, the featured picture too"
        );
        assert_eq!(
            rows(&slots(None, &LIBRARIES, true))[..4],
            [
                Row::Featured,
                Row::ContinueWatching,
                Row::Watchlist,
                Row::NextUp
            ],
            "the watchlist's tile under Continue watching"
        );
    }

    #[test]
    fn the_names_are_the_phones() {
        assert_eq!(
            [FEATURED, CONTINUE_WATCHING, WATCHLIST, NEXT_UP],
            ["featured", "continue-watching", "watchlist", "next-up"]
        );
        assert_eq!(Row::Library(1).name(&LIBRARIES), "library:films");
        assert_eq!(Row::Downloaded.name(&LIBRARIES), "downloaded");
    }

    #[test]
    fn a_row_hidden_is_left_out_and_shown_again_is_back_at_its_place() {
        let today = slots(None, &LIBRARIES, false);
        let mut off = today.clone();
        off[2].shown = false;
        let kept_off = layout(&off, &LIBRARIES, None);
        assert!(kept_off.hidden.contains(NEXT_UP), "{kept_off:?}");
        let read = slots(Some(&kept_off), &LIBRARIES, false);
        assert_eq!(hidden(&read), [Row::NextUp], "Next up is hidden");
        assert_eq!(rows(&read), rows(&today), "nothing else moved");

        let mut on = read;
        on[2].shown = true;
        let back = slots(Some(&layout(&on, &LIBRARIES, None)), &LIBRARIES, false);
        assert_eq!(back, today, "Next up is back at its place");
    }

    #[test]
    fn a_row_moved_up_or_down_keeps_its_new_place() {
        let today = slots(None, &LIBRARIES, false);
        let up = moved(&today, 2, true);
        assert_eq!(rows(&up)[1..3], [Row::NextUp, Row::ContinueWatching]);
        let down = moved(&up, 4, false);
        assert_eq!(rows(&down)[4..], [Row::Library(1), Row::Library(0)]);
        let read = slots(Some(&layout(&down, &LIBRARIES, None)), &LIBRARIES, false);
        assert_eq!(read, down, "the same order read back");
        assert_eq!(moved(&down, 5, false), down, "the last row goes no lower");
    }

    #[test]
    fn the_featured_picture_never_moves() {
        let today = slots(None, &LIBRARIES, false);
        assert!(!can_move(&today, 0, false), "the header does not go down");
        assert!(!can_move(&today, 1, true), "no row goes over it");
        assert_eq!(moved(&today, 1, true), today);
        let first_elsewhere = kept(&[NEXT_UP, FEATURED, CONTINUE_WATCHING], &[FEATURED]);
        let read = slots(Some(&first_elsewhere), &LIBRARIES, false);
        assert_eq!(
            rows(&read)[..3],
            [Row::Featured, Row::NextUp, Row::ContinueWatching]
        );
        assert_eq!(hidden(&read), [Row::Featured], "hidden, it stays first");
    }

    #[test]
    fn a_new_library_comes_at_the_end_shown_and_one_that_left_is_gone_without_disturbing_the_order()
    {
        let chosen = kept(
            &[
                FEATURED,
                "library:films",
                NEXT_UP,
                "library:series",
                CONTINUE_WATCHING,
                DOWNLOADED,
            ],
            &["library:series"],
        );
        let now = ["films", "music", "kids"];
        let read = slots(Some(&chosen), &now, false);
        assert_eq!(
            rows(&read),
            [
                Row::Featured,
                Row::Library(0),
                Row::NextUp,
                Row::ContinueWatching,
                Row::Downloaded,
                Row::Library(1),
                Row::Library(2),
            ],
            "the series gone, the others in their order, the new ones at the end"
        );
        assert_eq!(hidden(&read), [], "the new libraries are shown");
    }

    #[test]
    fn the_watchlist_tile_comes_under_continue_watching_until_moved() {
        let moved_tile = kept(&[FEATURED, NEXT_UP, WATCHLIST, CONTINUE_WATCHING], &[]);
        let read = slots(Some(&moved_tile), &LIBRARIES, true);
        assert_eq!(
            rows(&read)[..4],
            [
                Row::Featured,
                Row::NextUp,
                Row::Watchlist,
                Row::ContinueWatching
            ]
        );
        let without = slots(Some(&moved_tile), &LIBRARIES, false);
        assert!(
            !rows(&without).contains(&Row::Watchlist),
            "no watchlist, no tile"
        );
    }

    #[test]
    fn names_the_home_does_not_know_now_are_kept() {
        let chosen = kept(
            &["library:away", NEXT_UP, "my-list"],
            &["library:away", "my-list"],
        );
        let read = slots(Some(&chosen), &LIBRARIES, false);
        let kept_again = layout(&read, &LIBRARIES, Some(&chosen));
        assert!(
            kept_again
                .order
                .ends_with(&["library:away".into(), "my-list".into()]),
            "{kept_again:?} lost what the Home does not know"
        );
        assert!(kept_again.hidden.contains("library:away"));
        assert!(kept_again.hidden.contains("my-list"));
        assert_eq!(kept_again.order[..2], [FEATURED, NEXT_UP]);
    }

    #[test]
    fn the_shapes_follow_the_order_and_a_hidden_row_has_none() {
        use Shape::{Posters, Wide};
        assert_eq!(shapes(None), [Wide, Posters, Posters], "today's shape");
        let chosen = kept(
            &[
                FEATURED,
                "library:films",
                CONTINUE_WATCHING,
                "library:series",
            ],
            &["library:series"],
        );
        assert_eq!(shapes(Some(&chosen)), [Posters, Wide]);
        let quiet = kept(&[CONTINUE_WATCHING], &[CONTINUE_WATCHING]);
        assert_eq!(shapes(Some(&quiet)), [Posters, Posters]);
        let all = kept(&["library:films"], &[CONTINUE_WATCHING, "library:films"]);
        assert_eq!(shapes(Some(&all)), []);
    }
}
