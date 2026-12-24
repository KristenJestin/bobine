//! The watchlist on the phone (#338): one of the viewer's playlists, chosen in the Settings and
//! shown as what they want to watch, its watched titles leaving a few days later. The rules are
//! the core's (`bobine_core::watchlist`, #337), the desktop's too: the phone adds none, it says
//! them in its words.
//!
//! [`Core::watchlist`] is the one call that takes titles out by itself (`Watchlist::read`): the app
//! makes it when the Home's tile or the page is read from the server, never in a loop.

use std::collections::HashSet;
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

/// The ids of the films and series `page` holds, watched or not.
fn held_ids(page: &WatchlistPage) -> HashSet<String> {
    page.to_watch
        .iter()
        .chain(&page.watched)
        .map(|card| card.id.clone())
        .collect()
}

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
    ///
    /// The lock is taken before the session is read: a sign-out and a sign-in in between clear it
    /// (`set_session`) after this, never before, so the last account's rules never stay for the next.
    pub(crate) fn rules(&self) -> Result<Arc<Watchlist>, MobileError> {
        let mut held = requests::lock(&self.watchlist);
        if let Some(rules) = held.as_ref() {
            return Ok(rules.clone());
        }
        let rules = Arc::new(Watchlist::new(self.signed_in()?));
        *held = Some(rules.clone());
        Ok(rules)
    }

    /// The playlist chosen as the watchlist, as last read: none when none is, or the server would
    /// not say.
    pub(crate) fn chosen_watchlist(&self) -> Option<ItemId> {
        Some(self.rules().ok()?.settings().ok()?.choice?.playlist)
    }

    /// What the watchlist holds now: `page`'s titles, or nothing known.
    fn hold(&self, page: Option<&WatchlistPage>) {
        *requests::lock(&self.watchlist_held) = page.map(held_ids);
    }

    /// `page`'s titles, unless the watchlist was read or changed since: the Home kept at the last start.
    pub(crate) fn hold_if_unknown(&self, page: &WatchlistPage) {
        requests::lock(&self.watchlist_held).get_or_insert_with(|| held_ids(page));
    }

    /// The film or the series `item` put in or taken out; what was not known stays so.
    fn held(&self, item: &str, on: bool) {
        if let Some(ids) = requests::lock(&self.watchlist_held).as_mut() {
            if on {
                ids.insert(item.to_string());
            } else {
                ids.remove(item);
            }
        }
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
        let session = self.signed_in()?;
        let shown = self.rules()?.read(SystemTime::now())?;
        let now = Self::server_now(session.as_ref());
        let page = shown.map(|shown| WatchlistPage {
            to_watch: shown.to_watch.iter().map(card).collect(),
            watched: shown
                .watched
                .iter()
                .map(|watched| Card {
                    caption: watched.leaves.map(|leaves| leaves_said(leaves, now)),
                    ..card(&watched.listed)
                })
                .collect(),
        });
        self.keep_home(session.as_ref(), |kept| kept.watchlist = page.clone());
        self.hold(page.as_ref());
        Ok(page)
    }

    /// The Settings' lines: what is chosen, and the playlists to choose from.
    pub fn watchlist_choices(&self) -> Result<WatchlistChoices, MobileError> {
        let settings = self.rules()?.settings()?;
        let chosen = settings
            .choice
            .as_ref()
            .map(|choice| choice.playlist.0.clone());
        let playlists = self.signed_in()?.playlists(Some(0))?;
        Ok(WatchlistChoices {
            delay: settings
                .choice
                .map_or(Delay::default(), |choice| choice.delay)
                .into(),
            playlists: playlists
                .into_iter()
                .map(|playlist| PlaylistChoice {
                    holds: chosen.as_deref() == Some(playlist.id.0.as_str()),
                    id: playlist.id.0,
                    name: playlist.name,
                })
                .collect(),
            chosen,
        })
    }

    /// Chooses `playlist` as the watchlist, its watched titles leaving after `delay`; none: no
    /// watchlist, and nothing of it shows anywhere.
    pub fn choose_watchlist(
        &self,
        playlist: Option<String>,
        delay: WatchDelay,
    ) -> Result<(), MobileError> {
        let session = self.signed_in()?;
        let rules = self.rules()?;
        let before = rules.settings()?.choice.map(|choice| choice.playlist.0);
        rules.choose(playlist.clone().map(|playlist| Choice {
            playlist: ItemId(playlist),
            delay: delay.into(),
        }))?;
        // Another playlist's titles are not this one's: the next read keeps it.
        if before != playlist {
            self.keep_home(session.as_ref(), |kept| kept.watchlist = None);
            self.hold(None);
        }
        Ok(())
    }

    /// Makes an empty playlist named `name` and chooses it as the watchlist: its id.
    pub fn make_watchlist(&self, name: String, delay: WatchDelay) -> Result<String, MobileError> {
        let made = self
            .signed_in()?
            .make_playlist(name.trim())
            .map_err(changed)?;
        self.choose_watchlist(Some(made.0.clone()), delay)?;
        Ok(made.0)
    }

    /// Whether the watchlist holds the film or the series `item`: the button on its page. None
    /// when no watchlist is chosen, and the button is not there.
    pub fn in_watchlist(&self, item: String) -> Result<Option<bool>, MobileError> {
        let rules = self.rules()?;
        if rules.settings()?.choice.is_none() {
            self.hold(None);
            return Ok(None);
        }
        let holds = rules.holds(&ItemId(item.clone()))?;
        self.held(&item, holds);
        Ok(Some(holds))
    }

    /// Whether the watchlist held the film or the series `item` at its last read, with what the
    /// phone changed since: no request, so that a title's page and a long press show their
    /// button at once. None while unknown, and with no watchlist chosen.
    pub fn in_watchlist_known(&self, item: String) -> Option<bool> {
        requests::lock(&self.watchlist_held)
            .as_ref()
            .map(|ids| ids.contains(&item))
    }

    /// Puts the film or the series `item` at the end of the watchlist, or takes it out; one
    /// already `watched` goes in to be watched again.
    pub fn set_in_watchlist(
        &self,
        item: String,
        on: bool,
        watched: bool,
    ) -> Result<(), MobileError> {
        let rules = self.rules()?;
        let id = ItemId(item.clone());
        let done = if on {
            rules.add(&id, watched, SystemTime::now()).map(|_| ())
        } else {
            rules.remove(&id)
        };
        done.map_err(changed)?;
        self.held(&item, on);
        Ok(())
    }

    /// Keep: a watched title goes back to watch, and stays until played again.
    pub fn keep_in_watchlist(&self, item: String) -> Result<(), MobileError> {
        Ok(self.rules()?.keep(&ItemId(item), SystemTime::now())?)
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
