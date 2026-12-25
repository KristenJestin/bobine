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

use std::collections::BTreeMap;
use std::collections::HashSet;
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use bobine_core::provider::{MediaServer, TmdbIndex, Token, TokenStore};
use bobine_core::requests::{
    ActingAs, Ask, Availability, DiscoverRow, Discovered, Download, MediaKind, MyRequest, Progress,
    RequestError, RequestServer, RequestStatus, ServerCheck, TitleDetail, TmdbImage, progress,
};
use bobine_core::seerr::{SeerrClient, with_scheme};

use crate::episodes::account_key;
use crate::{Core, MobileError, Vault};

/// The file, in the app's private folder, of Seerr's address for each account. Never the key.
const ADDRESS_FILE: &str = "seerr.toml";

/// How old the library's index may be when a search starts: older, it is read again.
const INDEX_AGE: Duration = Duration::from_secs(5 * 60);

/// The rows of Discover, in `DiscoverRow::ALL`'s order, as the desktop names them.
const ROWS: [&str; 4] = ["Trending", "Popular films", "Popular series", "Upcoming"];

/// Said when an address over https cannot be reached, as the desktop says it.
const HTTPS_UNREACHABLE: &str = "Seerr cannot be reached over https: it may be down, or its \
                                 certificate refused. Type http:// only for a server on your \
                                 own network: the key then goes unencrypted.";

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
    /// `2017 · Film`.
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
    /// Why the row could not be read: the others show all the same.
    pub error: Option<String>,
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

/// A season a series' request offers: neither had nor asked for, in standard or in 4K.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeerrSeason {
    pub number: u32,
    pub name: String,
    pub episodes: u32,
    /// It may be asked for in standard definition.
    pub standard: bool,
    /// It may be asked for in 4K.
    pub ultra_hd: bool,
}

/// A title's 4K version, which Seerr keeps apart: shown only when Seerr has a 4K Radarr (or
/// Sonarr) and lets the viewer ask in 4K.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeerrUltraHd {
    /// Its pill, `4K · Pending`; none while nobody asked for it.
    pub status: Option<String>,
    /// It may be asked for: a film nobody asked in 4K, a series with seasons left to ask in 4K.
    pub can_request: bool,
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
    /// A standard request may be made: a film nobody asked for, a series with seasons left to
    /// ask for.
    pub can_request: bool,
    /// The seasons a request may ask for, in standard or in 4K, all of them checked at first.
    pub seasons: Vec<SeerrSeason>,
    /// Its 4K version; none when Seerr offers no 4K to the viewer, or cannot say.
    pub ultra_hd: Option<SeerrUltraHd>,
}

/// The client of the Seerr configured, for the account it was made for.
pub(crate) struct Connected {
    account: String,
    client: Arc<dyn RequestServer>,
}

pub(crate) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

/// Where the vault keeps the key of an account's Seerr: a name of its own, beside the token's.
fn key_name(account: &str) -> String {
    format!("seerr-api-key:{account}")
}

fn refused(why: &str) -> MobileError {
    MobileError::Refused { why: why.into() }
}

/// A failure of Seerr, in the desktop's words.
fn said(error: RequestError) -> MobileError {
    let why = error_line(&error);
    match error {
        RequestError::Unreachable(_) => MobileError::Unreachable { why },
        _ => MobileError::Refused { why },
    }
}

/// A failure of the test of a new address and key: over https, the hint the desktop gives.
fn said_testing(address: &str, error: RequestError) -> MobileError {
    match error {
        RequestError::Unreachable(_) if address.starts_with("https://") => {
            MobileError::Unreachable {
                why: HTTPS_UNREACHABLE.into(),
            }
        }
        other => said(other),
    }
}

/// A failure of the request server, in a line of the page (`src/discover.rs`).
pub fn error_line(error: &RequestError) -> String {
    match error {
        RequestError::InvalidAddress => "The address must start with http:// or https://.".into(),
        RequestError::NotARequestServer => "No Seerr server answers at this address.".into(),
        RequestError::Redirected => "Seerr answered with a redirect: check the address.".into(),
        RequestError::KeyRefused => "Seerr refused the API key.".into(),
        RequestError::Quota => "Your request quota is reached.".into(),
        RequestError::Forbidden => "Seerr does not allow your account to do this.".into(),
        RequestError::AlreadyRequested => "It was requested already.".into(),
        RequestError::NotFound => "Seerr does not know this title.".into(),
        RequestError::Unreachable(_) => "Seerr cannot be reached. Check the network.".into(),
        RequestError::Server(status) => {
            format!("Seerr had a problem ({status}). Try again in a moment.")
        }
        RequestError::BadAnswer(_) => {
            "Seerr's answer could not be read. Try again in a moment.".into()
        }
    }
}

