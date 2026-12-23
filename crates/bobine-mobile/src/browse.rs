//! What the app's screens browse (#194): the Home's rows, a library's posters, a film's and a
//! series' pages, the search. Every call answers records made for the screens: ids, titles,
//! years, progress and the images' keys ([`Picture`]), never the token nor an address that
//! carries it. An image's bytes are fetched by the core itself ([`Core::image`]), the token in
//! the `Authorization` header: the app never builds an image address.

use std::sync::Arc;
use std::time::Duration;

use bobine_core::provider::{
    self, CastMember, Episode, Film, FilmQuery, FilmSort, Filters, ImageKind, ImageRef, ItemId,
    MediaServer, MediaSource, Series, Title, Trailers,
};

use crate::{Core, MobileError, labels};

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
    /// The item ([`Card::key`]) is in the user's list: unknown for an episode, and for a series
    /// handed through one of its seasons, whose list says nothing of it.
    pub favourite: Option<bool>,
    /// The item ([`Card::key`]) is watched, a series every episode of it: unknown as above.
    pub watched: Option<bool>,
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
    pub directors: Vec<String>,
    pub overview: Option<String>,
    pub poster: Option<Picture>,
    pub backdrop: Option<Picture>,
    pub progress: Option<f32>,
    pub watched: bool,
    /// In the user's list.
    pub favourite: bool,
    pub versions: Vec<Version>,
    pub cast: Vec<Person>,
    /// The server lets the user download it: its page shows Download (#149).
    pub downloadable: bool,
    pub trailer: Option<Trailer>,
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
    pub cast: Vec<Person>,
    /// In the user's list.
    pub favourite: bool,
    pub seasons: Vec<SeasonRow>,
    /// The episode the user would watch next; none when every one is watched.
    pub next: Option<EpisodeRow>,
    pub trailer: Option<Trailer>,
}

impl Core {
    pub(crate) fn signed_in(&self) -> Result<Arc<dyn MediaServer>, MobileError> {
        self.session().ok_or_else(|| MobileError::SignedOut {
            why: "no one is signed in".into(),
        })
    }

    /// One page of a library's films or series, in the order given.
    fn posters(
        &self,
        library: String,
        kind: LibraryKind,
        (sort, descending): (FilmSort, bool),
        start: u32,
        limit: u32,
    ) -> Result<Posters, MobileError> {
        let session = self.signed_in()?;
        let query = FilmQuery {
            sort,
            descending,
            filters: Filters::default(),
            before: None,
            start,
            limit,
        };
        let library = ItemId(library);
        Ok(match kind {
            LibraryKind::Films => {
                let page = session.films(&library, &query)?;
                Posters {
                    cards: page.items.iter().map(card_of_film).collect(),
                    total: page.total,
                }
            }
            LibraryKind::Series => {
                let page = session.series(&library, &query)?;
                Posters {
                    cards: page.items.iter().map(card_of_series).collect(),
                    total: page.total,
                }
            }
        })
    }
}

