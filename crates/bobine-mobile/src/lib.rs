//! Bobine's core for the Android app (#147): `bobine-core` behind a coarse boundary the Kotlin app
//! reaches through UniFFI: what signing in needs (a server's public information, the sign-in
//! itself, the session of the last start and a call that proves its token still works), then
//! what the screens browse (`browse`, #194), mark (`marks`, #236), list (`lists`, #237), and
//! the people and the collections they open (`people`, `collections`, #240), and Seerr's
//! Discover and requests (`requests`, #246).
//!
//! The token crosses to Kotlin once, as bytes handed to the app's [`TokenVault`], which seals them
//! with the Android Keystore at once and keeps only the sealed form. The password is a parameter
//! of [`Core::sign_in`] and nothing keeps it.

uniffi::setup_scaffolding!();

mod browse;
mod collections;
mod downloads;
mod episodes;
mod labels;
mod lists;
mod marks;
mod people;
mod play;
mod requests;

pub use browse::{
    Card, Director, EpisodeRow, Featured, FilmPage, Home, LibraryAsk, LibraryChoices, LibraryKind,
    LibrarySort, MediaLibrary, Opens, Person, Picture, PictureKind, Posters, SeasonRow, SeriesPage,
    Shelf, Trailer, Version,
};
pub use collections::{CollectionCard, CollectionPage, CollectionRow};
pub use downloads::{
    DownloadRow, DownloadState, DownloadedTitle, Downloader, DownloadsPage, Leaving, RunEnd,
    RunStop,
};
pub use episodes::{EpisodesCheck, NewEpisodes};
pub use labels::TrackLabel;
pub use lists::{NewPlaylist, PlaylistCard, PlaylistChoice, PlaylistLine};
pub use people::PersonPage;
pub use play::{
    FirstTracks, Marked, NextEpisode, PlayerTick, Playing, ServerSubtitle, Step, Stretch,
    Thumbnails, TrackNames,
};
pub use requests::{
    SeerrCard, SeerrCheck, SeerrKind, SeerrPerson, SeerrRequest, SeerrSeason, SeerrSettings,
    SeerrShelf, SeerrTitle, SeerrUltraHd,
};

use std::fmt;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Instant;

use bobine_core::jellyfin::JellyfinConnector;
use bobine_core::provider::{Connector, MediaServer, ProviderError, TmdbIndex, Token, TokenStore};

/// Why the core could not do what it was asked: a sentence for the user, never the token.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
pub enum MobileError {
    /// The server, the network or the phone refused: wrong password, no server at the address.
    Refused { why: String },
    /// The server no longer accepts the token: the user signs in again.
    SignedOut { why: String },
    /// The server cannot be reached (network down, server stopped): trying again may do.
    Unreachable { why: String },
}

impl fmt::Display for MobileError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            MobileError::Refused { why }
            | MobileError::SignedOut { why }
            | MobileError::Unreachable { why } => f.write_str(why),
        }
    }
}

impl std::error::Error for MobileError {}

impl From<ProviderError> for MobileError {
    fn from(error: ProviderError) -> MobileError {
        let why = error.to_string();
        match error {
            ProviderError::SessionExpired => MobileError::SignedOut { why },
            _ => MobileError::Refused { why },
        }
    }
}

/// What the app's side threw that is not a `MobileError` (the Keystore's unexpected exception):
/// a refusal said, never a panic of the core.
impl From<uniffi::UnexpectedUniFFICallbackError> for MobileError {
    fn from(error: uniffi::UnexpectedUniFFICallbackError) -> MobileError {
        MobileError::Refused {
            why: format!("the app failed: {}", error.reason),
        }
    }
}

/// Where the app keeps the token: sealed with a key of the Android Keystore, which never leaves
/// it. `keep` is handed the token in clear and seals it before it keeps anything; `read` gives it
/// back opened. One token per account (an opaque key the core chooses).
#[uniffi::export(with_foreign)]
pub trait TokenVault: Send + Sync {
    fn keep(&self, account: String, token: Vec<u8>) -> Result<(), MobileError>;
    fn read(&self, account: String) -> Result<Option<Vec<u8>>, MobileError>;
    fn forget(&self, account: String) -> Result<(), MobileError>;
}

/// The core's keyring port over the app's vault: the token, and Seerr's API key under a name of
/// its own.
pub(crate) struct Vault(pub(crate) Arc<dyn TokenVault>);

fn keyring(error: MobileError) -> ProviderError {
    ProviderError::Keyring(error.to_string())
}

impl TokenStore for Vault {
    fn save(&self, account: &str, token: &Token) -> Result<(), ProviderError> {
        let bytes = token.expose_secret().as_bytes().to_vec();
        self.0.keep(account.to_owned(), bytes).map_err(keyring)
    }

    fn load(&self, account: &str) -> Result<Option<Token>, ProviderError> {
        let Some(bytes) = self.0.read(account.to_owned()).map_err(keyring)? else {
            return Ok(None);
        };
        // The opened bytes become the token without a copy; bytes that are not text are wiped
        // before they are dropped.
        let token = String::from_utf8(bytes).map_err(|refused| {
            let mut bytes = refused.into_bytes();
            bytes.fill(0);
            std::hint::black_box(&bytes);
            ProviderError::Keyring("the token kept is not text".into())
        })?;
        Ok(Some(Token::new(token)))
    }

