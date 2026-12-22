//! New episodes of the series the viewer follows, for the phone (#243): the desktop's check
//! (`bobine_core::episodes`), run by the app's periodic work with the app closed. What a check saw
//! is kept per account in the app's private folder, which the next check starts from.

use bobine_core::episodes::{self, EpisodesSeen, Gained};

use crate::browse::{Picture, picture};
use crate::{Core, MobileError};

/// A series that gained episodes since the last check: one notification, however many episodes.
/// The server's names and an image's key, never an address.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NewEpisodes {
    pub series_title: String,
    /// "S1 · E4 is available", "3 new episodes".
    pub body: String,
    /// The series' poster, whose bytes the core fetches ([`Core::image`]).
    pub poster: Option<Picture>,
    pub series: String,
    /// The season of the first new episode, which a tap opens the series on.
    pub season: String,
    pub episode: String,
}

/// What a check told, and to whom.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct EpisodesCheck {
    /// The account checked (`<server id>/<user id>`): a tap for another one opens nothing of it.
    pub account: String,
    pub gained: Vec<NewEpisodes>,
}

#[uniffi::export]
impl Core {
    /// Not yet: every check is a first one that tells everything.
    pub fn check_new_episodes(&self) -> Result<EpisodesCheck, MobileError> {
        let session = self.signed_in()?;
        let checked = episodes::check(
            session.as_ref(),
            Some(&EpisodesSeen::default()),
            episodes::now(),
        )?;
        Ok(EpisodesCheck {
            account: String::new(),
            gained: checked.gained.into_iter().map(new_episodes).collect(),
        })
    }

    /// Not yet.
    pub fn account_key(&self) -> Option<String> {
        None
    }
}

fn new_episodes(gained: Gained) -> NewEpisodes {
    NewEpisodes {
        series_title: gained.series_title,
        body: gained.body,
        poster: picture(gained.poster.as_ref()),
        series: gained.series.0,
        season: gained.season.0,
        episode: gained.episode.0,
    }
}
