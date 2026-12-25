//! What the app's screens browse (#194): the Home's rows, a library's posters, a film's and a
//! series' pages, the search. Every call answers records made for the screens: ids, titles,
//! years, progress and the images' keys ([`Picture`]), never the token nor an address that
//! carries it. An image's bytes are fetched by the core itself ([`Core::image`]), the token in
//! the `Authorization` header: the app never builds an image address.

use std::sync::Arc;
use std::time::Duration;

use bobine_core::library::Sort;
use bobine_core::provider::{
    self, CastMember, Episode, Feature, FeatureKind, Film, FilmQuery, FilmSort, Filters, ImageKind,
    ImageRef, ItemId, MediaServer, MediaSource, Series, SeriesHit, Title, Trailers,
};
use serde::{Deserialize, Serialize};

use crate::{Core, MobileError, labels};

/// Which picture of an item.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum, Serialize, Deserialize)]
pub enum PictureKind {
    /// A poster, a person's photo, an episode's still.
    Primary,
    Backdrop,
    /// The title drawn as an image.
    Logo,
}

/// An image the server holds, by its item, its kind and its tag (which changes when the image
/// does): what the app hands back to [`Core::image`], and its cache's key. No address.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, Serialize, Deserialize)]
pub struct Picture {
    pub item: String,
    pub kind: PictureKind,
    pub tag: String,
}

/// Which page a card opens.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum, Serialize, Deserialize)]
pub enum Opens {
    Film,
    Series,
}

/// A poster in a row, a grid or the search: an episode is shown by its series, which it opens.
#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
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
    /// The item ([`Card::key`]) is in the user's list, an episode its own mark (#327): unknown for
    /// a series handed through one of its seasons, whose list says nothing of it.
    pub favourite: Option<bool>,
    /// The item ([`Card::key`]) is watched, a series every episode of it: unknown as above.
    pub watched: Option<bool>,
    /// The year a film came out, a series began; none for an episode.
    pub year: Option<i32>,
    /// The title as a library sorts it, without its leading article: `Quiet Harbour`.
    pub sort_title: String,
    /// Its wide picture, which Continue watching shows: an episode's still, a film's backdrop.
    pub wide: Option<Picture>,
    /// What is left of it once started, under its wide card: `1h 12m left`, an episode's
    /// `S2 · E1 · 18m left`; none when it was not started, or was finished.
    pub left: Option<String>,
    /// An episode's season, which its series' page opens on from the Favorites (#327).
    pub season: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum, Serialize, Deserialize)]
pub enum LibraryKind {
    Films,
    Series,
}

/// A library of films or of series: the others (collections, music) are not browsed here. Not
/// `Library`: the Kotlin bindings import JNA's `Library`, which that name would hide.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, Serialize, Deserialize)]
pub struct MediaLibrary {
    pub id: String,
    pub name: String,
    pub kind: LibraryKind,
}

/// What a library gained lately.
#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
pub struct Shelf {
    pub library: MediaLibrary,
    pub cards: Vec<Card>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
pub struct Home {
    pub continue_watching: Vec<Card>,
    /// The next episode of each series in progress, those already in Continue watching left out.
    pub next_up: Vec<Card>,
    /// One row per library of films or series, the newest first.
    pub recently_added: Vec<Shelf>,
    pub libraries: Vec<MediaLibrary>,
    /// The server has collections: the libraries' pills end with Collections (#240). False too
    /// when they could not be asked: the Home shows without them.
    pub collections: bool,
}

/// A title the top of the Home shows (#238): the desktop's header (`featured`), on its backdrop.
#[derive(Debug, Clone, PartialEq, uniffi::Record, Serialize, Deserialize)]
pub struct Featured {
    pub id: String,
    pub opens: Opens,
    pub title: String,
    /// The title drawn as an image, when the server has one: shown in place of the title.
    pub logo: Option<Picture>,
    pub backdrop: Option<Picture>,
    /// Its line of facts, apart: `1998`, `★ 7.4`, `1h 50m`, `PG-13`.
    pub facts: Vec<String>,
    /// `Resume from 20m` for a film started, else `Play`.
    pub play: String,
}

/// One page of a library's posters, and how many there are in all.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Posters {
    pub cards: Vec<Card>,
    pub total: u32,
    /// Where the first card stands in the whole library: the start asked, or the first title of
    /// the letter asked.
    pub start: u32,
}

/// How a library's grid is ordered, each way in the desktop's direction: the newest, the latest
/// year, the best rated first, the titles from A to Z.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LibrarySort {
    Added,
    Title,
    Year,
    Rating,
}

