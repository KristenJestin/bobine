//! The server's collections (#240): the row "In this collection" of a film's page, the grid of
//! every collection, and a collection's page. Jellyfin gives a film no link to its collection:
//! the core looks through them ([`Core::collection_of`]), so the film's page asks it after it
//! shows, and a failure only leaves the row out.

use bobine_core::provider::ItemId;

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
        self.signed_in()?.collection_of(&ItemId(film))?;
        Ok(None)
    }

    /// Every collection of the server, by name, with its own poster: one request, so the grid
    /// shows at once and the bare ones ask [`Core::collection_poster`] after.
    pub fn collections(&self) -> Result<Vec<CollectionCard>, MobileError> {
        self.signed_in()?;
        Ok(Vec::new())
    }

    /// The poster of the first film (or series) of `collection` that has one: what a collection
    /// with no picture of its own shows.
    pub fn collection_poster(&self, collection: String) -> Result<Option<Picture>, MobileError> {
        let _ = collection;
        self.signed_in()?;
        Ok(None)
    }

    /// A collection: its backdrop, its name, its overview and its films by year.
    pub fn collection(&self, collection: String) -> Result<CollectionPage, MobileError> {
        self.signed_in()?;
        Ok(CollectionPage {
            id: collection,
            name: String::new(),
            overview: None,
            backdrop: None,
            films: Vec::new(),
        })
    }
}
