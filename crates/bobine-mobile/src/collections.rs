//! The server's collections (#240): the row "In this collection" of a film's page, the grid of
//! every collection, and a collection's page. Jellyfin gives a film no link to its collection:
//! the core looks through them ([`Core::collection_of`]), so the film's page asks it after it
//! shows, and a failure only leaves the row out.

use bobine_core::provider::{Film, ItemId};

use crate::browse::{card_of_film, picture};
use crate::{Card, Core, MobileError, Picture};

/// The collection a film belongs to, with its other films, by year.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CollectionRow {
    pub id: String,
    pub name: String,
    pub films: Vec<Card>,
}

/// A collection in the grid of them all.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CollectionCard {
    pub id: String,
    pub name: String,
    /// How many films it holds, when the server says.
    pub films: Option<u32>,
    /// Its own picture; none when it has none, and [`Core::collection_poster`] gives its first
    /// film's.
    pub poster: Option<Picture>,
}

/// A collection's page: its films by year.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CollectionPage {
    pub id: String,
    pub name: String,
    pub overview: Option<String>,
    pub backdrop: Option<Picture>,
    pub films: Vec<Card>,
}

#[uniffi::export]
impl Core {
    /// The collection `film` belongs to, with its other films by year; none when it is in none.
    pub fn collection_of(&self, film: String) -> Result<Option<CollectionRow>, MobileError> {
        let found = self.signed_in()?.collection_of(&ItemId(film))?;
        Ok(found.map(|collection| CollectionRow {
            id: collection.id.0,
            name: collection.name,
            films: by_year(&collection.others),
        }))
    }

    /// Every collection of the server, by name, with its own poster: one request, so the grid
    /// shows at once and the bare ones ask [`Core::collection_poster`] after.
    pub fn collections(&self) -> Result<Vec<CollectionCard>, MobileError> {
        let found = self.signed_in()?.collections()?;
        Ok(found
            .into_iter()
            .map(|card| CollectionCard {
                id: card.id.0,
                name: card.name,
                films: card.films,
                poster: picture(card.poster.as_ref()),
            })
            .collect())
    }

    /// The poster of the first film (or series) of `collection` that has one: what a collection
    /// with no picture of its own shows.
    pub fn collection_poster(&self, collection: String) -> Result<Option<Picture>, MobileError> {
        let poster = self.signed_in()?.collection_poster(&ItemId(collection))?;
        Ok(picture(poster.as_ref()))
    }

    /// A collection: its backdrop, its name, its overview and its films by year.
    pub fn collection(&self, collection: String) -> Result<CollectionPage, MobileError> {
        let found = self.signed_in()?.collection(&ItemId(collection))?;
        Ok(CollectionPage {
            id: found.id.0,
            name: found.name,
            overview: found.overview,
            backdrop: picture(found.backdrop.as_ref()),
            films: by_year(&found.films),
        })
    }
}

/// The films as cards, the oldest first; those with no year last, the server's order kept
/// among equals.
fn by_year(films: &[Film]) -> Vec<Card> {
    let mut sorted: Vec<&Film> = films.iter().collect();
    sorted.sort_by_key(|film| (film.year.is_none(), film.year));
    sorted.into_iter().map(card_of_film).collect()
}