/// What a library's grid asks: its order and what narrows it, which the server applies over the
/// whole library, and the letter to jump to.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LibraryAsk {
    pub sort: LibrarySort,
    /// Only what the user has not watched.
    pub unwatched: bool,
    pub genre: Option<String>,
    /// The first year of a decade, `1990` for the nineties.
    pub decade: Option<i32>,
    /// `A` to `Z`, or `#`: the page starts at the first title of that letter in the library's
    /// order, wherever it is, and [`Posters::start`] says where.
    pub letter: Option<String>,
}

/// What a library offers to filter by.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LibraryChoices {
    pub genres: Vec<String>,
    /// The first year of each decade that holds a title, the latest first.
    pub decades: Vec<i32>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Person {
    pub id: String,
    pub name: String,
    pub role: Option<String>,
    pub photo: Option<Picture>,
}

/// A film's director, with the id that opens their page when the server gives one.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Director {
    pub id: Option<String>,
    pub name: String,
}

/// One version of a film or an episode, named as the desktop names it (`4K HDR10`), with its
/// tracks, each its language and its format (`English`, `TrueHD 7.1`).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Version {
    pub id: String,
    pub name: String,
    pub audio: Vec<labels::TrackLabel>,
    pub subtitles: Vec<labels::TrackLabel>,
}

/// The trailer a page offers (#245).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum Trailer {
    /// The file the server holds: [`Core::trailer`] plays it in the app's player.
    Server,
    /// A page of YouTube or Vimeo, `https` only: the phone's own app for it opens it, never the
    /// app's player.
    Web { address: String },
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
    pub directors: Vec<Director>,
    pub overview: Option<String>,
    pub poster: Option<Picture>,
    pub backdrop: Option<Picture>,
    /// The title drawn as an image, when the server has one: shown in place of the title (#373).
    pub logo: Option<Picture>,
    pub progress: Option<f32>,
    pub watched: bool,
    /// In the user's list.
    pub favourite: bool,
    pub versions: Vec<Version>,
    pub cast: Vec<Person>,
    /// The server lets the user download it: its page shows Download (#149).
    pub downloadable: bool,
    pub trailer: Option<Trailer>,
    /// The titles the server suggests beside it, its page's last row (#374).
    pub similar: Vec<Card>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SeasonRow {
    pub id: String,
    pub name: String,
    /// How many of its episodes are not watched.
    pub unwatched: u32,
    /// How many episodes it holds, when the server said: the Download sheet says it (#283).
    pub episodes: Option<u32>,
    /// Its number, when the server said: its episodes to come are found by it (#355).
    pub number: Option<u32>,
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
    /// In the user's list (#327).
    pub favourite: bool,
    /// The server lets the user download it (#149).
    pub downloadable: bool,
    /// Its versions: with several, the series' page asks which one plays.
    pub versions: Vec<Version>,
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
    /// The title drawn as an image, when the server has one: shown in place of the title (#373).
    pub logo: Option<Picture>,
    pub cast: Vec<Person>,
    /// In the user's list.
    pub favourite: bool,
    pub seasons: Vec<SeasonRow>,
    /// The episode the user would watch next; none when every one is watched.
    pub next: Option<EpisodeRow>,
    /// When the server names no next episode (every one watched, mostly), the series' first: the
    /// main button plays it, `Play again` when it is watched.
    pub again: Option<EpisodeRow>,
    pub trailer: Option<Trailer>,
    /// The series the server suggests beside it, its page's last row (#374).
    pub similar: Vec<Card>,
}

impl Core {
    pub(crate) fn signed_in(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        self.session().ok_or_else(|| MobileError::SignedOut {
            why: crate::NO_ONE.into(),
        })
    }

