//! Which rows the Home shows and in which order (#375), apart from the window. The viewer's
//! choice is kept per account by names that stay, a library by its id: the phone's names
//! (`HomeLayout.kt`), so that the two read alike. Nothing here draws.
#![cfg_attr(not(test), allow(dead_code))]

use std::collections::BTreeSet;

use serde::{Deserialize, Serialize};

pub const FEATURED: &str = "featured";
pub const CONTINUE_WATCHING: &str = "continue-watching";
pub const WATCHLIST: &str = "watchlist";
pub const NEXT_UP: &str = "next-up";
pub const DOWNLOADED: &str = "downloaded";

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct HomeLayout {
    pub order: Vec<String>,
    pub hidden: BTreeSet<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Row {
    Featured,
    ContinueWatching,
    Watchlist,
    NextUp,
    Downloaded,
    Library(usize),
}

impl Row {
    pub fn name(self, _libraries: &[&str]) -> String {
        String::new()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Slot {
    pub row: Row,
    pub shown: bool,
}

pub fn slots(_kept: Option<&HomeLayout>, _libraries: &[&str], _watchlist: bool) -> Vec<Slot> {
    [
        Row::Featured,
        Row::ContinueWatching,
        Row::NextUp,
        Row::Downloaded,
    ]
    .map(|row| Slot { row, shown: true })
    .into()
}

pub fn can_move(_slots: &[Slot], _at: usize, _up: bool) -> bool {
    false
}

pub fn moved(slots: &[Slot], _at: usize, _up: bool) -> Vec<Slot> {
    slots.to_vec()
}

pub fn layout(_slots: &[Slot], _libraries: &[&str], _kept: Option<&HomeLayout>) -> HomeLayout {
    HomeLayout::default()
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Shape {
    Wide,
    Posters,
}

pub fn shapes(_kept: Option<&HomeLayout>) -> Vec<Shape> {
    Vec::new()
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