fn check_lines(check: &ServerCheck) -> SeerrCheck {
    let owner_line = match &check.acting_as {
        ActingAs::Viewer(_) => None,
        ActingAs::Owner(name) => Some(format!(
            "No Seerr user has your Jellyfin account: requests go as {name}."
        )),
    };
    SeerrCheck {
        line: format!("Connected to Seerr {}.", check.version),
        owner_line,
    }
}

/// The library page of a title of Seerr, when the library holds it.
fn in_library(index: Option<&TmdbIndex>, kind: MediaKind, tmdb: u64) -> Option<String> {
    let index = index?;
    match kind {
        MediaKind::Movie => index.films.get(&tmdb),
        MediaKind::Tv => index.series.get(&tmdb),
    }
    .map(|item| item.0.clone())
}

/// The small pill of a card or a page; none for a title nobody asked for.
fn status_label(availability: Availability, in_library: bool) -> Option<&'static str> {
    if in_library {
        return Some("In library");
    }
    match availability {
        Availability::Missing => None,
        Availability::Pending => Some("Pending"),
        // Nothing is processing until a download shows: a card says what the request is.
        Availability::Processing => Some("Requested"),
        Availability::PartiallyAvailable => Some("Partially available"),
        Availability::Available => Some("Available"),
        Availability::Blocked => Some("Blocked"),
    }
}

/// How long a download has left, as a pill says it: "2 min left".
fn left_text(left: Duration) -> String {
    let minutes = left.as_secs().div_ceil(60);
    match minutes {
        _ if left.as_secs() < 60 => "less than a minute left".into(),
        1..=59 => format!("{minutes} min left"),
        60..=1439 => match (minutes / 60, minutes % 60) {
            (hours, 0) => format!("{hours} h left"),
            (hours, minutes) => format!("{hours} h {minutes} min left"),
        },
        _ => format!("{} d {} h left", minutes / 1440, minutes % 1440 / 60),
    }
}

/// What the downloads of a title come to, while it is on its way and not in the library.
fn download_progress(
    availability: Availability,
    in_library: bool,
    downloads: &[Download],
) -> Option<Progress> {
    let downloading = !in_library
        && matches!(
            availability,
            Availability::Processing | Availability::PartiallyAvailable
        );
    progress(downloads).filter(|_| downloading)
}

/// The pill of a title's page: the library's word, else what is downloading, else the status.
fn page_status(
    kind: MediaKind,
    availability: Availability,
    in_library: bool,
    downloads: &[Download],
) -> Option<String> {
    if let Some(sum) = download_progress(availability, in_library, downloads) {
        return Some(match (kind, sum.entries, sum.time_left) {
            (MediaKind::Tv, 2.., _) => {
                format!("Downloading {} episodes · {}%", sum.entries, sum.percent)
            }
            (_, _, Some(left)) => {
                format!("Downloading · {}% · {}", sum.percent, left_text(left))
            }
            _ => format!("Downloading · {}%", sum.percent),
        });
    }
    match (availability, in_library) {
        (Availability::Processing, false) => Some("Approved, waiting for a download".into()),
        _ => status_label(availability, in_library).map(str::to_string),
    }
}

/// What a request of the viewer's list says of itself.
fn request_label(status: RequestStatus) -> &'static str {
    match status {
        RequestStatus::Pending => "Pending",
        RequestStatus::Approved => "Requested",
        RequestStatus::Declined => "Declined",
        RequestStatus::Failed => "Failed",
        // As Seerr shows it: by its title, which came.
        RequestStatus::Completed => "Available",
    }
}

/// The pill of a card of the viewer's requests: the download of an approved one, else its word.
fn my_request_label(request: &MyRequest, in_library: bool) -> String {
    let downloading = (request.status == RequestStatus::Approved)
        .then(|| {
            download_progress(request.title.availability, in_library, &request.downloads)
                .map(|sum| format!("Downloading · {}%", sum.percent))
        })
        .flatten();
    downloading.unwrap_or_else(|| request_label(request.status).to_string())
}

