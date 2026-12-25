//! What the phone's screens browse, against the core's fake Jellyfin server: records for the
//! screens, never the token, and images fetched by the core with the token in a header.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bobine_core::jellyfin::fake::{
    EPISODE, FILM, FILMS_LIBRARY, FakeServer, IMAGE, PASSWORD, REMOTE_TRAILER, SEASON, SERIES,
    SERIES_LIBRARY, TOKEN, USER,
};
use bobine_mobile::{
    Core, LibraryAsk, LibraryKind, LibrarySort, MobileError, Opens, Picture, PictureKind,
    TokenVault, Trailer,
};
use tempfile::TempDir;

#[derive(Default)]
struct MemoryVault(Mutex<HashMap<String, Vec<u8>>>);

impl TokenVault for MemoryVault {
    fn keep(&self, account: String, token: Vec<u8>) -> Result<(), MobileError> {
        self.0.lock().unwrap().insert(account, token);
        Ok(())
    }

    fn read(&self, account: String) -> Result<Option<Vec<u8>>, MobileError> {
        Ok(self.0.lock().unwrap().get(&account).cloned())
    }

    fn forget(&self, account: String) -> Result<(), MobileError> {
        self.0.lock().unwrap().remove(&account);
        Ok(())
    }
}

struct Phone {
    fake: FakeServer,
    _folder: TempDir,
    core: Arc<Core>,
}

/// A phone signed in to the fake server.
fn signed_in() -> Phone {
    let fake = FakeServer::start();
    let folder = tempfile::tempdir().unwrap();
    let core = Core::new(
        folder.path().to_string_lossy().into_owned(),
        "Invented Phone".into(),
        Arc::new(MemoryVault::default()),
    )
    .unwrap();
    core.sign_in(fake.url.clone(), USER.into(), PASSWORD.into())
        .unwrap();
    Phone {
        fake,
        _folder: folder,
        core,
    }
}

fn titles(cards: &[bobine_mobile::Card]) -> Vec<&str> {
    cards.iter().map(|card| card.title.as_str()).collect()
}

/// The whole library, by title: what a grid opens on.
fn by_title() -> LibraryAsk {
    sorted(LibrarySort::Title)
}

fn sorted(sort: LibrarySort) -> LibraryAsk {
    LibraryAsk {
        sort,
        unwatched: false,
        genre: None,
        decade: None,
        letter: None,
    }
}

#[test]
fn the_home_holds_continue_watching_next_up_and_what_each_library_gained() {
    let phone = signed_in();
    let home = phone.core.home().unwrap();

    assert_eq!(
        titles(&home.continue_watching),
        ["The Quiet Harbour", "Tidewater"]
    );
    let episode = &home.continue_watching[1];
    assert_eq!(episode.key, EPISODE, "an episode is keyed by its own id");
    assert_eq!(
        (episode.opens, episode.id.as_str()),
        (Opens::Series, SERIES),
        "an episode opens its series"
    );
    assert_eq!(episode.caption.as_deref(), Some("S2 · E1 · Low Water"));
    let started = home.continue_watching[0].progress.unwrap();
    assert!((0.17..0.19).contains(&started), "{started}");

    assert_eq!(
        titles(&home.next_up),
        ["Glass Orchard"],
        "an episode already in Continue watching is not repeated"
    );

    let libraries: Vec<(&str, LibraryKind)> = home
        .libraries
        .iter()
        .map(|library| (library.name.as_str(), library.kind))
        .collect();
    assert_eq!(
        libraries,
        [
            ("Films", LibraryKind::Films),
            ("Series", LibraryKind::Series)
        ]
    );
    let shelves: Vec<&str> = home
        .recently_added
        .iter()
        .map(|shelf| shelf.library.name.as_str())
        .collect();
    assert_eq!(shelves, ["Films", "Series"]);
    assert_eq!(home.recently_added[0].cards[0].title, "The Quiet Harbour");
    assert_eq!(
        home.recently_added[0].cards[0].caption.as_deref(),
        Some("1998")
    );
}