    /// One page of a library's films or series, from `start` or from the letter asked.
    fn posters(
        &self,
        library: String,
        kind: LibraryKind,
        ask: &LibraryAsk,
        start: u32,
        limit: u32,
    ) -> Result<Posters, MobileError> {
        let session = self.signed_in()?;
        let library = ItemId(library);
        let (mut sort, descending) = Sort::from(ask.sort).order();
        // A series gains episodes: it was added when its newest one was, as on the Home's row.
        if kind == LibraryKind::Series && sort == FilmSort::DateAdded {
            sort = FilmSort::LastAdded;
        }
        let mut query = FilmQuery {
            sort,
            descending,
            filters: Filters {
                genre: ask.genre.clone(),
                decade: ask.decade,
                unwatched: ask.unwatched,
            },
            before: None,
            start,
            limit,
        };
        let page = |query: &FilmQuery| -> Result<Posters, MobileError> {
            Ok(match kind {
                LibraryKind::Films => {
                    let page = session.films(&library, query)?;
                    Posters {
                        cards: page.items.iter().map(card_of_film).collect(),
                        total: page.total,
                        start: query.start,
                    }
                }
                LibraryKind::Series => {
                    let page = session.series(&library, query)?;
                    Posters {
                        cards: page.items.iter().map(card_of_series).collect(),
                        total: page.total,
                        start: query.start,
                    }
                }
            })
        };
        if let Some(letter) = letter(ask) {
            // As the desktop finds it: how many titles sort before the letter, under the same
            // filters, is where its first one stands. One title is enough to learn the count.
            let before = FilmQuery {
                before: Some(letter),
                start: 0,
                limit: 1,
                ..query.clone()
            };
            query.start = page(&before)?.total;
        }
        page(&query)
    }
}

/// The letter asked, in capitals; none for `#`, which starts the list.
fn letter(ask: &LibraryAsk) -> Option<char> {
    let letter = ask.letter.as_deref()?.chars().next()?.to_ascii_uppercase();
    letter.is_ascii_alphabetic().then_some(letter)
}

impl From<LibrarySort> for Sort {
    fn from(sort: LibrarySort) -> Sort {
        match sort {
            LibrarySort::Added => Sort::Added,
            LibrarySort::Title => Sort::Title,
            LibrarySort::Year => Sort::Year,
            LibrarySort::Rating => Sort::Rating,
        }
    }
}

#[uniffi::export]
impl Core {
    /// The Home: Continue watching, Next up, what each library gained, and the libraries.
    pub fn home(&self) -> Result<Home, MobileError> {
        let session = self.signed_in()?;
        let session = session.as_ref();
        // Its requests go together (#324): in line, each waiting for the one before, they cost a
        // second or more on mobile data. What each library gained is asked as soon as the
        // libraries are known, all at once. The answers are read in the order they were asked
        // before, so a failure is said as it was.
        let home = std::thread::scope(|scope| -> Result<Home, MobileError> {
            let collections =
                scope.spawn(|| session.collections().is_ok_and(|found| !found.is_empty()));
            let watching = scope.spawn(|| session.continue_watching());
            let next = scope.spawn(|| session.next_episodes(HOME_ROW));
            let shelves = scope.spawn(|| {
                let libraries = media_libraries(session.libraries()?);
                let gained: Vec<_> = std::thread::scope(|inner| {
                    let asked: Vec<_> = libraries
                        .iter()
                        .map(|library| {
                            inner.spawn(move || {
                                session.latest(&ItemId(library.id.clone()), HOME_ROW)
                            })
                        })
                        .collect();
                    asked.into_iter().map(joined).collect()
                });
                Ok::<_, provider::ProviderError>((libraries, gained))
            });
            let continue_watching: Vec<Card> =
                joined(watching)?.iter().map(card_of_title).collect();
            let next_up = next_cards(&joined(next)?, &continue_watching);
            let (libraries, gained) = joined(shelves)?;
            let mut recently_added = Vec::new();
            for (library, latest) in libraries.iter().zip(gained) {
                let cards: Vec<Card> = latest?.iter().map(card_of_title).collect();
                if !cards.is_empty() {
                    recently_added.push(Shelf {
                        library: library.clone(),
                        cards,
                    });
                }
            }
            Ok(Home {
                continue_watching,
                next_up,
                recently_added,
                libraries,
                collections: joined(collections),
            })
        })?;
        self.keep_home(session, |kept| kept.home = Some(home.clone()));
        Ok(home)
    }

    /// The titles the top of the Home shows, five at most: the newest not watched, with a
    /// backdrop, as on the desktop.
    pub fn featured(&self) -> Result<Vec<Featured>, MobileError> {
        let session = self.signed_in()?;
        let titles: Vec<Featured> = session.featured(FEATURED)?.iter().map(featured).collect();
        self.keep_home(session.as_ref(), |kept| kept.featured = titles.clone());
        Ok(titles)
    }

    /// Continue watching, whole: what its See all opens.
    pub fn continue_watching(&self) -> Result<Vec<Card>, MobileError> {
        let titles = self.signed_in()?.continue_watching()?;
        Ok(titles.iter().map(card_of_title).collect())
    }

