//! The Favorites and the playlists on the phone (#237, #294), as the desktop's Lists (#60): the
//! favourites, films, series and episodes together (#327), the last added first; the playlists,
//! each with the mosaic of its first posters, every one or the Home's ten made last; a playlist's
//! titles in order; a title put in a playlist or taken out of one.
//!
//! The words and the rules are the desktop's (`bobine_core::playlists`): what a refused change
//! says, what a series put in says, which posters a card shows, which playlists hold a title.
//! Showing a change at once, Undo, the next title played: that is the app's own small state
//! (`ListsModels.kt`).

use bobine_core::playlists;
use bobine_core::provider::{EntryId, ItemId, Playlist, PlaylistEntry, ProviderError, Title};

use crate::browse::{Card, Opens, Picture, card_of_title, episode_caption, picture, progress};
use crate::{Core, MobileError};

/// A playlist as its card shows it, on the Home's row and the page of every playlist.
#[derive(Debug, Clone, PartialEq, uniffi::Record, serde::Serialize, serde::Deserialize)]
pub struct PlaylistCard {
    pub id: String,
    pub name: String,
    /// How many titles it holds, as the server counts them.
    pub count: u32,
    /// The posters of its first titles that have one, four at most: an episode shows its
    /// series'.
    pub mosaic: Vec<Picture>,
    /// When it was made, in ticks of the server's clock: the last made first, when the viewer
    /// sorts them so (#285).
    pub added: Option<i64>,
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
    /// The title is in the user's list: unknown for a series, which a playlist does not hold
    /// (#327).
    pub favourite: Option<bool>,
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

/// How many playlists the Home's row shows: See all opens every one.
const HOME_PLAYLISTS: usize = 10;

#[uniffi::export]
impl Core {
    /// Every playlist, by name, each with its first posters: the page of the playlists (#294).
    /// The watchlist (#338) is not among them: it has its own page.
    pub fn playlists(&self) -> Result<Vec<PlaylistCard>, MobileError> {
        let found = self.signed_in()?.playlists(Some(playlists::MOSAIC))?;
        let watchlist = self.chosen_watchlist();
        Ok(found
            .iter()
            .filter(|playlist| Some(&playlist.id) != watchlist.as_ref())
            .map(playlist_card)
            .collect())
    }

    /// The ten playlists made last, the last first: the Home's row (#294), whose
    /// cards ask one request each, so never every playlist. The watchlist (#338) has its tile.
    pub fn home_playlists(&self) -> Result<Vec<PlaylistCard>, MobileError> {
        let session = self.signed_in()?;
        let watchlist = self.chosen_watchlist();
        let asked = HOME_PLAYLISTS + usize::from(watchlist.is_some());
        let found: Vec<PlaylistCard> = session
            .latest_playlists(asked, Some(playlists::MOSAIC))?
            .iter()
            .filter(|playlist| Some(&playlist.id) != watchlist.as_ref())
            .take(HOME_PLAYLISTS)
            .map(playlist_card)
            .collect();
        self.keep_home(session.as_ref(), |kept| kept.playlists = found.clone());
        Ok(found)
    }

    /// The favourites alone, films, series and episodes, the last added first: one request
    /// (#284, #327).
    pub fn my_list(&self) -> Result<Vec<Card>, MobileError> {
        let session = self.signed_in()?;
        let cards: Vec<Card> = session
            .favourites_by_date_added()?
            .iter()
            .map(card_of_title)
            .collect();
        // The Home's row of favourites, kept with it (#324).
        self.keep_home(session.as_ref(), |kept| kept.my_list = cards.clone());
        Ok(cards)
    }

    /// The titles of the playlist `id`, in its order.
    pub fn playlist(&self, id: String) -> Result<Vec<PlaylistLine>, MobileError> {
        let entries = self.signed_in()?.playlist(&ItemId(id))?;
        Ok(entries.iter().map(line).collect())
    }