#[test]
fn the_homes_requests_go_together() {
    let phone = signed_in();
    let alone = phone.core.home().unwrap();

    // Each answer held a moment: requests sent one after the other never meet at the server.
    phone.fake.state.lock().unwrap().stall_answers = Duration::from_millis(300);
    let together = phone.core.home().unwrap();
    assert_eq!(together, alone, "the Home is not the same");
    let most = phone.fake.state.lock().unwrap().most_at_once;
    // Continue watching, Next up, the libraries and whether there are collections.
    assert!(most >= 4, "{most} of the Home's requests at once");
}

#[test]
fn the_titles_in_progress_come_first_with_their_wide_picture_and_the_time_left() {
    let phone = signed_in();
    let home = phone.core.home().unwrap();

    let film = &home.continue_watching[0];
    assert_eq!(
        film.wide,
        Some(Picture {
            item: FILM.into(),
            kind: PictureKind::Backdrop,
            tag: "backdrop-qh".into()
        }),
        "a film shows its backdrop"
    );
    // 1h 50m long, stopped at 20m.
    assert_eq!(film.left.as_deref(), Some("1h 30m left"));

    let episode = &home.continue_watching[1];
    assert_eq!(
        episode.wide,
        Some(Picture {
            item: EPISODE.into(),
            kind: PictureKind::Primary,
            tag: "still-lw".into()
        }),
        "an episode shows its own still, not its series' poster"
    );
    // 52m long, stopped at 12m.
    assert_eq!(episode.left.as_deref(), Some("S2 · E1 · 40m left"));

    let unstarted = &home.recently_added[0].cards[1];
    assert_eq!(
        unstarted.left, None,
        "a title never started has nothing left to say"
    );
}

#[test]
fn the_home_shows_a_featured_title_with_its_facts_and_play() {
    let phone = signed_in();
    let featured = phone.core.featured().unwrap();

    let titles: Vec<&str> = featured.iter().map(|title| title.title.as_str()).collect();
    assert_eq!(titles, ["The Quiet Harbour", "Tidewater", "Copper Sky"]);
    let asked = phone.fake.last("GET", "/Items");
    assert_eq!(asked.param("Limit"), Some("5"), "five titles at most");

    let film = &featured[0];
    assert_eq!((film.opens, film.id.as_str()), (Opens::Film, FILM));
    assert_eq!(film.facts, ["1998", "★ 7.4", "1h 50m", "PG-13"]);
    assert_eq!(film.play, "Resume from 20m", "a film started resumes");
    assert_eq!(
        film.logo
            .as_ref()
            .map(|logo| (logo.kind, logo.tag.as_str())),
        Some((PictureKind::Logo, "logo-qh"))
    );
    assert_eq!(
        film.backdrop
            .as_ref()
            .map(|backdrop| (backdrop.kind, backdrop.tag.as_str())),
        Some((PictureKind::Backdrop, "backdrop-qh"))
    );

    let series = &featured[1];
    assert_eq!((series.opens, series.id.as_str()), (Opens::Series, SERIES));
    assert_eq!(
        series.facts,
        ["2021", "★ 8.4", "TV-MA"],
        "a series has no runtime"
    );
    assert_eq!(series.play, "Play");
    assert_eq!(
        series.logo, None,
        "the title is written where there is no logo"
    );

    assert_eq!(
        featured[2].facts,
        ["1987", "1h 43m"],
        "what is unknown is left out"
    );
    assert_eq!(featured[2].play, "Play", "a film not started plays");
}