    /// Next up, whole, not only the Home's row: what its See all opens. Those in Continue
    /// watching are left out, as in the row.
    pub fn next_up(&self) -> Result<Vec<Card>, MobileError> {
        let session = self.signed_in()?;
        let watching: Vec<Card> = session
            .continue_watching()?
            .iter()
            .map(card_of_title)
            .collect();
        Ok(next_cards(&session.next_episodes(NEXT_UP_ALL)?, &watching))
    }

    /// `limit` posters of a library, in the order and under the filters asked, from `start`,
    /// or from the first title of the letter asked. Recently added's See all asks it by date
    /// added: a film by the day it was added, a series by its newest episode.
    pub fn library(
        &self,
        library: String,
        kind: LibraryKind,
        ask: LibraryAsk,
        start: u32,
        limit: u32,
    ) -> Result<Posters, MobileError> {
        self.posters(library, kind, &ask, start, limit)
    }

    /// The genres and decades a library's grid can be narrowed to.
    pub fn library_choices(&self, library: String) -> Result<LibraryChoices, MobileError> {
        let choices = self.signed_in()?.filter_choices(&ItemId(library))?;
        Ok(LibraryChoices {
            genres: choices.genres,
            decades: choices.decades,
        })
    }

    pub fn film(&self, id: String) -> Result<FilmPage, MobileError> {
        let detail = self.signed_in()?.film(&ItemId(id))?;
        let film = &detail.film;
        Ok(FilmPage {
            id: film.id.0.clone(),
            title: film.title.clone(),
            year: film.year,
            rating: film.community_rating,
            minutes: minutes(film.runtime),
            age_rating: detail.official_rating.clone(),
            genres: detail.genres.clone(),
            directors: directors(&detail.directors, &detail.director_people),
            overview: detail.overview.clone(),
            poster: picture(film.poster.as_ref()),
            backdrop: picture(film.backdrop.as_ref()),
            logo: picture(detail.logo.as_ref()),
            progress: progress(film),
            watched: film.watched,
            favourite: detail.favourite,
            versions: detail.versions.iter().map(version).collect(),
            cast: detail.cast.iter().map(person).collect(),
            downloadable: detail.downloadable,
            trailer: trailer(&detail.trailers),
            similar: detail.similar.iter().map(card_of_film).collect(),
        })
    }

    pub fn series(&self, id: String) -> Result<SeriesPage, MobileError> {
        let session = self.signed_in()?;
        let id = ItemId(id);
        let detail = session.series_detail(&id)?;
        let seasons = session.seasons(&id)?;
        let next = session.next_up(&id)?;
        // Every episode watched: Play again starts the series over, asked only then; a season
        // that cannot be listed leaves the button out, never the page.
        let again = match next {
            Some(_) => None,
            None => first_episode(session.as_ref(), &id, &seasons)
                .ok()
                .flatten(),
        };
        let series = &detail.series;
        Ok(SeriesPage {
            id: series.id.0.clone(),
            title: series.title.clone(),
            year: series.year,
            end_year: series.end_year,
            rating: series.community_rating,
            age_rating: detail.official_rating.clone(),
            genres: detail.genres.clone(),
            overview: detail.overview.clone(),
            poster: picture(series.poster.as_ref()),
            backdrop: picture(series.backdrop.as_ref()),
            logo: picture(detail.logo.as_ref()),
            cast: detail.cast.iter().map(person).collect(),
            favourite: detail.favourite,
            seasons: seasons
                .into_iter()
                .map(|season| SeasonRow {
                    id: season.id.0,
                    name: season.name,
                    unwatched: season.unwatched,
                    episodes: season.episodes,
                    number: season.number,
                })
                .collect(),
            next: next.as_ref().map(episode_row),
            again: again.as_ref().map(episode_row),
            trailer: trailer(&detail.trailers),
            similar: detail.similar.iter().map(card_of_series).collect(),
        })
    }

    /// The episodes of one season of a series, in order.
    pub fn episodes(&self, series: String, season: String) -> Result<Vec<EpisodeRow>, MobileError> {
        let episodes = self
            .signed_in()?
            .episodes(&ItemId(series), &ItemId(season))?;
        Ok(episodes.iter().map(episode_row).collect())
    }

    /// The films and series whose title holds `query`.
    pub fn search(&self, query: String) -> Result<Vec<Card>, MobileError> {
        let found = self.signed_in()?.search(&query, SEARCH_GROUP)?;
        let films = found.films.iter().map(card_of_film);
        let series = found.series.iter().map(card_of_series_hit);
        Ok(films.chain(series).collect())
    }

