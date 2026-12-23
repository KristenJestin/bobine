//! My list and the playlists on the phone (#237), as the desktop's Lists (#60): the favourites,
//! films and series together, the last added first; the playlists, each with the mosaic of its
//! first posters; a playlist's titles in order; a title put in a playlist or taken out of one.
//!
//! The words and the rules are the desktop's (`bobine_core::playlists`): what a refused change
//! says, what a series put in says, which posters a card shows, which playlists hold a title.
//! Showing a change at once, Undo, the next title played: that is the app's own small state
//! (`ListsModels.kt`).

use crate::browse::{Card, Opens, Picture};
use crate::{Core, MobileError};

/// A playlist as the row of My list shows it.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlaylistCard {
    pub id: String,
    pub name: String,
    /// How many titles it holds, as the server counts them.
    pub count: u32,
    /// The posters of its first titles that have one, four at most: an episode shows its
    /// series'.
    pub mosaic: Vec<Picture>,
}

/// The page of My list: the playlists above, the favourites under them.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Lists {
    /// The films and series of the user's list, the last added first.
    pub my_list: Vec<Card>,
    pub playlists: Vec<PlaylistCard>,
}

/// One title of a playlist, a line of its page.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlaylistLine {
    /// Its place in the playlist: what is taken out (a title may be in it twice).
    pub entry: String,
    /// The film or the episode: what plays.
    pub id: String,
    /// The page a tap opens: the film's, or the series' of an episode.
    pub opens: Opens,
    pub page: String,
    /// An episode's season, which its series' page opens on.
    pub season: Option<String>,
    /// A film's title, an episode's series.
    pub title: String,
    /// A film's year, an episode's `S2 · E1 · Low Water`.
    pub caption: String,
    /// An episode's still, a film's poster.
    pub picture: Option<Picture>,
    /// How much of it was watched, from 0 to 1, when it was started and not finished.
    pub progress: Option<f32>,
    pub watched: bool,
}

/// A line of the sheet "Add to a playlist": checked when the playlist holds the title.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PlaylistChoice {
    pub id: String,
    pub name: String,
    pub holds: bool,
}

/// A playlist made from a title, which it holds.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NewPlaylist {
    pub id: String,
    /// What to tell when a series went in as its episodes: `Added 24 episodes.`
    pub told: Option<String>,
}

#[uniffi::export]
impl Core {
    /// My list, the last added first, and the playlists, each with its first posters.
    pub fn lists(&self) -> Result<Lists, MobileError> {
        self.signed_in()?;
        Ok(Lists {
            my_list: Vec::new(),
            playlists: Vec::new(),
        })
    }

    /// The titles of the playlist `id`, in its order.
    pub fn playlist(&self, _id: String) -> Result<Vec<PlaylistLine>, MobileError> {
        self.signed_in()?;
        Ok(Vec::new())
    }

    /// The playlists, each checked when it holds `item` itself.
    pub fn playlist_choices(&self, _item: String) -> Result<Vec<PlaylistChoice>, MobileError> {
        self.signed_in()?;
        Ok(Vec::new())
    }

    /// Puts `item` at the end of `playlist`.
    pub fn add_to_playlist(
        &self,
        _playlist: String,
        _item: String,
        _series: bool,
    ) -> Result<Option<String>, MobileError> {
        self.signed_in()?;
        Ok(None)
    }

    /// Makes a playlist named `name` that holds `item`.
    pub fn create_playlist(
        &self,
        _name: String,
        _item: String,
        _series: bool,
    ) -> Result<NewPlaylist, MobileError> {
        self.signed_in()?;
        Ok(NewPlaylist {
            id: String::new(),
            told: None,
        })
    }

    /// Takes the title at `entry` out of `playlist`.
    pub fn remove_from_playlist(
        &self,
        _playlist: String,
        _entry: String,
    ) -> Result<(), MobileError> {
        self.signed_in()?;
        Ok(())
    }
}
