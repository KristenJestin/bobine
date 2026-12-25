//! Bobine's core for the Android app (#147): `bobine-core` behind a coarse boundary the Kotlin app
//! reaches through UniFFI: what signing in needs (a server's public information, the sign-in
//! itself, the session of the last start and a call that proves its token still works), then
//! what the screens browse (`browse`, #194), mark (`marks`, #236), list (`lists`, #237), and
//! the people and the collections they open (`people`, `collections`, #240), Seerr's
//! Discover and requests (`requests`, #246), and the watchlist (`watchlist`, #338).
//!
//! The token crosses to Kotlin once, as bytes handed to the app's [`TokenVault`], which seals them
//! with the Android Keystore at once and keeps only the sealed form. The password is a parameter
//! of [`Core::sign_in`] and nothing keeps it.

uniffi::setup_scaffolding!();

mod browse;
mod collections;
mod downloads;
mod episodes;
mod kept;
mod labels;
mod lists;
mod marks;
mod people;
mod play;
mod requests;
mod upcoming;
mod watchlist;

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
pub use kept::KeptHome;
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
pub use upcoming::UpcomingEpisode;
pub use watchlist::{WatchDelay, WatchlistChoices, WatchlistPage};

use std::collections::HashSet;
use std::fmt;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Instant;

use bobine_core::jellyfin::JellyfinConnector;
use bobine_core::provider::{Connector, MediaServer, ProviderError, TmdbIndex, Token, TokenStore};
use bobine_core::watchlist::Watchlist;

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

/// What the phone says when `error` stopped what was asked: what happened and what to do, in
/// plain words (#307). The desktop keeps its own words, `ProviderError`'s `Display`.
pub(crate) fn said(error: &ProviderError) -> String {
    match error {
        ProviderError::InvalidAddress => "The address must start with http:// or https://.".into(),
        ProviderError::NotAMediaServer => "No Jellyfin server answers at this address.".into(),
        ProviderError::WrongCredentials => "Wrong username or password.".into(),
        ProviderError::AccountDisabled => {
            "This account is disabled on the server. Ask the server's owner.".into()
        }
        ProviderError::SessionExpired => SIGNED_OUT.into(),
        ProviderError::Forbidden => "The server does not allow this account to open this.".into(),
        ProviderError::NotFound => "This is no longer on the server.".into(),
        ProviderError::Unreachable(_) => "The server cannot be reached. Check the network.".into(),
        ProviderError::Server(status) => {
            format!("The server had a problem ({status}). Try again in a moment.")
        }
        ProviderError::BadAnswer(_) => {
            "The server's answer could not be read. Try again in a moment.".into()
        }
        ProviderError::Keyring(_) | ProviderError::KeyringLocked => {
            "The phone's secure storage failed. Sign in again.".into()
        }
        ProviderError::Storage(_) => "The phone could not save your sign-in. Try again.".into(),
        ProviderError::Write(std::io::ErrorKind::StorageFull) => {
            "The phone is full. Free some space, then try again.".into()
        }
        ProviderError::Write(_) => "The phone could not save the download. Try again.".into(),
    }
}

/// What the phone says once the server no longer accepts the token.
pub(crate) const SIGNED_OUT: &str = "Your session has ended. Sign in again.";

/// What a page asked with no one signed in says.
pub(crate) const NO_ONE: &str = "No one is signed in. Sign in to go on.";

/// What the sign-in says when the account file of the last start cannot be read: signing in
/// starts afresh.
const DAMAGED: &str = "Your sign-in on this phone could not be read. Sign in again.";

/// What the app's log keeps of `error` beyond the sentence: nothing secret, no address, no title.
/// The core's own words for a request's failure carry none (`jellyfin::http::transport`) but
/// for TLS, whose message may name the host; the account file's may hold its path and lines.
pub(crate) fn detail(error: &ProviderError) -> Option<String> {
    match error {
        ProviderError::Unreachable(what) => Some(match what.split_once("TLS: ") {
            Some((before, _)) => format!("the server cannot be reached: {before}TLS"),
            None => error.to_string(),
        }),
        ProviderError::BadAnswer(_) | ProviderError::Keyring(_) | ProviderError::Write(_) => {
            Some(error.to_string())
        }
        ProviderError::Storage(_) => Some("the account file cannot be read or written".into()),
        _ => None,
    }
}