    /// The playlists, each checked when it holds `item` itself (a series is never held: it goes
    /// in as its episodes); the watchlist (#338) first.
    pub fn playlist_choices(&self, item: String) -> Result<Vec<PlaylistChoice>, MobileError> {
        let item = ItemId(item);
        let mut found = self.signed_in()?.playlists(None)?;
        let watchlist = self.chosen_watchlist();
        // Stable: the others keep their order.
        found.sort_by_key(|playlist| Some(&playlist.id) != watchlist.as_ref());
        Ok(found
            .into_iter()
            .map(|playlist| PlaylistChoice {
                holds: playlists::holds(&playlist.entries, &item),
                id: playlist.id.0,
                name: playlist.name,
            })
            .collect())
    }

    /// Puts `item` at the end of `playlist`: what to tell once a `series` went in as its
    /// episodes. A refusal says why, as the desktop does.
    pub fn add_to_playlist(
        &self,
        playlist: String,
        item: String,
        series: bool,
    ) -> Result<Option<String>, MobileError> {
        let count = self
            .signed_in()?
            .add_to_playlist(&ItemId(playlist), &ItemId(item))
            .map_err(changed)?;
        Ok(playlists::added(series, count))
    }

    /// Makes a playlist named `name` that holds `item`.
    pub fn create_playlist(
        &self,
        name: String,
        item: String,
        series: bool,
    ) -> Result<NewPlaylist, MobileError> {
        let (id, count) = self
            .signed_in()?
            .create_playlist(name.trim(), &ItemId(item))
            .map_err(changed)?;
        Ok(NewPlaylist {
            id: id.0,
            told: playlists::added(series, count),
        })
    }

    /// Takes the title at `entry` out of `playlist`.
    pub fn remove_from_playlist(&self, playlist: String, entry: String) -> Result<(), MobileError> {
        self.signed_in()?
            .remove_from_playlist(&ItemId(playlist), &EntryId(entry))
            .map_err(changed)
    }
}

/// A change of a playlist refused, said as the desktop says it; a session ended stays one.
pub(crate) fn changed(error: ProviderError) -> MobileError {
    match error {
        ProviderError::SessionExpired => error.into(),
        _ => MobileError::Refused {
            why: playlists::refusal(&error).into(),
        },
    }
}

fn playlist_card(playlist: &Playlist) -> PlaylistCard {
    PlaylistCard {
        id: playlist.id.0.clone(),
        name: playlist.name.clone(),
        count: playlist.count as u32,
        mosaic: playlists::playlist_mosaic(&playlist.entries)
            .iter()
            .filter_map(|poster| picture(Some(poster)))
            .collect(),
        added: playlist.added,
    }
}

fn line(entry: &PlaylistEntry) -> PlaylistLine {
    let entry_id = entry.id.0.clone();
    match &entry.title {
        Title::Film(film) => PlaylistLine {
            entry: entry_id,
            id: film.id.0.clone(),
            opens: Opens::Film,
            page: film.id.0.clone(),
            season: None,
            title: film.title.clone(),
            caption: film.year.map(|year| year.to_string()).unwrap_or_default(),
            picture: picture(film.poster.as_ref()),
            progress: progress(film),
            watched: film.watched,
            favourite: Some(film.favourite),
        },
        Title::Episode(episode) => PlaylistLine {
            entry: entry_id,
            id: episode.item.id.0.clone(),
            opens: Opens::Series,
            page: episode.series.0.clone(),
            season: Some(episode.season.0.clone()),
            title: episode.series_title.clone(),
            caption: episode_caption(episode),
            picture: picture(
                episode
                    .item
                    .poster
                    .as_ref()
                    .or(episode.series_poster.as_ref()),
            ),
            progress: progress(&episode.item),
            watched: episode.item.watched,
            favourite: Some(episode.item.favourite),
        },
        // A series goes in a playlist as its episodes: one is not expected here, and opens its
        // page.
        Title::Series(series) => PlaylistLine {
            entry: entry_id,
            id: series.id.0.clone(),
            opens: Opens::Series,
            page: series.id.0.clone(),
            season: None,
            title: series.title.clone(),
            caption: "Series".into(),
            picture: picture(series.poster.as_ref()),
            progress: None,
            watched: series.watched.unwrap_or(false),
            favourite: None,
        },
    }
}