#[test]
fn a_library_gives_its_posters_a_page_at_a_time_by_title() {
    let phone = signed_in();
    let page = phone
        .core
        .library(FILMS_LIBRARY.into(), LibraryKind::Films, by_title(), 0, 3)
        .unwrap();
    assert_eq!(page.total, 5);
    assert_eq!(
        titles(&page.cards),
        ["Amber Fields", "Copper Sky", "Lanterns"]
    );
    let rest = phone
        .core
        .library(FILMS_LIBRARY.into(), LibraryKind::Films, by_title(), 3, 3)
        .unwrap();
    assert_eq!(titles(&rest.cards), ["Northbound", "The Quiet Harbour"]);
    assert_eq!(rest.cards[0].poster, None, "Northbound has no poster");

    let series = phone
        .core
        .library(
            SERIES_LIBRARY.into(),
            LibraryKind::Series,
            by_title(),
            0,
            10,
        )
        .unwrap();
    assert_eq!(
        titles(&series.cards),
        ["Bramble Line", "Glass Orchard", "Tidewater"]
    );
    assert!(series.cards.iter().all(|card| card.opens == Opens::Series));
    assert_eq!(series.cards[2].caption.as_deref(), Some("2021–2024"));
}

#[test]
fn a_film_and_a_series_page_carry_their_logo_when_the_server_has_one() {
    let phone = signed_in();
    let logo = |logo: Option<&Picture>| logo.map(|logo| (logo.kind, logo.tag.clone()));
    let film = phone.core.film(FILM.into()).unwrap();
    assert_eq!(
        logo(film.logo.as_ref()),
        Some((PictureKind::Logo, "logo-qh".to_string())),
        "the film's page has no logo"
    );
    let series = phone.core.series(SERIES.into()).unwrap();
    assert_eq!(
        logo(series.logo.as_ref()),
        Some((PictureKind::Logo, "logo-tw".to_string())),
        "the series' page has no logo"
    );
}

#[test]
fn a_film_page_holds_its_versions_tracks_and_cast() {
    let phone = signed_in();
    let film = phone.core.film(FILM.into()).unwrap();
    assert_eq!(film.title, "The Quiet Harbour");
    assert_eq!(film.year, Some(1998));
    assert_eq!(film.age_rating.as_deref(), Some("PG-13"));
    assert_eq!(film.directors[0].name, "Ines Varga");
    assert!(film.backdrop.is_some());

    let versions: Vec<&str> = film.versions.iter().map(|v| v.name.as_str()).collect();
    assert_eq!(versions, ["4K HDR10", "1080p"]);
    let said = |tracks: &[bobine_mobile::TrackLabel]| -> Vec<(String, String)> {
        tracks
            .iter()
            .map(|track| (track.language.clone(), track.format.clone()))
            .collect()
    };
    let pair = |language: &str, format: &str| (language.to_string(), format.to_string());
    assert_eq!(
        said(&film.versions[0].audio),
        [
            pair("English", "TrueHD 7.1 · English Atmos"),
            pair("French", "AC-3 5.1")
        ]
    );
    assert_eq!(
        said(&film.versions[0].subtitles),
        [
            pair("English", "SRT"),
            pair("French", "PGS · forced"),
            pair("Spanish", "SRT · external file"),
            pair("German", "ASS · forced · external file"),
        ]
    );
    let cast: Vec<(&str, Option<&str>)> = film
        .cast
        .iter()
        .map(|person| (person.name.as_str(), person.role.as_deref()))
        .collect();
    assert_eq!(cast, [("Tomas Brell", Some("Keeper")), ("Lena Sato", None)]);
}

