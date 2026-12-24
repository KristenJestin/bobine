//! The last Home, kept on the phone (#324): the next start shows it at once, under the logo, while
//! the fresh one is asked. Each call of the Home keeps what it answered, in the app's private
//! folder, for the account signed in only: records of ids, titles and image keys, never the token
//! nor an address. A sign-out removes it; a file that cannot be read is no Home kept.

use std::path::{Path, PathBuf};

use bobine_core::provider::MediaServer;
use serde::{Deserialize, Serialize};

use crate::browse::{Card, Featured, Home};
use crate::episodes::account_key;
use crate::lists::PlaylistCard;
use crate::watchlist::WatchlistPage;
use crate::{Core, requests};

/// The file, in the app's private folder.
const HOME_FILE: &str = "home.json";

/// The Home as the server last gave it, with the rows asked beside it, so that no row comes late
/// and pushes the others: the featured titles, the favourites, the playlists, the watchlist (#338).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KeptHome {
    pub home: Home,
    pub featured: Vec<Featured>,
    pub my_list: Vec<Card>,
    pub playlists: Vec<PlaylistCard>,
    /// The watchlist as last read: its tile, and its page with no server. None when none is
    /// chosen.
    pub watchlist: Option<WatchlistPage>,
}

/// What the file holds: whose Home it is (`<server id>/<user id>`), and each call's last answer.
#[derive(Default, Serialize, Deserialize)]
pub(crate) struct Kept {
    account: String,
    pub(crate) home: Option<Home>,
    #[serde(default)]
    pub(crate) featured: Vec<Featured>,
    #[serde(default)]
    pub(crate) my_list: Vec<Card>,
    #[serde(default)]
    pub(crate) playlists: Vec<PlaylistCard>,
    #[serde(default)]
    pub(crate) watchlist: Option<WatchlistPage>,
}

impl Core {
    fn kept_file(&self) -> PathBuf {
        self.folder.join(HOME_FILE)
    }

    /// Keeps what a call of the Home answered for `session`, still the one signed in: an answer
    /// that comes after a sign-out keeps nothing. Not kept, the Home simply shows later at the
    /// next start: never an error.
    pub(crate) fn keep_home(&self, session: &dyn MediaServer, change: impl FnOnce(&mut Kept)) {
        let _keeping = requests::lock(&self.home_keeping);
        let account = account_key(session);
        if self.session().as_deref().map(account_key).as_ref() != Some(&account) {
            return;
        }
        let path = self.kept_file();
        let mut kept = read(&path)
            .filter(|kept| kept.account == account)
            .unwrap_or_else(|| Kept {
                account,
                ..Kept::default()
            });
        change(&mut kept);
        if let Err(error) = write(&path, &kept) {
            crate::logged(&format!("the Home cannot be kept: {error}"));
        }
    }

    /// Removes the Home kept: held while the session ends, so that no answer keeps it again.
    pub(crate) fn forget_home(&self) {
        match std::fs::remove_file(self.kept_file()) {
            Ok(()) => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => crate::logged(&format!("the Home kept cannot be removed: {error}")),
        }
    }
}

#[uniffi::export]
impl Core {
    /// The Home kept for the account signed in, read from the phone (no request); none when
    /// nothing was kept for it, or what was kept cannot be read.
    pub fn kept_home(&self) -> Option<KeptHome> {
        let account = account_key(self.session()?.as_ref());
        let kept = read(&self.kept_file()).filter(|kept| kept.account == account)?;
        // What the watchlist held at the last start, until it is read again.
        if let Some(page) = &kept.watchlist {
            self.hold_if_unknown(page);
        }
        Some(KeptHome {
            home: kept.home?,
            featured: kept.featured,
            my_list: kept.my_list,
            playlists: kept.playlists,
            watchlist: kept.watchlist,
        })
    }
}

fn read(path: &Path) -> Option<Kept> {
    let text = std::fs::read(path).ok()?;
    serde_json::from_slice(&text).ok()
}

/// Written beside, then moved over: a phone switched off mid-write leaves the last whole file.
fn write(path: &Path, kept: &Kept) -> std::io::Result<()> {
    let next = path.with_extension("json.next");
    std::fs::write(&next, serde_json::to_vec(kept)?)?;
    std::fs::rename(&next, path)
}