fn caption(year: Option<i32>, kind: MediaKind) -> String {
    let kind = match kind {
        MediaKind::Movie => "Film",
        MediaKind::Tv => "Series",
    };
    match year {
        Some(year) => format!("{year} · {kind}"),
        None => kind.into(),
    }
}

fn path(image: Option<&TmdbImage>) -> Option<String> {
    image.map(|image| image.0.clone())
}

fn card(title: &Discovered, index: Option<&TmdbIndex>) -> SeerrCard {
    let in_library = in_library(index, title.kind, title.tmdb);
    SeerrCard {
        kind: title.kind.into(),
        tmdb: title.tmdb,
        title: title.title.clone(),
        caption: caption(title.year, title.kind),
        poster: path(title.poster.as_ref()),
        status: status_label(title.availability, in_library.is_some()).map(str::to_string),
        in_library,
    }
}

/// `1h 52m`, as the desktop's pages say a length.
fn short_duration(duration: Duration) -> String {
    let minutes = duration.as_secs() / 60;
    match (minutes / 60, minutes % 60) {
        (0, 0) => format!("{}s", duration.as_secs()),
        (0, minutes) => format!("{minutes}m"),
        (hours, 0) => format!("{hours}h"),
        (hours, minutes) => format!("{hours}h {minutes}m"),
    }
}

/// The facts under a title: its year, a film's length, a series' seasons. The rating and the
/// genres are shown apart, as on the phone's other pages.
fn facts(detail: &TitleDetail) -> String {
    let title = &detail.title;
    let mut parts = Vec::new();
    parts.extend(title.year.map(|year| year.to_string()));
    parts.extend(detail.runtime.map(short_duration));
    if title.kind == MediaKind::Tv && !detail.seasons.is_empty() {
        parts.push(match detail.seasons.len() {
            1 => "1 season".into(),
            many => format!("{many} seasons"),
        });
    }
    parts.join(" · ")
}

/// Whether a request may be made of a title at `availability`, `seasons` the seasons left to ask
/// for. Without the library's index, nothing is offered: the title may be on the server already.
fn requestable(
    kind: MediaKind,
    availability: Availability,
    held: bool,
    indexed: bool,
    seasons: bool,
) -> bool {
    indexed
        && !held
        && match kind {
            MediaKind::Movie => availability == Availability::Missing,
            MediaKind::Tv => {
                !matches!(
                    availability,
                    Availability::Available | Availability::Blocked
                ) && seasons
            }
        }
}

/// `ultra_hd`: Seerr offers the viewer 4K for this kind of title; else nothing of 4K shows.
fn title_page(detail: &TitleDetail, index: Option<&TmdbIndex>, ultra_hd: bool) -> SeerrTitle {
    let title = &detail.title;
    let in_library = in_library(index, title.kind, title.tmdb);
    let held = in_library.is_some();
    let seasons: Vec<SeerrSeason> = (detail.seasons.iter())
        .map(|season| SeerrSeason {
            number: season.number,
            name: season.name.clone(),
            episodes: season.episodes,
            standard: !season.taken,
            ultra_hd: ultra_hd && !season.taken_4k,
        })
        .filter(|season| season.standard || season.ultra_hd)
        .collect();
    let can_request = requestable(
        title.kind,
        title.availability,
        held,
        index.is_some(),
        seasons.iter().any(|season| season.standard),
    );
    let ultra_hd = ultra_hd.then(|| SeerrUltraHd {
        status: status_label(detail.availability_4k, false).map(|status| format!("4K · {status}")),
        can_request: requestable(
            title.kind,
            detail.availability_4k,
            held,
            index.is_some(),
            seasons.iter().any(|season| season.ultra_hd),
        ),
    });
    SeerrTitle {
        kind: title.kind.into(),
        tmdb: title.tmdb,
        title: title.title.clone(),
        facts: facts(detail),
        rating: title.rating,
        overview: title.overview.clone(),
        genres: detail.genres.clone(),
        poster: path(title.poster.as_ref()),
        backdrop: path(title.backdrop.as_ref()),
        cast: (detail.cast.iter())
            .map(|person| SeerrPerson {
                name: person.name.clone(),
                character: person.character.clone(),
                photo: path(person.photo.as_ref()),
            })
            .collect(),
        status: page_status(title.kind, title.availability, held, &detail.downloads),
        in_library,
        can_request,
        seasons,
        ultra_hd,
    }
}

