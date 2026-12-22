//! What the phone marks on a title (#236): watched or not, in My list or not. A film, an episode,
//! a season or a series is marked by its id: the server marks a season's or a series' episodes
//! with it, in one request, as the desktop does (`src/series_page.rs`, `toggle_season_watched`).
//!
//! The pages and the posters say what they hold ([`FilmPage`], [`SeriesPage`], [`Card`]). Showing
//! a press at once, putting it back when the server refuses, ignoring a second press on its way:
//! that is the app's own small state (`Marks.kt`). The desktop's (`src/favourite.rs`,
//! `src/poster_actions.rs`) is bound to its pages and its window, and is not used as is.
//!
//! [`FilmPage`]: crate::FilmPage
//! [`SeriesPage`]: crate::SeriesPage
//! [`Card`]: crate::Card

use bobine_core::provider::ItemId;

use crate::{Core, MobileError};

#[uniffi::export]
impl Core {
    /// Marks `id` watched, or no longer: a film, an episode, or a season or a series with each of
    /// its episodes.
    pub fn set_watched(&self, id: String, watched: bool) -> Result<(), MobileError> {
        let _ = (self.signed_in()?, ItemId(id), watched);
        Ok(())
    }

    /// Puts `id`, a film or a series, in the user's list (the server's favourites), or takes it
    /// out.
    pub fn set_favourite(&self, id: String, favourite: bool) -> Result<(), MobileError> {
        let _ = (self.signed_in()?, ItemId(id), favourite);
        Ok(())
    }
}