    /// The bytes of an image, `width` pixels wide at most (the server scales it down). The core
    /// asks it with the token in the `Authorization` header, as every request.
    pub fn image(&self, picture: Picture, width: u32) -> Result<Vec<u8>, MobileError> {
        let image = ImageRef {
            item: ItemId(picture.item),
            kind: match picture.kind {
                PictureKind::Primary => ImageKind::Primary,
                PictureKind::Backdrop => ImageKind::Backdrop,
                PictureKind::Logo => ImageKind::Logo,
            },
            tag: picture.tag,
        };
        Ok(self.signed_in()?.image(&image, width)?)
    }
}

/// How many titles the top of the Home turns through, as on the desktop.
const FEATURED: u32 = 5;

/// What the top of the Home shows of a title: the desktop's facts (`src/hero.rs`), apart.
fn featured(feature: &Feature) -> Featured {
    let mut facts: Vec<String> = Vec::new();
    facts.extend(feature.year.map(|year| year.to_string()));
    facts.extend(
        feature
            .community_rating
            .map(|rating| format!("★ {rating:.1}")),
    );
    facts.extend(feature.runtime.map(short_duration));
    facts.extend(feature.official_rating.clone());
    Featured {
        id: feature.id.0.clone(),
        opens: match feature.kind {
            FeatureKind::Film => Opens::Film,
            FeatureKind::Series => Opens::Series,
        },
        title: feature.title.clone(),
        logo: picture(feature.logo.as_ref()),
        backdrop: picture(feature.backdrop.as_ref()),
        facts,
        play: match feature.resume.filter(|resume| !resume.is_zero()) {
            Some(resume) => format!("Resume from {}", short_duration(resume)),
            None => "Play".to_string(),
        },
    }
}

/// `1h 50m`, `45m`, `2h`: the desktop's short duration.
fn short_duration(duration: Duration) -> String {
    let minutes = duration.as_secs() / 60;
    match (minutes / 60, minutes % 60) {
        (0, 0) => format!("{}s", duration.as_secs()),
        (0, minutes) => format!("{minutes}m"),
        (hours, 0) => format!("{hours}h"),
        (hours, minutes) => format!("{hours}h {minutes}m"),
    }
}

/// How many titles a row of the Home holds.
const HOME_ROW: u32 = 20;
/// How many next episodes See all of Next up shows at most: one per series in progress, so in
/// practice all of them.
const NEXT_UP_ALL: u32 = 200;

/// The next episode of each series in progress, those in `watching` (Continue watching) left
/// out.
fn next_cards(episodes: &[Episode], watching: &[Card]) -> Vec<Card> {
    episodes
        .iter()
        .filter(|episode| !watching.iter().any(|card| card.key == episode.item.id.0))
        .map(card_of_episode)
        .collect()
}

/// What a thread of the Home answered; its panic goes on up, as if it had run here.
fn joined<T>(asked: std::thread::ScopedJoinHandle<'_, T>) -> T {
    asked
        .join()
        .unwrap_or_else(|panic| std::panic::resume_unwind(panic))
}

/// The libraries of films and of series: the others are not browsed here.
fn media_libraries(libraries: Vec<provider::Library>) -> Vec<MediaLibrary> {
    libraries
        .into_iter()
        .filter_map(|library| {
            let kind = match library.kind {
                provider::LibraryKind::Films => LibraryKind::Films,
                provider::LibraryKind::Series => LibraryKind::Series,
                provider::LibraryKind::Other => return None,
            };
            Some(MediaLibrary {
                id: library.id.0,
                name: library.name,
                kind,
            })
        })
        .collect()
}
/// How many films, and how many series, the search shows at most.
const SEARCH_GROUP: u32 = 30;

pub(crate) fn picture(image: Option<&ImageRef>) -> Option<Picture> {
    image.map(|image| Picture {
        item: image.item.0.clone(),
        kind: match image.kind {
            ImageKind::Primary => PictureKind::Primary,
            ImageKind::Backdrop => PictureKind::Backdrop,
            ImageKind::Logo => PictureKind::Logo,
        },
        tag: image.tag.clone(),
    })
}

/// The trailer a page offers: the server's own first, as on the desktop (`src/trailer.rs`).
fn trailer(trailers: &Trailers) -> Option<Trailer> {
    if trailers.local {
        return Some(Trailer::Server);
    }
    trailers
        .remote
        .clone()
        .filter(|address| opens_outside(address))
        .map(|address| Trailer::Web { address })
}