/// What was just asked for shows as asked, whatever Seerr says yet: the title pending, a series'
/// seasons taken; in 4K when it was asked in 4K, the standard version as it was.
fn asked(detail: &mut TitleDetail, ask: &Ask, ultra_hd: bool) {
    let availability = if ultra_hd {
        &mut detail.availability_4k
    } else {
        &mut detail.title.availability
    };
    if *availability == Availability::Missing {
        *availability = Availability::Pending;
    }
    if let Ask::Tv(_, seasons) = ask {
        for season in &mut detail.seasons {
            let taken = if ultra_hd {
                &mut season.taken_4k
            } else {
                &mut season.taken
            };
            *taken |= seasons.contains(&season.number);
        }
    }
}

/// Whether Seerr offers the viewer 4K for this kind of title; in doubt (its settings cannot be
/// read), no.
fn offers_ultra_hd(seerr: &dyn RequestServer, kind: SeerrKind) -> bool {
    seerr.ultra_hd(kind.into()).unwrap_or(false)
}

/// Seerr's address of each account; a file that cannot be read holds none.
fn addresses(folder: &Path) -> BTreeMap<String, String> {
    std::fs::read_to_string(folder.join(ADDRESS_FILE))
        .ok()
        .and_then(|text| toml::from_str(&text).ok())
        .unwrap_or_default()
}

/// Written beside, then moved over: a phone switched off mid-write leaves the last whole file.
fn keep_addresses(folder: &Path, kept: &BTreeMap<String, String>) -> Result<(), MobileError> {
    let failed = |error: &dyn std::fmt::Display| {
        crate::logged(&format!("Seerr's address cannot be kept: {error}"));
        MobileError::Refused {
            why: "The phone could not save Seerr's address. Try again.".into(),
        }
    };
    let path = folder.join(ADDRESS_FILE);
    let text = toml::to_string(kept).map_err(|e| failed(&e))?;
    let next = path.with_extension("toml.next");
    std::fs::write(&next, text).map_err(|e| failed(&e))?;
    std::fs::rename(&next, &path).map_err(|e| failed(&e))
}

impl Core {
    /// The account signed in (`<server id>/<user id>`) and the viewer's id.
    fn seerr_account(&self) -> Result<(String, String), MobileError> {
        let session = self.signed_in()?;
        Ok((account_key(session.as_ref()), session.user_id().to_owned()))
    }

    fn vault(&self) -> Vault {
        Vault(self.vault.clone())
    }

    fn open_seerr(
        &self,
        address: &str,
        key: Token,
        viewer: &str,
    ) -> Result<Arc<dyn RequestServer>, RequestError> {
        let images = lock(&self.tmdb_images).clone();
        let client = match images {
            Some(images) => SeerrClient::with_images(address, key, viewer, images)?,
            None => SeerrClient::new(address, key, viewer)?,
        };
        Ok(Arc::new(client))
    }

    /// The client of the account's Seerr, made once from its address and its key; none while
    /// either is missing.
    pub(crate) fn seerr(&self) -> Result<Option<Arc<dyn RequestServer>>, MobileError> {
        let (account, viewer) = self.seerr_account()?;
        if let Some(connected) = lock(&self.seerr).as_ref()
            && connected.account == account
        {
            return Ok(Some(connected.client.clone()));
        }
        let Some(address) = addresses(&self.folder).remove(&account) else {
            return Ok(None);
        };
        let Some(key) = self.vault().load(&key_name(&account))? else {
            return Ok(None);
        };
        let client = self.open_seerr(&address, key, &viewer).map_err(said)?;
        *lock(&self.seerr) = Some(Connected {
            account,
            client: client.clone(),
        });
        Ok(Some(client))
    }

    fn configured_seerr(&self) -> Result<Arc<dyn RequestServer>, MobileError> {
        self.seerr()?
            .ok_or_else(|| refused("Add the address and the API key to connect."))
    }

    /// The library by TMDb id: the one read last, unless it is older than `age`, then read
    /// again. None while it was never read: then nothing is offered, since the library may hold
    /// it. What is read for a session that ended meanwhile is not kept.
    fn tmdb_index(&self, age: Option<Duration>) -> Option<TmdbIndex> {
        let kept = lock(&self.tmdb_index).clone();
        if let Some((index, read)) = &kept
            && age.is_none_or(|age| read.elapsed() < age)
        {
            return Some(index.clone());
        }
        let session = self.session()?;
        let Ok(index) = session.tmdb_index() else {
            return kept.map(|(index, _)| index);
        };
        let mut stored = lock(&self.tmdb_index);
        if self.same_session(&session) {
            *stored = Some((index.clone(), Instant::now()));
        }
        Some(index)
    }

