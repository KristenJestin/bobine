//! The last Home, kept on the phone (#324): the next start shows it at once, under the logo, while
//! the fresh one is asked.

use crate::Core;
use crate::browse::{Card, Featured, Home};
use crate::lists::PlaylistCard;

/// The Home as the server last gave it, with the rows asked beside it, so that no row comes late
/// and pushes the others: the featured titles, the favourites, the playlists.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KeptHome {
    pub home: Home,
    pub featured: Vec<Featured>,
    pub my_list: Vec<Card>,
    pub playlists: Vec<PlaylistCard>,
}

#[uniffi::export]
impl Core {
    /// The Home kept for the account signed in; none when nothing was kept for it.
    pub fn kept_home(&self) -> Option<KeptHome> {
        None
    }
}