/// The hosts of YouTube and Vimeo whose pages the phone's own apps open.
const OUTSIDE: [&str; 7] = [
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "youtu.be",
    "vimeo.com",
    "www.vimeo.com",
    "player.vimeo.com",
];

/// Whether the phone may open `address` outside the app: a page of YouTube or Vimeo, over https.
fn opens_outside(address: &str) -> bool {
    let Some(rest) = address
        .get(..8)
        .filter(|scheme| scheme.eq_ignore_ascii_case("https://"))
        .map(|_| &address[8..])
    else {
        return false;
    };
    if rest.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return false;
    }
    // A port or a user part (`youtube.com@elsewhere`) leaves the host unknown: not offered.
    let host = rest.split(['/', '?', '#']).next().unwrap_or_default();
    OUTSIDE.iter().any(|known| host.eq_ignore_ascii_case(known))
}

fn minutes(runtime: Option<Duration>) -> Option<u32> {
    runtime.map(|runtime| (runtime.as_secs() / 60) as u32)
}

/// How far into a film or an episode the viewer is, when they started it and did not finish: a
/// title watched before and started again has both its watched mark and its progress.
pub(crate) fn progress(film: &Film) -> Option<f32> {
    let (resume, runtime) = (film.resume?, film.runtime?);
    if runtime.is_zero() {
        return None;
    }
    Some((resume.as_secs_f32() / runtime.as_secs_f32()).clamp(0., 1.))
}

pub(crate) fn card_of_film(film: &Film) -> Card {
    Card {
        key: film.id.0.clone(),
        opens: Opens::Film,
        id: film.id.0.clone(),
        title: film.title.clone(),
        caption: film.year.map(|year| year.to_string()),
        poster: picture(film.poster.as_ref()),
        progress: progress(film),
        favourite: Some(film.favourite),
        watched: Some(film.watched),
        year: film.year,
        sort_title: sort_title(&film.title),
        wide: picture(film.backdrop.as_ref()),
        left: time_left(film),
        season: None,
    }
}

/// A series as a search or a person's page lists it.
pub(crate) fn card_of_series_hit(hit: &SeriesHit) -> Card {
    Card {
        key: hit.id.0.clone(),
        opens: Opens::Series,
        id: hit.id.0.clone(),
        title: hit.title.clone(),
        caption: hit.year.map(|year| year.to_string()),
        poster: picture(hit.poster.as_ref()),
        progress: None,
        favourite: hit.favourite,
        watched: hit.watched,
        year: hit.year,
        sort_title: sort_title(&hit.title),
        wide: None,
        left: None,
        season: None,
    }
}

pub(crate) fn card_of_series(series: &Series) -> Card {
    let years = match (series.year, series.end_year) {
        (Some(start), Some(end)) if end != start => Some(format!("{start}–{end}")),
        (Some(start), _) => Some(start.to_string()),
        _ => None,
    };
    Card {
        key: series.id.0.clone(),
        opens: Opens::Series,
        id: series.id.0.clone(),
        title: series.title.clone(),
        caption: series
            .season
            .as_ref()
            .map(|season| season.name.clone())
            .or(years),
        poster: picture(series.poster.as_ref()),
        progress: None,
        favourite: series.favourite,
        watched: series.watched,
        year: series.year,
        sort_title: sort_title(&series.title),
        wide: picture(series.backdrop.as_ref()),
        left: None,
        season: None,
    }
}

/// `S2 · E1 · Low Water`.
pub(crate) fn episode_caption(episode: &Episode) -> String {
    let mut parts = place(episode);
    parts.push(episode.item.title.clone());
    parts.join(" · ")
}

/// `S2`, `E1`: where an episode stands in its series, what the server says of it.
fn place(episode: &Episode) -> Vec<String> {
    let mut parts = Vec::new();
    parts.extend(episode.season_number.map(|n| format!("S{n}")));
    parts.extend(episode.number.map(|n| format!("E{n}")));
    parts
}

/// `1h 12m left`, `18m left`, `2h left`: what is left of a film or an episode started and not
/// finished, a minute begun counted whole, so that it never says `0m`.
pub(crate) fn time_left(film: &Film) -> Option<String> {
    progress(film)?;
    let left = film.runtime?.saturating_sub(film.resume?);
    let minutes = left.as_secs().div_ceil(60).max(1);
    Some(match (minutes / 60, minutes % 60) {
        (0, minutes) => format!("{minutes}m left"),
        (hours, 0) => format!("{hours}h left"),
        (hours, minutes) => format!("{hours}h {minutes}m left"),
    })
}