#[uniffi::export]
impl Core {
    /// The Home: Continue watching, Next up, what each library gained, and the libraries.
    pub fn home(&self) -> Result<Home, MobileError> {
        let session = self.signed_in()?;
        let continue_watching: Vec<Card> = session
            .continue_watching()?
            .iter()
            .map(card_of_title)
            .collect();
        let next_up = next_cards(session.as_ref(), &continue_watching, HOME_ROW)?;
        let libraries: Vec<MediaLibrary> = session
            .libraries()?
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
            .collect();
        let mut recently_added = Vec::new();
        for library in &libraries {
            let cards: Vec<Card> = session
                .latest(&ItemId(library.id.clone()), HOME_ROW)?
                .iter()
                .map(card_of_title)
                .collect();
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
        })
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
        Ok(next_cards(session.as_ref(), &watching, NEXT_UP_ALL)?)
    }

    /// `limit` posters of a library from `start`, by title.
    pub fn library(
        &self,
        library: String,
        kind: LibraryKind,
        start: u32,
        limit: u32,
    ) -> Result<Posters, MobileError> {
        self.posters(library, kind, (FilmSort::Title, false), start, limit)
    }

    /// `limit` posters of a library from `start`, the newest first: what Recently added's See
    /// all opens. A film by the day it was added, a series by its newest episode, as the
    /// desktop's Home sorts them.
    pub fn recently_added(
        &self,
        library: String,
        kind: LibraryKind,
        start: u32,
        limit: u32,
    ) -> Result<Posters, MobileError> {
        let sort = match kind {
            LibraryKind::Films => FilmSort::DateAdded,
            LibraryKind::Series => FilmSort::LastAdded,
        };
        self.posters(library, kind, (sort, true), start, limit)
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
            directors: detail.directors.clone(),
            overview: detail.overview.clone(),
            poster: picture(film.poster.as_ref()),
            backdrop: picture(film.backdrop.as_ref()),
            progress: progress(film),
            watched: film.watched,
            favourite: detail.favourite,
            versions: detail.versions.iter().map(version).collect(),
            cast: detail.cast.iter().map(person).collect(),
            downloadable: detail.downloadable,
            trailer: trailer(&detail.trailers),
        })
    }

    pub fn series(&self, id: String) -> Result<SeriesPage, MobileError> {
        let session = self.signed_in()?;
        let id = ItemId(id);
        let detail = session.series_detail(&id)?;
        let seasons = session.seasons(&id)?;
        let next = session.next_up(&id)?;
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
            cast: detail.cast.iter().map(person).collect(),
            favourite: detail.favourite,
            seasons: seasons
                .into_iter()
                .map(|season| SeasonRow {
                    id: season.id.0,
                    name: season.name,
                    unwatched: season.unwatched,
                })
                .collect(),
            next: next.as_ref().map(episode_row),
            trailer: trailer(&detail.trailers),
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
        let series = found.series.iter().map(|hit| Card {
            key: hit.id.0.clone(),
            opens: Opens::Series,
            id: hit.id.0.clone(),
            title: hit.title.clone(),
            caption: hit.year.map(|year| year.to_string()),
            poster: picture(hit.poster.as_ref()),
            progress: None,
            favourite: hit.favourite,
            watched: hit.watched,
        });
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

/// How many titles a row of the Home holds.
const HOME_ROW: u32 = 20;
/// How many next episodes See all of Next up shows at most: one per series in progress, so in
/// practice all of them.
const NEXT_UP_ALL: u32 = 200;

/// The next episode of each series in progress, `limit` of them at most, those in `watching`
/// (Continue watching) left out.
fn next_cards(
    session: &dyn MediaServer,
    watching: &[Card],
    limit: u32,
) -> Result<Vec<Card>, provider::ProviderError> {
    Ok(session
        .next_episodes(limit)?
        .iter()
        .filter(|episode| !watching.iter().any(|card| card.key == episode.item.id.0))
        .map(card_of_episode)
        .collect())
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

/// How far into a film or an episode the viewer is, when they started it and did not finish.
fn progress(film: &Film) -> Option<f32> {
    let (resume, runtime) = (film.resume?, film.runtime?);
    if film.watched || runtime.is_zero() {
        return None;
    }
    Some((resume.as_secs_f32() / runtime.as_secs_f32()).clamp(0., 1.))
}

fn card_of_film(film: &Film) -> Card {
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
    }
}

fn card_of_series(series: &Series) -> Card {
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
    }
}

/// `S2 · E1 · Low Water`.
fn episode_caption(episode: &Episode) -> String {
    let mut parts = Vec::new();
    parts.extend(episode.season_number.map(|n| format!("S{n}")));
    parts.extend(episode.number.map(|n| format!("E{n}")));
    parts.push(episode.item.title.clone());
    parts.join(" · ")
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
        // The series' list is not the episode's: the episode's card does not say it.
        favourite: None,
        watched: Some(episode.item.watched),
    }
}

fn card_of_title(title: &Title) -> Card {
    match title {
        Title::Film(film) => card_of_film(film),
        Title::Series(series) => card_of_series(series),
        Title::Episode(episode) => card_of_episode(episode),
    }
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

fn version(source: &MediaSource) -> Version {
    Version {
        id: source.id.0.clone(),
        name: labels::version(source),
        audio: source.audio.iter().map(labels::audio).collect(),
        subtitles: source.subtitles.iter().map(labels::subtitle).collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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
}
