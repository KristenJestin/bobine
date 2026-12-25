//! The episodes to come of a series, for its page on the phone (#354): the core's rules
//! (`bobine_core::upcoming`), the desktop's too, said in the phone's words.

use bobine_core::provider::ItemId;
use bobine_core::upcoming::{self, Day};

use crate::{Core, labels};

/// An episode to come, as a series' page lists it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UpcomingEpisode {
    pub season: u32,
    pub number: u32,
    /// None while the source does not know it.
    pub title: Option<String>,
    /// When, in words: `Today`, `Tomorrow`, `Monday`, `14 January`, `14 January 2028`.
    pub day: String,
}

#[uniffi::export]
impl Core {
    /// The episodes to come of a series, in order: the rest of the season under way and the
    /// first episode of the next one, at most. Asked apart from the series' page, which never
    /// waits for it: signed out, nothing known, or a server that fails, it is none, never an
    /// error.
    pub fn upcoming_episodes(&self, series: String) -> Vec<UpcomingEpisode> {
        let Ok(session) = self.signed_in() else {
            return Vec::new();
        };
        let seerr = self.seerr().ok().flatten();
        let today = Day::today();
        upcoming::upcoming(session.as_ref(), seerr.as_deref(), &ItemId(series), today)
            .into_iter()
            .map(|episode| UpcomingEpisode {
                season: episode.season,
                number: episode.number,
                title: episode.title,
                day: labels::day_said(episode.day, today),
            })
            .collect()
    }
}
