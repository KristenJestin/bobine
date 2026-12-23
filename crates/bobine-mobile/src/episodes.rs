//! New episodes of the series the viewer follows, for the phone (#243): the desktop's check
//! (`bobine_core::episodes`), run by the app's periodic work with the app closed. What a check saw
//! is kept per account in the app's private folder, which the next check starts from.

use std::collections::BTreeMap;
use std::path::Path;

use bobine_core::episodes::{self, EpisodesSeen, Gained};
use bobine_core::provider::MediaServer;

use crate::browse::{Picture, picture};
use crate::{Core, MobileError};

/// The file, in the app's private folder, of what the last check of each account saw.
const SEEN_FILE: &str = "new-episodes.toml";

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

/// Whose checks these are: the server and the user, by their ids, as on the desktop.
pub(crate) fn account_key(session: &dyn MediaServer) -> String {
    format!("{}/{}", session.server().id, session.user_id())
}

#[uniffi::export]
impl Core {
    /// Asks the server what the series the viewer follows gained since the last check of this
    /// account, and keeps what it saw. The first check of an account tells nothing. With the app
    /// closed, the session of the last start is restored (no request); `SignedOut` when no one is
    /// signed in, or the server no longer accepts the token.
    pub fn check_new_episodes(&self) -> Result<EpisodesCheck, MobileError> {
        let session = self.restored()?;
        let account = account_key(session.as_ref());
        let path = self.folder.join(SEEN_FILE);
        let mut kept = read(&path);
        let checked = episodes::check(session.as_ref(), kept.get(&account), episodes::now())?;
        if kept.get(&account) != Some(&checked.seen) {
            kept.insert(account.clone(), checked.seen);
            write(&path, &kept)?;
        }
        Ok(EpisodesCheck {
            account,
            gained: checked.gained.into_iter().map(new_episodes).collect(),
        })
    }

    /// The account signed in now (`<server id>/<user id>`), if any: no request.
    pub fn account_key(&self) -> Option<String> {
        self.session().as_deref().map(account_key)
    }
}

/// What the file holds; one that cannot be read is no check yet, which tells nothing.
fn read(path: &Path) -> BTreeMap<String, EpisodesSeen> {
    std::fs::read_to_string(path)
        .ok()
        .and_then(|text| toml::from_str(&text).ok())
        .unwrap_or_default()
}

/// Written beside, then moved over: a phone switched off mid-write leaves the last whole file.
fn write(path: &Path, kept: &BTreeMap<String, EpisodesSeen>) -> Result<(), MobileError> {
    let refused = |error: &dyn std::fmt::Display| {
        crate::logged(&format!("the new episodes seen cannot be kept: {error}"));
        MobileError::Refused {
            why: "The phone could not save the new episodes seen.".into(),
        }
    };
    let text = toml::to_string(kept).map_err(|e| refused(&e))?;
    let next = path.with_extension("toml.next");
    std::fs::write(&next, text).map_err(|e| refused(&e))?;
    std::fs::rename(&next, path).map_err(|e| refused(&e))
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
