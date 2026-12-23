//! Seerr on the phone (#246): the desktop's Discover and request pages (`src/discover.rs`,
//! `src/screens/request.rs`), over the core's request port (`bobine_core::requests`,
//! `bobine_core::seerr`). The phone adds records and words, no rule of its own.
//!
//! The API key crosses from Kotlin once, typed in the Settings, and goes to the app's vault, which
//! seals it as it seals the token, under a name of its own; from then on the core reads it there
//! and puts it in the `X-Api-Key` header of Seerr's address, never anywhere else. No record handed
//! to Kotlin holds it, nor the address file, and signing out forgets it.
//!
//! TMDb's pictures come from the core as bytes ([`Core::seerr_image`]), fetched without the key.

use bobine_core::requests::MediaKind;

use crate::{Core, MobileError};

/// A film or a series of Seerr.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SeerrKind {
    Movie,
    Tv,
}

impl From<MediaKind> for SeerrKind {
    fn from(kind: MediaKind) -> SeerrKind {
        match kind {
            MediaKind::Movie => SeerrKind::Movie,
            MediaKind::Tv => SeerrKind::Tv,
        }
    }
}

impl From<SeerrKind> for MediaKind {
    fn from(kind: SeerrKind) -> MediaKind {
        match kind {
            SeerrKind::Movie => MediaKind::Movie,
            SeerrKind::Tv => MediaKind::Tv,
        }
    }
}

/// Seerr as the Settings show it: its address, and whether a key is kept. Never the key.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeerrSettings {
    pub address: Option<String>,
    pub key_saved: bool,
}

impl SeerrSettings {
    /// Both there: Discover shows, and the search's last section.
    pub fn configured(&self) -> bool {
        self.address.is_some() && self.key_saved
    }
}

/// What a test of the connection found, in the desktop's words.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeerrCheck {
    /// `Connected to Seerr 2.7.3.`
    pub line: String,
    /// Whom the requests go as, when no Seerr user is the viewer.
    pub owner_line: Option<String>,
}

/// A title of Seerr in a row, the search or the viewer's requests.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SeerrCard {
    pub kind: SeerrKind,
    pub tmdb: u64,
    pub title: String,
    /// `2017 · Movie`.
    pub caption: String,
    /// Its poster's path on TMDb (`/abc.jpg`), whose bytes [`Core::seerr_image`] fetches.
    pub poster: Option<String>,
    /// The small pill: `Pending`, `Available`, `In library`; none for a title nobody asked for.
    pub status: Option<String>,
    /// The library's own item, when it holds the title: a tap opens its page instead.
    pub in_library: Option<String>,
}

/// A row of Discover.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SeerrShelf {
    pub heading: String,
    pub cards: Vec<SeerrCard>,
}

/// A request of the viewer, with what it says of itself (`Pending`, `Downloading · 40%`).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SeerrRequest {
    pub card: SeerrCard,
    pub label: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeerrPerson {
    pub name: String,
    pub character: Option<String>,
    pub photo: Option<String>,
}

/// A season a series' request offers: neither had nor asked for.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeerrSeason {
    pub number: u32,
    pub name: String,
    pub episodes: u32,
}

/// A title's page.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SeerrTitle {
    pub kind: SeerrKind,
    pub tmdb: u64,
    pub title: String,
    /// `2017 · 1h 52m`, `2020 · 3 seasons`.
    pub facts: String,
    pub rating: Option<f32>,
    pub overview: Option<String>,
    pub genres: Vec<String>,
    pub poster: Option<String>,
    pub backdrop: Option<String>,
    pub cast: Vec<SeerrPerson>,
    /// The page's pill: `Pending`, `Downloading · 62% · 2 min left`, `In library`.
    pub status: Option<String>,
    pub in_library: Option<String>,
    /// Request shows: a film nobody asked for, a series with seasons left to ask for.
    pub can_request: bool,
    /// The seasons a request may ask for, all of them checked at first.
    pub seasons: Vec<SeerrSeason>,
}

/// Not done yet: the red run of #246's tests.
fn not_yet() -> MobileError {
    MobileError::Refused {
        why: "not done yet".into(),
    }
}

#[uniffi::export]
impl Core {
    pub fn seerr_settings(&self) -> Result<SeerrSettings, MobileError> {
        Ok(SeerrSettings {
            address: None,
            key_saved: false,
        })
    }

    pub fn save_seerr(
        &self,
        address: String,
        key: Option<String>,
    ) -> Result<SeerrCheck, MobileError> {
        let _ = (address, key);
        Ok(SeerrCheck {
            line: String::new(),
            owner_line: None,
        })
    }

    pub fn test_seerr(&self) -> Result<SeerrCheck, MobileError> {
        Err(not_yet())
    }

    pub fn forget_seerr(&self) -> Result<(), MobileError> {
        Ok(())
    }

    pub fn seerr_discover(&self) -> Result<Vec<SeerrShelf>, MobileError> {
        Ok(Vec::new())
    }

    pub fn seerr_requests(&self) -> Result<Vec<SeerrRequest>, MobileError> {
        Ok(Vec::new())
    }

    pub fn seerr_title(&self, kind: SeerrKind, tmdb: u64) -> Result<SeerrTitle, MobileError> {
        let _ = (kind, tmdb);
        Err(not_yet())
    }

    pub fn seerr_request(
        &self,
        kind: SeerrKind,
        tmdb: u64,
        seasons: Vec<u32>,
    ) -> Result<SeerrTitle, MobileError> {
        let _ = (kind, tmdb, seasons);
        Err(not_yet())
    }

    pub fn seerr_search(&self, query: String) -> Result<Vec<SeerrCard>, MobileError> {
        let _ = query;
        Ok(Vec::new())
    }

    pub fn seerr_image(&self, path: String, width: u32) -> Result<Vec<u8>, MobileError> {
        let _ = (path, width);
        Ok(Vec::new())
    }

    pub fn seerr_pictures_from(&self, address: String) {
        let _ = address;
    }
}
