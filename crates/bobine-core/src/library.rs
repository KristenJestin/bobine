//! How a library's grid is sorted and what its tools name, the same on the desktop and the phone
//! (#20, #239): each sort in the direction that suits it, the alphabet's letters, a decade's name.

use crate::provider::FilmSort;

/// The alphabet bar: `#` for titles that do not start with a letter, then A to Z.
pub const LETTERS: [char; 27] = [
    '#', 'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I', 'J', 'K', 'L', 'M', 'N', 'O', 'P', 'Q', 'R',
    'S', 'T', 'U', 'V', 'W', 'X', 'Y', 'Z',
];

/// How a grid is ordered. Each way has the direction that suits it: the newest, the best rated
/// first, the titles from A to Z.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Sort {
    #[default]
    Added,
    Title,
    Year,
    Rating,
}

impl Sort {
    pub const ALL: [Sort; 4] = [Sort::Added, Sort::Title, Sort::Year, Sort::Rating];

    pub fn label(self) -> &'static str {
        match self {
            Sort::Added => "Date added",
            Sort::Title => "Title",
            Sort::Year => "Release year",
            Sort::Rating => "Rating",
        }
    }

    /// What the server sorts by, and whether it goes down.
    pub fn order(self) -> (FilmSort, bool) {
        match self {
            Sort::Added => (FilmSort::DateAdded, true),
            Sort::Title => (FilmSort::Title, false),
            Sort::Year => (FilmSort::ReleaseYear, true),
            Sort::Rating => (FilmSort::Rating, true),
        }
    }
}

/// `2010s`.
pub fn decade_label(decade: i32) -> String {
    format!("{decade}s")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_sort_goes_the_way_that_suits_it() {
        let orders: Vec<_> = Sort::ALL.iter().map(|s| s.order()).collect();
        assert_eq!(
            orders,
            [
                (FilmSort::DateAdded, true),
                (FilmSort::Title, false),
                (FilmSort::ReleaseYear, true),
                (FilmSort::Rating, true),
            ]
        );
    }

    #[test]
    fn the_sorts_are_named_in_english() {
        let names: Vec<_> = Sort::ALL.iter().map(|s| s.label()).collect();
        assert_eq!(names, ["Date added", "Title", "Release year", "Rating"]);
    }

    #[test]
    fn the_bar_goes_from_hash_to_z() {
        assert_eq!(LETTERS[0], '#');
        assert_eq!(LETTERS[1], 'A');
        assert_eq!(LETTERS[26], 'Z');
        assert_eq!(LETTERS.len(), 27);
    }

    #[test]
    fn a_decade_reads_in_english() {
        assert_eq!(decade_label(2010), "2010s");
    }
}