    /// Whether `session` is still the one signed in.
    fn same_session(&self, session: &Arc<dyn MediaServer>) -> bool {
        self.session()
            .is_some_and(|now| std::ptr::addr_eq(Arc::as_ptr(&now), Arc::as_ptr(session)))
    }

    /// Forgets the account's Seerr: its key in the vault, its address, its client. The caller
    /// holds `seerr_keeping`.
    pub(crate) fn forget_seerr_of(&self, account: &str) -> Result<(), MobileError> {
        *lock(&self.seerr) = None;
        self.vault().delete(&key_name(account))?;
        let mut kept = addresses(&self.folder);
        if kept.remove(account).is_some() {
            keep_addresses(&self.folder, &kept)?;
        }
        Ok(())
    }
}

#[uniffi::export]
impl Core {
    /// Seerr's address and whether its key is kept, for the account signed in: no request.
    pub fn seerr_settings(&self) -> Result<SeerrSettings, MobileError> {
        let (account, _) = self.seerr_account()?;
        Ok(SeerrSettings {
            address: addresses(&self.folder).remove(&account),
            key_saved: self.vault().load(&key_name(&account))?.is_some(),
        })
    }

    /// The Settings' Save: the address typed and the key, when one was typed (else the key
    /// kept), tested together first. Only what Seerr accepts is kept: a wrong key says so and
    /// is not kept, nor the address with it.
    pub fn save_seerr(
        &self,
        address: String,
        key: Option<String>,
    ) -> Result<SeerrCheck, MobileError> {
        let session = self.signed_in()?;
        let (account, viewer) = (account_key(session.as_ref()), session.user_id().to_owned());
        let address = with_scheme(&address);
        let typed = key
            .map(|key| key.trim().to_owned())
            .filter(|key| !key.is_empty())
            .map(Token::new);
        let name = key_name(&account);
        let key = match typed {
            Some(key) => key,
            None => match self.vault().load(&name)? {
                Some(kept) => kept,
                None => return Err(refused("Add the API key to connect.")),
            },
        };
        if address.is_empty() {
            return Err(refused("Add the address to connect."));
        }
        let client = (self.open_seerr(&address, key.clone(), &viewer))
            .map_err(|e| said_testing(&address, e))?;
        let check = client.check().map_err(|e| said_testing(&address, e))?;
        // Seerr may answer after a sign-out: what it accepted is then no one's to keep.
        let _keeping = lock(&self.seerr_keeping);
        if !self.same_session(&session) {
            return Err(MobileError::SignedOut {
                why: crate::NO_ONE.into(),
            });
        }
        self.vault().save(&name, &key)?;
        let mut kept = addresses(&self.folder);
        kept.insert(account.clone(), address);
        keep_addresses(&self.folder, &kept)?;
        *lock(&self.seerr) = Some(Connected { account, client });
        Ok(check_lines(&check))
    }

    /// The Settings' Test: the Seerr kept, asked again.
    pub fn test_seerr(&self) -> Result<SeerrCheck, MobileError> {
        let check = self.configured_seerr()?.check().map_err(said)?;
        Ok(check_lines(&check))
    }

    /// Forgets Seerr's address and key: nothing of Seerr shows any more.
    pub fn forget_seerr(&self) -> Result<(), MobileError> {
        let (account, _) = self.seerr_account()?;
        let _keeping = lock(&self.seerr_keeping);
        self.forget_seerr_of(&account)
    }

    /// Discover's rows: trending, popular films, popular series, upcoming. The library is read
    /// again by TMDb id, so a card says what it holds. A row that cannot be read says why, the
    /// others show; only when none can is it a failure.
    pub fn seerr_discover(&self) -> Result<Vec<SeerrShelf>, MobileError> {
        let seerr = self.configured_seerr()?;
        let index = self.tmdb_index(Some(Duration::ZERO));
        let mut shelves = Vec::new();
        let mut failure = None;
        for (row, heading) in DiscoverRow::ALL.into_iter().zip(ROWS) {
            let (cards, error) = match seerr.discover(row) {
                Ok(titles) => (
                    titles.iter().map(|t| card(t, index.as_ref())).collect(),
                    None,
                ),
                Err(error) => {
                    let line = error_line(&error);
                    failure = Some(error);
                    (Vec::new(), Some(line))
                }
            };
            shelves.push(SeerrShelf {
                heading: heading.into(),
                cards,
                error,
            });
        }
        match failure {
            Some(error) if shelves.iter().all(|shelf| shelf.error.is_some()) => Err(said(error)),
            _ => Ok(shelves),
        }
    }