fn card_of_episode(episode: &Episode) -> Card {
    Card {
        key: episode.item.id.0.clone(),
        opens: Opens::Series,
        id: episode.series.0.clone(),
        title: episode.series_title.clone(),
        caption: Some(episode_caption(episode)),
        poster: picture(
            episode
                .series_poster
                .as_ref()
                .or(episode.item.poster.as_ref()),
        ),
        progress: progress(&episode.item),
        // The episode's own mark, not its series' (#327).
        favourite: Some(episode.item.favourite),
        watched: Some(episode.item.watched),
        year: None,
        sort_title: sort_title(&episode.series_title),
        wide: picture(
            episode
                .item
                .poster
                .as_ref()
                .or(episode.item.backdrop.as_ref()),
        ),
        left: time_left(&episode.item).map(|left| {
            let mut parts = place(episode);
            parts.push(left);
            parts.join(" · ")
        }),
        season: Some(episode.season.0.clone()),
    }
}

/// `title` as a library sorts it: without a leading `The`, `A` or `An`, as Jellyfin's own sort
/// names leave them out.
pub(crate) fn sort_title(title: &str) -> String {
    ["the ", "a ", "an "]
        .iter()
        .find_map(|article| {
            let start = title.get(..article.len())?;
            let rest = title[article.len()..].trim_start();
            (start.eq_ignore_ascii_case(article) && !rest.is_empty()).then(|| rest.to_owned())
        })
        .unwrap_or_else(|| title.to_owned())
}

pub(crate) fn card_of_title(title: &Title) -> Card {
    match title {
        Title::Film(film) => card_of_film(film),
        Title::Series(series) => card_of_series(series),
        Title::Episode(episode) => card_of_episode(episode),
    }
}

/// The series' first episode: of its first season numbered from 1, the specials (season 0, or a
/// season with no number) last, as the desktop's `series_page::next_to_play`; a season with no
/// episode on the server is passed over.
fn first_episode(
    session: &dyn MediaServer,
    series: &ItemId,
    seasons: &[provider::Season],
) -> Result<Option<Episode>, MobileError> {
    let (numbered, others): (Vec<_>, Vec<_>) = seasons
        .iter()
        .partition(|season| season.number.is_some_and(|n| n >= 1));
    for season in numbered.into_iter().chain(others) {
        if let Some(first) = session.episodes(series, &season.id)?.into_iter().next() {
            return Ok(Some(first));
        }
    }
    Ok(None)
}

fn episode_row(episode: &Episode) -> EpisodeRow {
    EpisodeRow {
        id: episode.item.id.0.clone(),
        season: episode.season.0.clone(),
        season_number: episode.season_number,
        number: episode.number,
        title: episode.item.title.clone(),
        overview: episode.overview.clone(),
        still: picture(episode.item.poster.as_ref()),
        minutes: minutes(episode.item.runtime),
        progress: progress(&episode.item),
        watched: episode.item.watched,
        favourite: episode.item.favourite,
        downloadable: episode.downloadable,
        versions: episode.versions.iter().map(version).collect(),
    }
}

fn person(member: &CastMember) -> Person {
    Person {
        id: member.id.0.clone(),
        name: member.name.clone(),
        role: member.role.clone(),
        photo: picture(member.photo.as_ref()),
    }
}

/// The directors named, each with their id when the server gave one.
fn directors(names: &[String], people: &[CastMember]) -> Vec<Director> {
    names
        .iter()
        .map(|name| Director {
            id: people
                .iter()
                .find(|person| person.name == *name && !person.id.0.is_empty())
                .map(|person| person.id.0.clone()),
            name: name.clone(),
        })
        .collect()
}

