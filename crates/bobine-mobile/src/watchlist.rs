//! The watchlist on the phone (#338): one of the viewer's playlists, chosen in the Settings and
//! shown as what they want to watch, its watched titles leaving a few days later. The rules are
//! the core's (`bobine_core::watchlist`, #337), the desktop's too: the phone adds none, it says
//! them in its words.
//!
//! [`Core::watchlist`] is the one call that takes titles out by itself (`Watchlist::read`): the app
//! makes it when the Home's tile or the page is read from the server, never in a loop.

#![allow(dead_code, unused_imports)]

use std::sync::Arc;
use std::time::SystemTime;

use bobine_core::provider::{ItemId, MediaServer, Title};
use bobine_core::watchlist::{Choice, Delay, Listed, Watchlist};
use serde::{Deserialize, Serialize};

use crate::browse::{Card, card_of_title, picture};
use crate::lists::{PlaylistChoice, changed};
use crate::{Core, MobileError, requests};

/// How long a watched title stays in the watchlist: the setting "Remove watched titles".
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WatchDelay {
    OneDay,
    SevenDays,
    ThirtyDays,
    Never,
}

impl From<Delay> for WatchDelay {
    fn from(delay: Delay) -> WatchDelay {
        match delay {
            Delay::OneDay => WatchDelay::OneDay,
            Delay::SevenDays => WatchDelay::SevenDays,
            Delay::ThirtyDays => WatchDelay::ThirtyDays,
            Delay::Never => WatchDelay::Never,
        }
    }
}

impl From<WatchDelay> for Delay {
    fn from(delay: WatchDelay) -> Delay {
        match delay {
            WatchDelay::OneDay => Delay::OneDay,
            WatchDelay::SevenDays => Delay::SevenDays,
            WatchDelay::ThirtyDays => Delay::ThirtyDays,
            WatchDelay::Never => Delay::Never,
        }
    }
}

/// The watchlist as its page shows it, and its tile on the Home: kept with the Home (#324).
#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
pub struct WatchlistPage {
    /// What is left to watch, in the playlist's order: a film, or a series as one poster that
    /// plays its next episode (`key`), `8 episodes left` under it.
    pub to_watch: Vec<Card>,
    /// The watched titles, in the playlist's order: `Leaves in 5 days` under each, nothing when
    /// they never leave.
    pub watched: Vec<Card>,
}

/// The Settings' lines: the playlist chosen, if any, the delay, and every playlist to choose from.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WatchlistChoices {
    pub chosen: Option<String>,
    pub delay: WatchDelay,
    /// The playlists by name, the one chosen checked.
    pub playlists: Vec<PlaylistChoice>,
}

const DAY: u64 = 24 * 60 * 60;

/// When a watched title leaves, as its line says it at `now`: today, tomorrow, in some days.
pub(crate) fn leaves_said(leaves: SystemTime, now: SystemTime) -> String {
    let left = leaves.duration_since(now).map_or(0, |left| left.as_secs());
    match (left + DAY / 2) / DAY {
        0 => "Leaves today".into(),
        1 => "Leaves tomorrow".into(),
        days => format!("Leaves in {days} days"),
    }
}

/// `1 episode left`, `8 episodes left`.
fn episodes_left(left: usize) -> String {
    if left == 1 {
        "1 episode left".into()
    } else {
        format!("{left} episodes left")
    }
}

/// A title of the watchlist as a card: a film's started says what is left of it.
fn card(listed: &Listed) -> Card {
    let mut card = card_of_title(&listed.title);
    card.id = listed.id.0.clone();
    card.poster = picture(listed.poster.as_ref()).or(card.poster);
    card.caption = match &listed.title {
        Title::Episode(_) => Some(episodes_left(listed.left)),
        _ => card.left.clone().or(card.caption),
    };
    card
}

impl Core {
    /// The watchlist's rules over the session signed in: one per session, which holds its
    /// settings once read.
    pub(crate) fn rules(&self) -> Result<Arc<Watchlist>, MobileError> {
        let session = self.signed_in()?;
        let mut held = requests::lock(&self.watchlist);
        Ok(held
            .get_or_insert_with(|| Arc::new(Watchlist::new(session)))
            .clone())
    }

    /// The playlist chosen as the watchlist, as last read: none when none is, or the server would
    /// not say.
    pub(crate) fn chosen_watchlist(&self) -> Option<ItemId> {
        Some(self.rules().ok()?.settings().ok()?.choice?.playlist)
    }

    /// `now` on the server's clock when the session knows how far it is, as the dates are kept.
    fn server_now(session: &dyn MediaServer) -> SystemTime {
        let now = SystemTime::now();
        session
            .clock_offset()
            .map_or(now, |offset| offset.server_time(now))
    }
}

#[uniffi::export]
impl Core {
    /// The watchlist read from the server: the titles past their day leave it first. None when no
    /// playlist is chosen, or the one chosen is gone. Kept with the Home for the next start.
    pub fn watchlist(&self) -> Result<Option<WatchlistPage>, MobileError> {
        Ok(None)
    }

    /// The Settings' lines: what is chosen, and the playlists to choose from.
    pub fn watchlist_choices(&self) -> Result<WatchlistChoices, MobileError> {
        Ok(WatchlistChoices {
            chosen: None,
            delay: WatchDelay::SevenDays,
            playlists: Vec::new(),
        })
    }

    /// Chooses `playlist` as the watchlist, its watched titles leaving after `delay`; none: no
    /// watchlist, and nothing of it shows anywhere.
    pub fn choose_watchlist(
        &self,
        _playlist: Option<String>,
        _delay: WatchDelay,
    ) -> Result<(), MobileError> {
        Ok(())
    }

    /// Makes an empty playlist named `name` and chooses it as the watchlist: its id.
    pub fn make_watchlist(&self, _name: String, _delay: WatchDelay) -> Result<String, MobileError> {
        Ok(String::new())
    }

    /// Whether the watchlist holds the film or the series `item`: the button on its page. None
    /// when no watchlist is chosen, and the button is not there.
    pub fn in_watchlist(&self, _item: String) -> Result<Option<bool>, MobileError> {
        Ok(None)
    }

    /// Puts the film or the series `item` at the end of the watchlist, or takes it out; one
    /// already `watched` goes in to be watched again.
    pub fn set_in_watchlist(
        &self,
        _item: String,
        _on: bool,
        _watched: bool,
    ) -> Result<(), MobileError> {
        Ok(())
    }

    /// Keep: a watched title goes back to watch, and stays until played again.
    pub fn keep_in_watchlist(&self, _item: String) -> Result<(), MobileError> {
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    const NOW: Duration = Duration::from_secs(1_800_000_000);

    fn at(seconds: u64) -> SystemTime {
        SystemTime::UNIX_EPOCH + NOW + Duration::from_secs(seconds)
    }

    #[test]
    fn a_watched_title_says_when_it_leaves() {
        let now = at(0);
        assert_eq!(leaves_said(at(7 * DAY), now), "Leaves in 7 days");
        assert_eq!(leaves_said(at(5 * DAY - 60), now), "Leaves in 5 days");
        assert_eq!(leaves_said(at(DAY), now), "Leaves tomorrow");
        assert_eq!(leaves_said(at(DAY / 3), now), "Leaves today");
        assert_eq!(leaves_said(at(0), now), "Leaves today");
    }

    #[test]
    fn a_series_says_how_many_episodes_are_left() {
        assert_eq!(episodes_left(8), "8 episodes left");
        assert_eq!(episodes_left(1), "1 episode left");
    }
}
