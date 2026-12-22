//! What the app's screens browse (#194): the Home's rows, a library's posters, a film's and a
//! series' pages, the search. Every call answers records made for the screens: ids, titles,
//! years, progress and the images' keys ([`Picture`]), never the token nor an address that
//! carries it. An image's bytes are fetched by the core itself ([`Core::image`]), the token in
//! the `Authorization` header: the app never builds an image address.

use std::sync::Arc;

use bobine_core::provider::MediaServer;

use crate::{Core, MobileError};

/// Which picture of an item.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PictureKind {
    /// A poster, a person's photo, an episode's still.
    Primary,
    Backdrop,
    /// The title drawn as an image.
    Logo,
}

/// An image the server holds, by its item, its kind and its tag (which changes when the image
/// does): what the app hands back to [`Core::image`], and its cache's key. No address.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Picture {
    pub item: String,
    pub kind: PictureKind,
    pub tag: String,
}

/// Which page a card opens.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Opens {
    Film,
    Series,
}

/// A poster in a row, a grid or the search: an episode is shown by its series, which it opens.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Card {
    /// The item's own id, unique in a list: what a lazy list keys it by.
    pub key: String,
    pub opens: Opens,
    /// The film or the series the card opens.
    pub id: String,
    pub title: String,
    /// Under the title: a film's year, a series' years, an episode's `S2 · E1 · Low Water`.
    pub caption: Option<String>,
    pub poster: Option<Picture>,
    /// How much of it was watched, from 0 to 1, when it was started and not finished.
    pub progress: Option<f32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LibraryKind {
    Films,
    Series,
}

/// A library of films or of series: the others (collections, music) are not browsed here. Not
/// `Library`: the Kotlin bindings import JNA's `Library`, which that name would hide.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct MediaLibrary {
    pub id: String,
    pub name: String,
    pub kind: LibraryKind,
}

/// What a library gained lately.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Shelf {
    pub library: MediaLibrary,
    pub cards: Vec<Card>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Home {
    pub continue_watching: Vec<Card>,
    /// The next episode of each series in progress, those already in Continue watching left out.
    pub next_up: Vec<Card>,
    /// One row per library of films or series, the newest first.
    pub recently_added: Vec<Shelf>,
    pub libraries: Vec<MediaLibrary>,
}

/// One page of a library's posters, and how many there are in all.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Posters {
    pub cards: Vec<Card>,
    pub total: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Person {
    pub id: String,
    pub name: String,
    pub role: Option<String>,
    pub photo: Option<Picture>,
}

/// One version of a film or an episode, named as the desktop names it (`4K HDR10`), with its
/// tracks (`English · TrueHD 7.1`, `French · SRT · forced`).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Version {
    pub id: String,
    pub name: String,
    pub audio: Vec<String>,
    pub subtitles: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FilmPage {
    pub id: String,
    pub title: String,
    pub year: Option<i32>,
    pub rating: Option<f32>,
    pub minutes: Option<u32>,
    /// The age rating, `PG-13`.
    pub age_rating: Option<String>,
    pub genres: Vec<String>,
    pub directors: Vec<String>,
    pub overview: Option<String>,
    pub poster: Option<Picture>,
    pub backdrop: Option<Picture>,
    pub progress: Option<f32>,
    pub watched: bool,
    pub versions: Vec<Version>,
    pub cast: Vec<Person>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeasonRow {
    pub id: String,
    pub name: String,
    /// How many of its episodes are not watched.
    pub unwatched: u32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct EpisodeRow {
    pub id: String,
    pub season: String,
    pub season_number: Option<u32>,
    pub number: Option<u32>,
    pub title: String,
    pub overview: Option<String>,
    pub still: Option<Picture>,
    pub minutes: Option<u32>,
    pub progress: Option<f32>,
    pub watched: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SeriesPage {
    pub id: String,
    pub title: String,
    pub year: Option<i32>,
    pub end_year: Option<i32>,
    pub rating: Option<f32>,
    pub age_rating: Option<String>,
    pub genres: Vec<String>,
    pub overview: Option<String>,
    pub poster: Option<Picture>,
    pub backdrop: Option<Picture>,
    pub cast: Vec<Person>,
    pub seasons: Vec<SeasonRow>,
    /// The episode the user would watch next; none when every one is watched.
    pub next: Option<EpisodeRow>,
}

impl Core {
    fn signed_in(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        self.session().ok_or_else(|| MobileError::SignedOut {
            why: "no one is signed in".into(),
        })
    }
}

#[uniffi::export]
impl Core {
    /// The Home: Continue watching, Next up, what each library gained, and the libraries.
    pub fn home(&self) -> Result<Home, MobileError> {
        self.signed_in()?;
        Ok(Home {
            continue_watching: Vec::new(),
            next_up: Vec::new(),
            recently_added: Vec::new(),
            libraries: Vec::new(),
        })
    }

    /// `limit` posters of a library from `start`, by title.
    pub fn library(
        &self,
        library: String,
        kind: LibraryKind,
        start: u32,
        limit: u32,
    ) -> Result<Posters, MobileError> {
        let _ = (library, kind, start, limit);
        self.signed_in()?;
        Ok(Posters {
            cards: Vec::new(),
            total: 0,
        })
    }

    pub fn film(&self, id: String) -> Result<FilmPage, MobileError> {
        self.signed_in()?;
        Ok(FilmPage {
            id,
            title: String::new(),
            year: None,
            rating: None,
            minutes: None,
            age_rating: None,
            genres: Vec::new(),
            directors: Vec::new(),
            overview: None,
            poster: None,
            backdrop: None,
            progress: None,
            watched: false,
            versions: Vec::new(),
            cast: Vec::new(),
        })
    }

    pub fn series(&self, id: String) -> Result<SeriesPage, MobileError> {
        self.signed_in()?;
        Ok(SeriesPage {
            id,
            title: String::new(),
            year: None,
            end_year: None,
            rating: None,
            age_rating: None,
            genres: Vec::new(),
            overview: None,
            poster: None,
            backdrop: None,
            cast: Vec::new(),
            seasons: Vec::new(),
            next: None,
        })
    }

    /// The episodes of one season of a series, in order.
    pub fn episodes(&self, series: String, season: String) -> Result<Vec<EpisodeRow>, MobileError> {
        let _ = (series, season);
        self.signed_in()?;
        Ok(Vec::new())
    }

    /// The films and series whose title holds `query`.
    pub fn search(&self, query: String) -> Result<Vec<Card>, MobileError> {
        let _ = query;
        self.signed_in()?;
        Ok(Vec::new())
    }

    /// The bytes of an image, `width` pixels wide at most (the server scales it down).
    pub fn image(&self, picture: Picture, width: u32) -> Result<Vec<u8>, MobileError> {
        let _ = (picture, width);
        self.signed_in()?;
        Ok(Vec::new())
    }
}