fn version(source: &MediaSource) -> Version {
    Version {
        id: source.id.0.clone(),
        name: labels::version(source),
        audio: labels::audio_parts(&source.audio),
        subtitles: labels::subtitle_parts(&source.subtitles),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_title_sorts_without_its_leading_article() {
        assert_eq!(sort_title("The Quiet Harbour"), "Quiet Harbour");
        assert_eq!(sort_title("A Quiet Place"), "Quiet Place");
        assert_eq!(sort_title("An Owl at Dusk"), "Owl at Dusk");
        assert_eq!(sort_title("the lowercase"), "lowercase");
        assert_eq!(
            sort_title("Theory"),
            "Theory",
            "a word that starts as one is kept"
        );
        assert_eq!(sort_title("Anchor"), "Anchor");
        assert_eq!(sort_title("The"), "The", "an article alone is the title");
        assert_eq!(sort_title("Amber Fields"), "Amber Fields");
    }

    #[test]
    fn a_trailer_of_youtube_or_vimeo_over_https_opens_outside() {
        for address in [
            "https://www.youtube.com/watch?v=aBcDeFgHiJk",
            "https://youtube.com/watch?v=aBcDeFgHiJk",
            "https://m.youtube.com/watch?v=aBcDeFgHiJk",
            "https://youtu.be/aBcDeFgHiJk",
            "HTTPS://WWW.YOUTUBE.COM/watch?v=aBcDeFgHiJk",
            "https://vimeo.com/123456",
            "https://www.vimeo.com/123456",
            "https://player.vimeo.com/video/123456",
        ] {
            assert!(opens_outside(address), "{address}");
        }
    }

    #[test]
    fn an_address_that_is_not_https_or_of_another_site_is_not_offered() {
        for address in [
            "http://www.youtube.com/watch?v=aBcDeFgHiJk",
            "intent://www.youtube.com/watch#Intent;end",
            "file:///sdcard/trailer.mp4",
            "https://video.example/watch?v=abc",
            "https://youtube.com.example/watch?v=abc",
            "https://notyoutube.com/watch?v=abc",
            "https://www.youtube.com@video.example/watch?v=abc",
            "https://www.youtube.com:8443/watch?v=abc",
            "https://www.youtube.com /watch?v=abc",
            "https://",
            "",
        ] {
            assert!(!opens_outside(address), "{address}");
        }
    }

    fn trailers(local: bool, remote: Option<&str>) -> Trailers {
        Trailers {
            local,
            remote: remote.map(str::to_string),
        }
    }

    #[test]
    fn the_servers_own_trailer_comes_first() {
        let youtube = Some("https://www.youtube.com/watch?v=aBcDeFgHiJk");
        assert_eq!(trailer(&trailers(true, youtube)), Some(Trailer::Server));
        assert_eq!(trailer(&trailers(true, None)), Some(Trailer::Server));
    }

    #[test]
    fn a_trailer_elsewhere_is_offered_by_its_address_when_it_may_open_outside() {
        assert_eq!(
            trailer(&trailers(false, Some("https://vimeo.com/123456"))),
            Some(Trailer::Web {
                address: "https://vimeo.com/123456".into()
            })
        );
        assert_eq!(
            trailer(&trailers(false, Some("http://vimeo.com/123456"))),
            None
        );
    }

    #[test]
    fn a_title_without_a_trailer_offers_none() {
        assert_eq!(trailer(&trailers(false, None)), None);
    }

    #[test]
    fn a_watched_film_started_again_keeps_its_progress() {
        let film = Film {
            id: ItemId("f1".into()),
            title: "Invented Film".into(),
            year: None,
            community_rating: None,
            runtime: Some(Duration::from_secs(7_200)),
            watched: true,
            resume: Some(Duration::from_secs(1_800)),
            favourite: false,
            poster: None,
            backdrop: None,
            last_played: None,
        };
        assert_eq!(progress(&film), Some(0.25));
    }

    #[test]
    fn a_watched_film_started_again_says_its_time_left() {
        let film = Film {
            id: ItemId("f1".into()),
            title: "Invented Film".into(),
            year: None,
            community_rating: None,
            runtime: Some(Duration::from_secs(7_200)),
            watched: true,
            resume: Some(Duration::from_secs(1_800)),
            favourite: false,
            poster: None,
            backdrop: None,
            last_played: None,
        };
        assert_eq!(time_left(&film).as_deref(), Some("1h 30m left"));
        assert_eq!(card_of_film(&film).left.as_deref(), Some("1h 30m left"));
    }

    #[test]
    fn the_time_left_is_said_as_the_page_says_it() {
        // The film's page says the same words (`timeLeft`, FilmModel.kt): its test has these four.
        let left = |seconds: u64| {
            let film = Film {
                id: ItemId("f1".into()),
                title: "Invented Film".into(),
                year: None,
                community_rating: None,
                runtime: Some(Duration::from_secs(12_000)),
                watched: false,
                resume: Some(Duration::from_secs(12_000 - seconds)),
                favourite: false,
                poster: None,
                backdrop: None,
                last_played: None,
            };
            time_left(&film)
        };
        assert_eq!(left(120 * 60).as_deref(), Some("2h left"));
        assert_eq!(left(90 * 60).as_deref(), Some("1h 30m left"));
        assert_eq!(left(40 * 60).as_deref(), Some("40m left"));
        assert_eq!(left(61).as_deref(), Some("2m left"));
    }
}