    /// The viewer's requests, the latest first: Discover's last row. A title asked for twice
    /// (two seasons of a series, one after the other) is one card, its latest request's.
    pub fn seerr_requests(&self) -> Result<Vec<SeerrRequest>, MobileError> {
        let seerr = self.configured_seerr()?;
        let index = self.tmdb_index(None);
        let mine = seerr.my_requests().map_err(said)?;
        let mut shown = HashSet::new();
        Ok(mine
            .iter()
            .filter(|request| shown.insert((request.title.kind, request.title.tmdb)))
            .map(|request| {
                let card = card(&request.title, index.as_ref());
                SeerrRequest {
                    label: my_request_label(request, card.in_library.is_some()),
                    card,
                }
            })
            .collect())
    }

    /// A title's page; its 4K version only when Seerr says it offers 4K to the viewer.
    pub fn seerr_title(&self, kind: SeerrKind, tmdb: u64) -> Result<SeerrTitle, MobileError> {
        let seerr = self.configured_seerr()?;
        let detail = seerr.title(kind.into(), tmdb).map_err(said)?;
        let ultra_hd = offers_ultra_hd(seerr.as_ref(), kind);
        Ok(title_page(
            &detail,
            self.tmdb_index(None).as_ref(),
            ultra_hd,
        ))
    }

    /// Asks for a film, or for the `seasons` of a series, in 4K when `ultra_hd`: the title shows
    /// as asked at once, read again when Seerr answers, else as it was read before, marked. A
    /// refusal says why in the desktop's words (quota, not allowed, asked already).
    pub fn seerr_request(
        &self,
        kind: SeerrKind,
        tmdb: u64,
        seasons: Vec<u32>,
        ultra_hd: bool,
    ) -> Result<SeerrTitle, MobileError> {
        let seerr = self.configured_seerr()?;
        let ask = match kind {
            SeerrKind::Movie => Ask::Movie(tmdb),
            SeerrKind::Tv if seasons.is_empty() => return Err(refused("Choose a season.")),
            SeerrKind::Tv => Ask::Tv(tmdb, seasons),
        };
        let before = seerr.title(kind.into(), tmdb).map_err(said)?;
        if ultra_hd {
            seerr.request_ultra_hd(&ask).map_err(said)?;
        } else {
            seerr.request(&ask).map_err(said)?;
        }
        // It went through: a failed read after it says nothing against it.
        let mut detail = seerr.title(kind.into(), tmdb).unwrap_or(before);
        asked(&mut detail, &ask, ultra_hd);
        let offered = offers_ultra_hd(seerr.as_ref(), kind);
        Ok(title_page(&detail, self.tmdb_index(None).as_ref(), offered))
    }

    /// "Not on your server": Seerr's films and series for `query` that the library does not
    /// hold; none while Seerr is not configured, nor while the library's index cannot be read.
    /// An index older than a few minutes is read again.
    pub fn seerr_search(&self, query: String) -> Result<Vec<SeerrCard>, MobileError> {
        let query = query.trim();
        if query.is_empty() {
            return Ok(Vec::new());
        }
        let Some(seerr) = self.seerr()? else {
            return Ok(Vec::new());
        };
        let Some(index) = self.tmdb_index(Some(INDEX_AGE)) else {
            return Ok(Vec::new());
        };
        let found = seerr.search(query).map_err(said)?;
        Ok(found
            .iter()
            .filter(|title| in_library(Some(&index), title.kind, title.tmdb).is_none())
            .map(|title| card(title, Some(&index)))
            .collect())
    }

    /// The bytes of a TMDb picture (`path`, from a card or a page), `width` pixels wide or a
    /// little more. TMDb is asked without the key.
    pub fn seerr_image(&self, path: String, width: u32) -> Result<Vec<u8>, MobileError> {
        (self.configured_seerr()?)
            .image(&TmdbImage(path), width)
            .map_err(said)
    }

    /// TMDb's pictures from `address` instead of TMDb: a test's own server, so that no test
    /// reaches the internet. The app never calls it.
    pub fn seerr_pictures_from(&self, address: String) {
        *lock(&self.tmdb_images) = Some(address);
        *lock(&self.seerr) = None;
    }
}