/// A line of the app's log: logcat on the phone, the standard error elsewhere.
pub(crate) fn logged(line: &str) {
    #[cfg(target_os = "android")]
    {
        use std::ffi::{CString, c_char, c_int};
        #[link(name = "log")]
        unsafe extern "C" {
            fn __android_log_write(
                priority: c_int,
                tag: *const c_char,
                text: *const c_char,
            ) -> c_int;
        }
        const INFO: c_int = 4;
        if let Ok(text) = CString::new(line.replace('\0', "")) {
            // SAFETY: both strings are NUL-terminated and outlive the call.
            unsafe {
                __android_log_write(INFO, c"Bobine".as_ptr(), text.as_ptr());
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    eprintln!("bobine: {line}");
}

impl From<ProviderError> for MobileError {
    fn from(error: ProviderError) -> MobileError {
        if let Some(detail) = detail(&error) {
            logged(&detail);
        }
        let why = said(&error);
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
        logged(&format!("the app failed: {}", error.reason));
        MobileError::Refused {
            why: "Something went wrong in the app. Try again.".into(),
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
    /// Held by what keeps the Home (#324), and by signing out, which removes it: an answer that
    /// comes after a sign-out keeps nothing.
    home_keeping: Mutex<()>,
    /// The watchlist's rules over the session (#338), which hold its settings once read: made at
    /// the first call that needs them.
    watchlist: Mutex<Option<Arc<Watchlist>>>,
    /// The ids of the films and series the watchlist held at its last read, changed by what the
    /// phone put in and took out since (#338): a title's page and a long press say it at once,
    /// with no request. None while unknown, and with no watchlist chosen.
    watchlist_held: Mutex<Option<HashSet<String>>>,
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
        self.session()
            .ok_or(MobileError::SignedOut { why: NO_ONE.into() })
    }

    /// What was read of Seerr, of the library and of the watchlist goes with the session it was
    /// read for.
    fn set_session(&self, session: Option<Arc<dyn MediaServer>>) {
        *self.session.lock().unwrap_or_else(|e| e.into_inner()) = session;
        *requests::lock(&self.seerr) = None;
        *requests::lock(&self.tmdb_index) = None;
        *requests::lock(&self.watchlist) = None;
        *requests::lock(&self.watchlist_held) = None;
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
        )
        .map_err(|error| match error {
            ProviderError::Storage(_) => {
                logged("the account file cannot be read: signing in starts afresh");
                MobileError::Refused {
                    why: DAMAGED.into(),
                }
            }
            error => error.into(),
        })?;
        Ok(Arc::new(Core {
            connector,
            folder,
            session: Mutex::new(None),
            vault,
            seerr: Mutex::new(None),
            tmdb_index: Mutex::new(None),
            seerr_keeping: Mutex::new(()),
            tmdb_images: Mutex::new(None),
            home_keeping: Mutex::new(()),
            watchlist: Mutex::new(None),
            watchlist_held: Mutex::new(None),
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
            return Err(MobileError::SignedOut { why: NO_ONE.into() });
        };
        session.libraries()?;
        Ok(account(session.as_ref()))
    }

    /// Ends the session: the Home kept is removed, Seerr's key and address are forgotten, the
    /// server is told when it can be reached, the token is forgotten. When the account file cannot
    /// be saved, the session stays and the error says so: the next start would sign back in, so
    /// the screen must not show the user signed out.
    pub fn sign_out(&self) -> Result<(), MobileError> {
        // The Home kept goes first, whatever the server says, and nothing keeps it again until
        // the session is gone: the viewer's library and history leave the phone with them.
        let _home = requests::lock(&self.home_keeping);
        self.forget_home();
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::ErrorKind;

    #[test]
    fn a_server_failing_says_its_code_and_to_try_again() {
        assert_eq!(
            said(&ProviderError::Server(500)),
            "The server had a problem (500). Try again in a moment."
        );
    }

    #[test]
    fn a_server_out_of_reach_says_to_check_the_network() {
        assert_eq!(
            said(&ProviderError::Unreachable("libraries: timed out".into())),
            "The server cannot be reached. Check the network."
        );
    }

    #[test]
    fn an_ended_session_says_to_sign_in_again() {
        assert_eq!(
            said(&ProviderError::SessionExpired),
            "Your session has ended. Sign in again."
        );
    }

    #[test]
    fn a_wrong_password_says_so() {
        assert_eq!(
            said(&ProviderError::WrongCredentials),
            "Wrong username or password."
        );
    }

    #[test]
    fn an_address_without_its_scheme_says_how_it_starts() {
        assert_eq!(
            said(&ProviderError::InvalidAddress),
            "The address must start with http:// or https://."
        );
    }

    #[test]
    fn an_address_of_another_kind_of_server_says_so() {
        assert_eq!(
            said(&ProviderError::NotAMediaServer),
            "No Jellyfin server answers at this address."
        );
    }

    #[test]
    fn a_disabled_account_says_who_can_help() {
        assert_eq!(
            said(&ProviderError::AccountDisabled),
            "This account is disabled on the server. Ask the server's owner."
        );
    }

    #[test]
    fn a_refused_title_says_the_account_may_not_open_it() {
        assert_eq!(
            said(&ProviderError::Forbidden),
            "The server does not allow this account to open this."
        );
    }

    #[test]
    fn a_title_gone_says_it_is_no_longer_on_the_server() {
        assert_eq!(
            said(&ProviderError::NotFound),
            "This is no longer on the server."
        );
    }

    #[test]
    fn an_unexpected_answer_says_to_try_again() {
        assert_eq!(
            said(&ProviderError::BadAnswer(
                "libraries: not the expected JSON".into()
            )),
            "The server's answer could not be read. Try again in a moment."
        );
    }

    #[test]
    fn a_refused_vault_says_to_sign_in_again() {
        let sentence = "The phone's secure storage failed. Sign in again.";
        assert_eq!(said(&ProviderError::Keyring("refused".into())), sentence);
        assert_eq!(said(&ProviderError::KeyringLocked), sentence);
    }

    #[test]
    fn an_account_file_not_saved_says_to_try_again() {
        assert_eq!(
            said(&ProviderError::Storage(
                "cannot write /data/user/0/org.bobine.app/files/jellyfin.toml: denied".into()
            )),
            "The phone could not save your sign-in. Try again."
        );
    }

    #[test]
    fn a_download_not_written_says_whether_the_phone_is_full() {
        assert_eq!(
            said(&ProviderError::Write(ErrorKind::StorageFull)),
            "The phone is full. Free some space, then try again."
        );
        assert_eq!(
            said(&ProviderError::Write(ErrorKind::PermissionDenied)),
            "The phone could not save the download. Try again."
        );
    }

    /// No sentence starts lowercase, names a path, a parser's line or an internal word.
    #[test]
    fn no_sentence_carries_an_internal_word() {
        let errors = [
            ProviderError::InvalidAddress,
            ProviderError::NotAMediaServer,
            ProviderError::WrongCredentials,
            ProviderError::AccountDisabled,
            ProviderError::SessionExpired,
            ProviderError::Forbidden,
            ProviderError::NotFound,
            ProviderError::Unreachable("libraries: TLS: invalid certificate".into()),
            ProviderError::Server(503),
            ProviderError::BadAnswer("item: not the expected JSON".into()),
            ProviderError::Keyring("locked".into()),
            ProviderError::KeyringLocked,
            ProviderError::Storage("cannot read /data/jellyfin.toml: TOML parse error".into()),
            ProviderError::Write(ErrorKind::Other),
        ];
        for error in errors {
            let sentence = said(&error);
            assert!(sentence.starts_with(char::is_uppercase), "{sentence}");
            assert!(sentence.ends_with('.'), "{sentence}");
            for word in [
                "keyring",
                "item",
                "BadAnswer",
                "/",
                "TOML",
                "HTTP",
                "JSON",
                "TLS",
            ] {
                let rest = sentence.replace("http://", "").replace("https://", "");
                assert!(!rest.contains(word), "{sentence} says {word}");
            }
        }
    }

    #[test]
    fn the_detail_goes_to_the_log_without_an_address() {
        assert_eq!(
            detail(&ProviderError::Unreachable("libraries: timed out".into())).as_deref(),
            Some("the server cannot be reached: libraries: timed out")
        );
        assert_eq!(
            detail(&ProviderError::BadAnswer(
                "libraries: not the expected JSON".into()
            ))
            .as_deref(),
            Some("the server gave an unexpected answer: libraries: not the expected JSON")
        );
        let tls = detail(&ProviderError::Unreachable(
            "libraries: TLS: certificate not valid for media.invented.example".into(),
        ))
        .unwrap();
        assert!(!tls.contains("invented.example"), "{tls}");
        let damaged = detail(&ProviderError::Storage(
            "cannot read /data/jellyfin.toml: TOML parse error at line 1\naddress = \"https://media.invented.example\"".into(),
        ))
        .unwrap();
        assert!(!damaged.contains("invented.example"), "{damaged}");
        assert!(!damaged.contains("/data"), "{damaged}");
        assert_eq!(detail(&ProviderError::Server(500)), None);
    }
}