#[test]
fn a_series_page_holds_its_seasons_and_the_episode_to_watch_next() {
    let phone = signed_in();
    let series = phone.core.series(SERIES.into()).unwrap();
    assert_eq!(series.title, "Tidewater");
    let seasons: Vec<&str> = series.seasons.iter().map(|s| s.name.as_str()).collect();
    assert_eq!(seasons, ["Season 1", "Season 2"]);
    let counts: Vec<Option<u32>> = series.seasons.iter().map(|s| s.episodes).collect();
    assert_eq!(counts, [Some(10), Some(7)]);
    let numbers: Vec<Option<u32>> = series.seasons.iter().map(|s| s.number).collect();
    assert_eq!(numbers, [Some(1), Some(2)], "the seasons' numbers are lost");
    let next = series.next.expect("no next episode");
    assert_eq!((next.id.as_str(), next.season.as_str()), (EPISODE, SEASON));
    assert_eq!(next.title, "Low Water");

    let episodes = phone.core.episodes(SERIES.into(), SEASON.into()).unwrap();
    let listed: Vec<(Option<u32>, &str)> = episodes
        .iter()
        .map(|episode| (episode.number, episode.title.as_str()))
        .collect();
    assert_eq!(listed, [(Some(1), "Low Water"), (Some(2), "Bell Tower")]);
    assert_eq!(episodes[0].minutes, Some(52));
    assert!(episodes[0].progress.is_some(), "Low Water was started");
}

#[test]
fn a_film_and_a_series_page_hold_the_titles_the_server_suggests() {
    let phone = signed_in();
    let film = phone.core.film(FILM.into()).unwrap();
    assert_eq!(
        titles(&film.similar),
        ["Copper Sky", "Lanterns"],
        "the film's page holds not the server's similar films"
    );
    assert!(film.similar.iter().all(|card| card.opens == Opens::Film));
    assert_eq!(film.similar[0].caption.as_deref(), Some("1987"));
    assert_eq!(film.similar[0].favourite, Some(false));

    let series = phone.core.series(SERIES.into()).unwrap();
    assert_eq!(
        titles(&series.similar),
        ["Bramble Line"],
        "the series' page holds not the server's similar series"
    );
    assert_eq!(series.similar[0].opens, Opens::Series);
}

#[test]
fn an_episodes_card_and_row_say_the_episodes_own_mark() {
    let phone = signed_in();
    let marks = |phone: &Phone| {
        let home = phone.core.home().unwrap();
        let card = home
            .continue_watching
            .iter()
            .find(|card| card.key == EPISODE)
            .expect("the episode in progress")
            .favourite;
        let row = phone
            .core
            .episodes(SERIES.into(), SEASON.into())
            .unwrap()
            .into_iter()
            .find(|row| row.id == EPISODE)
            .unwrap()
            .favourite;
        (card, row)
    };
    phone.fake.state.lock().unwrap().favourites = vec![SERIES.into()];
    assert_eq!(marks(&phone), (Some(false), false), "not its series' mark");
    phone.fake.state.lock().unwrap().favourites = vec![EPISODE.into()];
    assert_eq!(marks(&phone), (Some(true), true));
}

#[test]
fn a_series_all_watched_offers_its_first_episode_again() {
    let phone = signed_in();
    let started = phone.core.series(SERIES.into()).unwrap();
    assert!(started.next.is_some());
    assert_eq!(
        started.again, None,
        "an episode to watch: nothing to play again"
    );

    phone.fake.state.lock().unwrap().all_watched = true;
    let watched = phone.core.series(SERIES.into()).unwrap();
    assert_eq!(watched.next, None);
    // The fake's Season 1 has no episode: the first season that has one.
    let again = watched.again.expect("nothing to play again");
    assert_eq!(
        (again.id.as_str(), again.season_number, again.number),
        (EPISODE, Some(2), Some(1))
    );

    // A season the server cannot list leaves Play again out, never the page.
    phone
        .fake
        .state
        .lock()
        .unwrap()
        .broken
        .push((format!("/Shows/{SERIES}/Episodes"), 500));
    let unlisted = phone
        .core
        .series(SERIES.into())
        .expect("the page failed for its Play again");
    assert_eq!(unlisted.again, None);
}

