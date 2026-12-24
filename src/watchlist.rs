//! The words of the watchlist on the desktop (#339), and what its tile and its page show of what
//! the core sorted. The rules are the core's (`bobine_core::watchlist`): none are added here.

use std::time::{Duration, SystemTime};

use bobine::provider::{ItemId, Playlist, Title};

pub use bobine_core::watchlist::{Choice, Delay, Listed, Shown, WatchedTitle, Watchlist, off};

use crate::home_page;
use crate::lists::plural;

/// Its name, on the tile, the page, the buttons and the settings.
pub const NAME: &str = "Watchlist";
/// The heading of the titles watched, on the page.
pub const WATCHED: &str = "Watched";
/// What puts a watched title back to watch.
pub const KEEP: &str = "Keep";
/// The settings' line for the delay.
pub const DELAY: &str = "Remove watched titles";
/// The settings' choice of no watchlist.
pub const NONE: &str = "None";
/// What the window says when the server did not take a choice of the settings.
pub const NOT_SAVED: &str = "The watchlist could not be changed.";
/// What the page says while it holds nothing to watch.
pub const NOTHING: &str = "Nothing left to watch.";

const DAY: Duration = Duration::from_secs(24 * 60 * 60);

/// `24 to watch`.
pub fn to_watch(count: usize) -> String {
    format!("{count} to watch")
}

/// The line under a title to watch: a series' episodes left, a film's time left once started,
/// else its year.
pub fn caption(listed: &Listed) -> String {
    if matches!(listed.title, Title::Episode(_)) {
        return plural(listed.left, "episode left", "episodes left");
    }
    home_page::time_left(&listed.title)
        .or_else(|| home_page::card_lines(&listed.title).1)
        .unwrap_or_default()
}

/// The name of a title of the watchlist: a film's, or its series'.
pub fn name(listed: &Listed) -> String {
    home_page::card_lines(&listed.title).0
}

/// When a watched title leaves the playlist, counted in whole days from `now`, the last one
/// begun counting as one: `Leaves in 5 days`, `Leaves tomorrow`; `Stays` when it never does.
pub fn leaves(leaves: Option<SystemTime>, now: SystemTime) -> String {
    let Some(leaves) = leaves else {
        return "Stays".into();
    };
    let left = leaves.duration_since(now).unwrap_or_default();
    let days = left.as_secs().div_ceil(DAY.as_secs());
    match days {
        0 => "Leaves today".into(),
        1 => "Leaves tomorrow".into(),
        days => format!("Leaves in {days} days"),
    }
}

/// The settings' choices of a watchlist: none, then the playlists by name.
pub fn choices(playlists: &[Playlist]) -> Vec<(Option<ItemId>, String)> {
    std::iter::once((None, NONE.to_string()))
        .chain(
            playlists
                .iter()
                .map(|playlist| (Some(playlist.id.clone()), playlist.name.clone())),
        )
        .collect()
}

/// The posters the tile fans out: those of the next titles to watch, three at most, the first
/// in front.
pub fn fan(shown: &Shown) -> Vec<&bobine::provider::ImageRef> {
    shown
        .to_watch
        .iter()
        .filter_map(|listed| listed.poster.as_ref())
        .take(3)
        .collect()
}

/// `title` put back to watch at once, before the server answers: out of the watched, at the
/// end of what is left to watch. Whether it was there.
pub fn kept(shown: &mut Shown, title: &ItemId) -> bool {
    let Some(at) = shown.watched.iter().position(|w| &w.listed.id == title) else {
        return false;
    };
    let watched = shown.watched.remove(at);
    shown.to_watch.push(watched.listed);
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::{FakeServer, NOW};
    use bobine::provider::MediaServer;
    use std::time::UNIX_EPOCH;

    fn now() -> SystemTime {
        UNIX_EPOCH + Duration::from_secs(NOW as u64)
    }

    fn shown(server: &FakeServer) -> Shown {
        let entries = server
            .playlist_titles(&ItemId("playlist-watchlist".into()))
            .unwrap();
        let sorted =
            bobine_core::watchlist::sort(&entries, Delay::SevenDays, &Default::default(), now());
        Shown {
            choice: Choice {
                playlist: ItemId("playlist-watchlist".into()),
                delay: Delay::SevenDays,
            },
            to_watch: sorted.to_watch,
            watched: sorted.watched,
        }
    }

    #[test]
    fn the_tile_says_how_many_titles_are_left_to_watch() {
        assert_eq!(to_watch(24), "24 to watch");
        assert_eq!(to_watch(1), "1 to watch");
    }

    #[test]
    fn a_series_is_one_poster_that_says_how_many_episodes_are_left() {
        let shown = shown(&FakeServer::new(12, true));
        let series = shown
            .to_watch
            .iter()
            .find(|listed| listed.id == ItemId("series-1".into()))
            .expect("the series is to watch");
        assert_eq!(caption(series), "1 episode left");
        let mut more = series.clone();
        more.left = 8;
        assert_eq!(caption(&more), "8 episodes left");
        // A film says its year, or the time left once started.
        let film = shown
            .to_watch
            .iter()
            .find(|listed| listed.id == ItemId("film-1".into()))
            .unwrap();
        assert_eq!(caption(film), "2024");
        let started = shown
            .to_watch
            .iter()
            .find(|listed| listed.id == ItemId("film-0".into()))
            .unwrap();
        assert!(caption(started).ends_with("left"), "{}", caption(started));
    }

    #[test]
    fn a_watched_title_says_when_it_leaves() {
        let day = DAY;
        assert_eq!(leaves(Some(now() + day * 5), now()), "Leaves in 5 days");
        assert_eq!(
            leaves(Some(now() + day * 4 + Duration::from_secs(60)), now()),
            "Leaves in 5 days",
            "the day begun counts"
        );
        assert_eq!(leaves(Some(now() + day), now()), "Leaves tomorrow");
        assert_eq!(leaves(Some(now()), now()), "Leaves today");
        assert_eq!(leaves(None, now()), "Stays");
    }

    #[test]
    fn the_settings_offer_no_watchlist_then_each_playlist() {
        let server = FakeServer::new(12, true);
        let playlists = server.playlists(Some(0)).unwrap();
        let names: Vec<String> = choices(&playlists).into_iter().map(|c| c.1).collect();
        assert_eq!(names, ["None", "Late night", "Watchlist"]);
        assert_eq!(choices(&playlists)[0].0, None);
    }

    #[test]
    fn the_tile_fans_the_posters_of_the_next_titles_to_watch() {
        let shown = shown(&FakeServer::new(12, true));
        let fanned = fan(&shown);
        assert!(fanned.len() <= 3);
        assert_eq!(fanned.first().copied(), shown.to_watch[0].poster.as_ref());
    }

    #[test]
    fn keep_puts_a_watched_title_back_to_watch_at_once() {
        // The second series' one episode in the playlist is watched.
        let mut shown = shown(&FakeServer::new(12, true));
        let series = ItemId("series-2".into());
        assert!(shown.watched.iter().any(|w| w.listed.id == series));
        assert!(kept(&mut shown, &series));
        assert!(shown.watched.iter().all(|w| w.listed.id != series));
        assert_eq!(shown.to_watch.last().unwrap().id, series);
        assert!(!kept(&mut shown, &series), "already back");
    }
}