    fn delete(&self, account: &str) -> Result<(), ProviderError> {
        self.0.forget(account.to_owned()).map_err(keyring)
    }
}

/// A server, as it names itself before anyone signs in.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Server {
    pub name: String,
    pub version: String,
}

/// Who is signed in, and where. Nothing secret: the token stays in the vault.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Account {
    pub server_name: String,
    pub user_name: String,
}

fn account(session: &dyn MediaServer) -> Account {
    Account {
        server_name: session.server().name.clone(),
        user_name: session.user_name().to_owned(),
    }
}

/// The phone's core: one per app, over the app's private folder and its vault. Every call blocks
/// until the server answers: the app makes them off its main thread.
#[derive(uniffi::Object)]
pub struct Core {
    connector: JellyfinConnector,
    /// The app's private folder: the account file, what the checks of new episodes saw.
    folder: PathBuf,
    session: Mutex<Option<Arc<dyn MediaServer>>>,
    /// The app's vault, where Seerr's key is kept beside the token.
    vault: Arc<dyn TokenVault>,
    /// The client of the Seerr configured, made at the first call that needs it.
    seerr: Mutex<Option<requests::Connected>>,
    /// The library by TMDb id, and when it was read: read with Discover's rows, and by a search
    /// when it is old.
    tmdb_index: Mutex<Option<(TmdbIndex, Instant)>>,
    /// Held by what writes Seerr's key and address, and by signing out, which forgets them: a
    /// save that ends after a sign-out keeps nothing.
    seerr_keeping: Mutex<()>,
    /// Where TMDb's pictures come from in a test; TMDb itself otherwise.
    tmdb_images: Mutex<Option<String>>,
}

impl Core {
    fn session(&self) -> Option<Arc<dyn MediaServer>> {
        self.session
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// The session signed in, else the last start's, restored (no request): what a work run with
    /// the app closed starts from.
    pub(crate) fn restored(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        if let Some(session) = self.session() {
            return Ok(session);
        }
        self.restore()?;
        self.session().ok_or(MobileError::SignedOut {
            why: "no one is signed in".into(),
        })
    }

    /// What was read of Seerr and of the library goes with the session it was read for.
    fn set_session(&self, session: Option<Arc<dyn MediaServer>>) {
        *self.session.lock().unwrap_or_else(|e| e.into_inner()) = session;
        *requests::lock(&self.seerr) = None;
        *requests::lock(&self.tmdb_index) = None;
    }
}

#[uniffi::export]
impl Core {
    /// The core over `folder` (the app's private files: the account file, nothing secret) and the
    /// app's vault; `device_name` is what the server shows for the phone.
    #[uniffi::constructor]
    pub fn new(
        folder: String,
        device_name: String,
        vault: Arc<dyn TokenVault>,
    ) -> Result<Arc<Core>, MobileError> {
        let folder = PathBuf::from(folder);
        let connector = JellyfinConnector::open_on_device(
            folder.join("jellyfin.toml"),
            Arc::new(Vault(vault.clone())),
            device_name,
        )?;
        Ok(Arc::new(Core {
            connector,
            folder,
            session: Mutex::new(None),
            vault,
            seerr: Mutex::new(None),
            tmdb_index: Mutex::new(None),
            seerr_keeping: Mutex::new(()),
            tmdb_images: Mutex::new(None),
        }))
    }

    /// Whether a Jellyfin server answers at `address`, and its name.
    pub fn probe(&self, address: String) -> Result<Server, MobileError> {
        let info = self.connector.probe(&address)?;
        Ok(Server {
            name: info.name,
            version: info.version,
        })
    }

    /// Signs in: the token the server gives goes to the vault, the password nowhere.
    pub fn sign_in(
        &self,
        address: String,
        user: String,
        password: String,
    ) -> Result<Account, MobileError> {
        let session = self.connector.login(&address, &user, &password)?;
        let signed_in = account(session.as_ref());
        self.set_session(Some(session));
        Ok(signed_in)
    }

    /// The account of the last start, when the vault still holds its token: no request.
    pub fn restore(&self) -> Result<Option<Account>, MobileError> {
        let session = self.connector.restore()?;
        let restored = session.as_deref().map(account);
        self.set_session(session);
        Ok(restored)
    }

    /// Asks the server for the user's libraries, which it gives only to a token it accepts: who
    /// is signed in, proved. `SignedOut` when it no longer accepts it.
    pub fn who_am_i(&self) -> Result<Account, MobileError> {
        let Some(session) = self.session() else {
            return Err(MobileError::SignedOut {
                why: "no one is signed in".into(),
            });
        };
        session.libraries()?;
        Ok(account(session.as_ref()))
    }

    /// Ends the session: Seerr's key and address are forgotten, the server is told when it can be
    /// reached, the token is forgotten. When the account file cannot be saved, the session stays
    /// and the error says so: the next start would sign back in, so the screen must not show the
    /// user signed out.
    pub fn sign_out(&self) -> Result<(), MobileError> {
        let Some(session) = self.session() else {
            return Ok(());
        };
        let _keeping = requests::lock(&self.seerr_keeping);
        self.forget_seerr_of(&episodes::account_key(session.as_ref()))?;
        session.logout()?;
        self.set_session(None);
        Ok(())
    }

    /// The address of the server signed in, or of the last one: what the sign-in starts from.
    pub fn last_address(&self) -> Option<String> {
        self.connector.last_address()
    }
}