#[test]
fn search_finds_films_and_series_by_their_title() {
    let phone = signed_in();
    let found = phone.core.search("harbour".into()).unwrap();
    assert_eq!(
        titles(&found),
        [
            "The Quiet Harbour",
            "Harbour Lights",
            "Quiet Harbour Chronicles"
        ]
    );
    assert_eq!(found[0].opens, Opens::Film);
    assert_eq!(found[1].opens, Opens::Series);
}

#[test]
fn an_image_comes_with_the_token_in_a_header_never_in_its_address() {
    let phone = signed_in();
    let picture = Picture {
        item: FILM.into(),
        kind: PictureKind::Primary,
        tag: "poster-qh".into(),
    };
    assert_eq!(phone.core.image(picture, 300).unwrap(), IMAGE);
    let seen = phone.fake.state.lock().unwrap().seen.clone();
    let asked = seen
        .iter()
        .find(|request| request.path.contains("/Images/"))
        .expect("no image was asked");
    assert!(
        asked
            .authorization
            .as_deref()
            .is_some_and(|a| a.contains(TOKEN)),
        "the image was asked without the token"
    );
    let address = format!("{} {:?}", asked.path, asked.query);
    assert!(!address.contains(TOKEN), "the token is in the address");
    assert!(!address.to_lowercase().contains("api_key"), "{address}");
    assert!(!address.to_lowercase().contains("apikey"), "{address}");
}

#[test]
fn no_record_carries_the_token() {
    let phone = signed_in();
    let shown = format!(
        "{:?} {:?} {:?} {:?} {:?}",
        phone.core.home(),
        phone
            .core
            .library(FILMS_LIBRARY.into(), LibraryKind::Films, by_title(), 0, 50),
        phone.core.film(FILM.into()),
        phone.core.series(SERIES.into()),
        phone.core.search("harbour".into()),
    );
    assert!(shown.contains("The Quiet Harbour"), "{shown}");
    assert!(!shown.contains(TOKEN), "a record carries the token");
}

#[test]
fn browsing_without_a_session_says_to_sign_in() {
    let fake = FakeServer::start();
    let folder = tempfile::tempdir().unwrap();
    let core = Core::new(
        folder.path().to_string_lossy().into_owned(),
        "Invented Phone".into(),
        Arc::new(MemoryVault::default()),
    )
    .unwrap();
    assert!(matches!(core.home(), Err(MobileError::SignedOut { .. })));
    drop(fake);
}

#[test]
fn a_token_the_server_revoked_signs_out_of_the_home() {
    let phone = signed_in();
    phone.fake.state.lock().unwrap().revoked = true;
    assert!(
        matches!(phone.core.home(), Err(MobileError::SignedOut { .. })),
        "a revoked token still browses"
    );
}

#[test]
fn recently_added_opens_by_date_added() {
    let phone = signed_in();
    let films = phone
        .core
        .library(
            FILMS_LIBRARY.into(),
            LibraryKind::Films,
            sorted(LibrarySort::Added),
            0,
            10,
        )
        .unwrap();
    assert_eq!(films.total, 5);
    assert_eq!(
        titles(&films.cards),
        [
            "Lanterns",
            "Amber Fields",
            "The Quiet Harbour",
            "Copper Sky",
            "Northbound"
        ],
        "the film added last comes first"
    );

    phone
        .core
        .library(
            SERIES_LIBRARY.into(),
            LibraryKind::Series,
            sorted(LibrarySort::Added),
            0,
            10,
        )
        .unwrap();
    let asked = phone.fake.last("GET", "/Items");
    assert_eq!(
        (asked.param("SortBy"), asked.param("SortOrder")),
        (
            Some("DateLastContentAdded,SortName"),
            Some("Descending,Ascending")
        ),
        "a series comes by its newest episode, as on the desktop"
    );
}

#[test]
fn see_all_of_next_up_asks_every_next_episode() {
    let phone = signed_in();
    let cards = phone.core.next_up().unwrap();
    assert_eq!(
        titles(&cards),
        ["Glass Orchard"],
        "an episode already in Continue watching is not repeated"
    );
    let limit: u32 = phone
        .fake
        .last("GET", "/Shows/NextUp")
        .param("Limit")
        .unwrap()
        .parse()
        .unwrap();
    assert!(
        limit > 20,
        "See all asks no more than the Home's row: {limit}"
    );
}

#[test]
fn see_all_of_continue_watching_is_the_whole_row() {
    let phone = signed_in();
    let cards = phone.core.continue_watching().unwrap();
    assert_eq!(titles(&cards), ["The Quiet Harbour", "Tidewater"]);
}

fn films(phone: &Phone, ask: LibraryAsk, start: u32, limit: u32) -> bobine_mobile::Posters {
    phone
        .core
        .library(FILMS_LIBRARY.into(), LibraryKind::Films, ask, start, limit)
        .unwrap()
}

#[test]
fn sorting_by_rating_asks_the_server_the_best_rated_first() {
    let phone = signed_in();
    let page = films(&phone, sorted(LibrarySort::Rating), 0, 10);
    assert_eq!(
        titles(&page.cards),
        [
            "Copper Sky",
            "The Quiet Harbour",
            "Amber Fields",
            "Lanterns",
            "Northbound"
        ],
        "a film with no rating comes last"
    );
    let asked = phone.fake.last("GET", "/Items");
    assert_eq!(asked.param("SortBy"), Some("CommunityRating,SortName"));
    assert_eq!(
        asked
            .param("SortOrder")
            .map(|o| o.split(',').next().unwrap()),
        Some("Descending")
    );
}

#[test]
fn each_sort_goes_the_desktop_s_way() {
    let phone = signed_in();
    let first = |sort| films(&phone, sorted(sort), 0, 1).cards[0].title.clone();
    assert_eq!(first(LibrarySort::Added), "Lanterns", "the newest first");
    assert_eq!(
        first(LibrarySort::Year),
        "Northbound",
        "the latest year first"
    );
    assert_eq!(first(LibrarySort::Title), "Amber Fields", "from A");
}

#[test]
fn a_genre_and_a_decade_narrow_the_whole_library() {
    let phone = signed_in();
    let nineties_drama = LibraryAsk {
        genre: Some("Drama".into()),
        decade: Some(1990),
        ..by_title()
    };
    let page = films(&phone, nineties_drama, 0, 2);
    assert_eq!(titles(&page.cards), ["The Quiet Harbour"]);
    assert_eq!(page.total, 1, "the count is the filtered library's");
    let asked = phone.fake.last("GET", "/Items");
    assert_eq!(asked.param("Genres"), Some("Drama"));
    assert!(
        asked.param("Years").unwrap().starts_with("1990,1991"),
        "{:?}",
        asked.param("Years")
    );

    let drama = films(
        &phone,
        LibraryAsk {
            genre: Some("Drama".into()),
            ..by_title()
        },
        0,
        2,
    );
    assert_eq!(drama.total, 3, "the server counts past the page asked");
}

#[test]
fn unwatched_only_leaves_out_what_was_watched() {
    let phone = signed_in();
    let page = films(
        &phone,
        LibraryAsk {
            unwatched: true,
            ..by_title()
        },
        0,
        10,
    );
    assert_eq!(
        titles(&page.cards),
        ["Copper Sky", "Lanterns", "Northbound", "The Quiet Harbour"],
        "Amber Fields was watched"
    );
    assert_eq!(page.total, 4);
}

#[test]
fn clearing_the_filters_shows_the_library_again() {
    let phone = signed_in();
    films(
        &phone,
        LibraryAsk {
            unwatched: true,
            genre: Some("Thriller".into()),
            ..by_title()
        },
        0,
        10,
    );
    let all = films(&phone, by_title(), 0, 10);
    assert_eq!(all.total, 5);
    let asked = phone.fake.last("GET", "/Items");
    assert_eq!(
        (
            asked.param("Genres"),
            asked.param("Years"),
            asked.param("IsPlayed")
        ),
        (None, None, None),
        "a filter cleared is still asked"
    );
}

#[test]
fn a_letter_jumps_to_its_first_title_even_on_a_page_not_loaded_yet() {
    let phone = signed_in();
    let jump = |letter: &str| {
        films(
            &phone,
            LibraryAsk {
                letter: Some(letter.into()),
                ..by_title()
            },
            0,
            2,
        )
    };
    let n = jump("N");
    assert_eq!(
        n.start, 3,
        "Amber Fields, Copper Sky and Lanterns come before"
    );
    assert_eq!(titles(&n.cards), ["Northbound", "The Quiet Harbour"]);
    assert_eq!(n.total, 5, "the count is the library's, not the page's");
    assert_eq!(jump("n").start, 3, "a letter in lowercase is the same");
    let hash = jump("#");
    assert_eq!((hash.start, titles(&hash.cards)[0]), (0, "Amber Fields"));
    assert_eq!(jump("Z").cards, [], "past the last title: nothing");
}

#[test]
fn a_page_says_where_it_starts() {
    let phone = signed_in();
    assert_eq!(films(&phone, by_title(), 3, 2).start, 3);
}

#[test]
fn a_letter_is_found_under_the_filters_of_the_grid() {
    let phone = signed_in();
    let unwatched_from_n = LibraryAsk {
        unwatched: true,
        letter: Some("N".into()),
        ..by_title()
    };
    let page = films(&phone, unwatched_from_n, 0, 2);
    assert_eq!(page.start, 2, "Amber Fields, watched, is not counted");
    assert_eq!(titles(&page.cards), ["Northbound", "The Quiet Harbour"]);
}

#[test]
fn a_library_offers_its_genres_and_decades() {
    let phone = signed_in();
    let choices = phone.core.library_choices(FILMS_LIBRARY.into()).unwrap();
    assert_eq!(choices.genres, ["Drama", "Mystery", "Thriller"]);
    assert_eq!(choices.decades, [2020, 2010, 2000, 1990, 1980]);
}

#[test]
fn a_trailer_on_the_server_is_offered_before_one_elsewhere() {
    let phone = signed_in();
    {
        let mut state = phone.fake.state.lock().unwrap();
        state.local_trailer = true;
        state.remote_trailers = vec![REMOTE_TRAILER.into()];
    }
    assert_eq!(
        phone.core.film(FILM.into()).unwrap().trailer,
        Some(Trailer::Server)
    );
    assert_eq!(
        phone.core.series(SERIES.into()).unwrap().trailer,
        Some(Trailer::Server)
    );
}

#[test]
fn a_trailer_elsewhere_is_offered_by_its_address() {
    let phone = signed_in();
    phone.fake.state.lock().unwrap().remote_trailers = vec![REMOTE_TRAILER.into()];
    let web = Some(Trailer::Web {
        address: REMOTE_TRAILER.into(),
    });
    assert_eq!(phone.core.film(FILM.into()).unwrap().trailer, web);
    assert_eq!(phone.core.series(SERIES.into()).unwrap().trailer, web);
}

#[test]
fn a_trailer_not_over_https_or_of_another_site_is_not_offered() {
    let phone = signed_in();
    for address in [
        "http://www.youtube.com/watch?v=aBcDeFgHiJk",
        "https://video.example/watch?v=abc",
    ] {
        phone.fake.state.lock().unwrap().remote_trailers = vec![address.into()];
        assert_eq!(
            phone.core.film(FILM.into()).unwrap().trailer,
            None,
            "{address}"
        );
    }
}

#[test]
fn a_title_without_a_trailer_offers_none() {
    let phone = signed_in();
    assert_eq!(phone.core.film(FILM.into()).unwrap().trailer, None);
    assert_eq!(phone.core.series(SERIES.into()).unwrap().trailer, None);
}
