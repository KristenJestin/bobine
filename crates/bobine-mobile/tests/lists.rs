//! My list and the playlists (#237), against the core's fake Jellyfin server: the favourites the
//! last added first, the playlists and their titles in order, a title put in or taken out, and
//! what a refusal says.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{
    EPISODE, FILM, FakeServer, NEW_PLAYLIST, PASSWORD, PLAYLIST, SEASON, SERIES, SERIES_EPISODES,
    USER,
};
use bobine_mobile::{Core, MobileError, Opens, TokenVault};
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

/// The film of the playlist that holds titles, not watched, with no poster.
const NORTHBOUND: &str = "f0000000000000000000000000000003";
/// The episode after `EPISODE`, in the favourites.
const BELL_TOWER: &str = "e0000000000000000000000000000022";
/// The places of the playlist's titles: Northbound, Low Water, The Quiet Harbour.
const ENTRIES: [&str; 3] = [
    "a1000000000000000000000000000001",
    "a1000000000000000000000000000002",
    "a1000000000000000000000000000003",
];

#[test]
fn my_list_shows_the_favourites_the_last_added_first() {
    let phone = signed_in();
    let my_list = phone.core.my_list().unwrap();
    let titles: Vec<&str> = my_list.iter().map(|card| card.title.as_str()).collect();
    assert_eq!(
        titles,
        [
            "Harbour Lights",
            "Return to the Harbour",
            "Tidewater",
            "Tidewater"
        ],
        "films, series and episodes together, in the server's order"
    );
    assert_eq!(my_list[2].opens, Opens::Series);
    assert_eq!(my_list[0].favourite, Some(true));
    let asked = phone
        .fake
        .seen()
        .into_iter()
        .find(|seen| seen.param("filters") == Some("IsFavorite"))
        .expect("the favourites were asked");
    assert_eq!(
        asked.param("includeItemTypes"),
        Some("Movie,Series,Episode")
    );
    assert_eq!(
        asked.param("sortBy"),
        Some("DateCreated,SortName"),
        "Jellyfin dates no favourite: the last added to the server first"
    );
    assert_eq!(asked.param("sortOrder"), Some("Descending,Ascending"));
}

#[test]
fn an_episode_in_the_favourites_is_shown_by_its_series_and_opens_its_season() {
    let phone = signed_in();
    let my_list = phone.core.my_list().unwrap();
    let bell = my_list
        .iter()
        .find(|card| card.key == BELL_TOWER)
        .expect("the episode is not among the Favorites");
    assert_eq!(
        (bell.opens, bell.id.as_str()),
        (Opens::Series, SERIES),
        "it opens its series"
    );
    assert_eq!(bell.title, "Tidewater", "its series' name");
    assert_eq!(bell.caption.as_deref(), Some("S2 · E2 · Bell Tower"));
    assert_eq!(
        bell.poster.as_ref().map(|p| p.item.as_str()),
        Some(SERIES),
        "its series' poster"
    );
    assert_eq!(bell.season.as_deref(), Some(SEASON), "its season");
    assert_eq!(bell.favourite, Some(true), "its own mark");
    assert_eq!(my_list[0].season, None, "a film has no season");
}

#[test]
fn a_playlist_line_says_whether_its_title_is_a_favourite() {
    let phone = signed_in();
    phone.fake.state.lock().unwrap().favourites = vec![EPISODE.into()];
    let lines = phone.core.playlist(PLAYLIST.into()).unwrap();
    let marks: Vec<Option<bool>> = lines.iter().map(|line| line.favourite).collect();
    assert_eq!(
        marks,
        [Some(false), Some(true), Some(false)],
        "the episode's own mark"
    );
}

#[test]
fn my_list_alone_asks_the_favourites_and_nothing_else() {
    let phone = signed_in();
    let before = phone.fake.seen().len();
    let titles: Vec<String> = phone
        .core
        .my_list()
        .unwrap()
        .into_iter()
        .map(|card| card.title)
        .collect();
    assert_eq!(
        titles,
        [
            "Harbour Lights",
            "Return to the Harbour",
            "Tidewater",
            "Tidewater"
        ]
    );
    let seen = phone.fake.seen();
    assert_eq!(
        seen.len() - before,
        1,
        "no playlist is asked for the Home's row"
    );
    assert_eq!(seen[before].param("filters"), Some("IsFavorite"));
}

#[test]
fn the_cards_of_my_list_say_their_year_and_how_they_sort() {
    let phone = signed_in();
    let my_list = phone.core.my_list().unwrap();
    let years: Vec<Option<i32>> = my_list.iter().map(|card| card.year).collect();
    assert_eq!(
        years,
        [Some(2006), Some(2002), Some(2021), None],
        "a series by the year it began, an episode by none"
    );
    let sorted: Vec<&str> = my_list
        .iter()
        .map(|card| card.sort_title.as_str())
        .collect();
    assert_eq!(
        sorted,
        [
            "Harbour Lights",
            "Return to the Harbour",
            "Tidewater",
            "Tidewater"
        ],
        "an article inside a title stays"
    );
}

#[test]
fn the_playlists_say_when_they_were_made() {
    let phone = signed_in();
    let playlists = phone.core.playlists().unwrap();
    let added: Vec<Option<i64>> = playlists.iter().map(|p| p.added).collect();
    assert_eq!(
        added,
        [Some(17_251_848_000_000_000), Some(17_444_826_000_000_000)],
        "Rainy Sundays made before Watchlist, in ticks since 1970"
    );
    let asked = phone
        .fake
        .seen()
        .into_iter()
        .find(|seen| seen.param("includeItemTypes") == Some("Playlist"))
        .expect("the playlists were asked");
    assert_eq!(asked.param("fields"), Some("DateCreated"));
}

#[test]
fn the_playlists_show_their_first_posters_and_their_count() {
    let phone = signed_in();
    let playlists = phone.core.playlists().unwrap();
    let names: Vec<&str> = playlists.iter().map(|p| p.name.as_str()).collect();
    assert_eq!(
        names,
        ["Rainy Sundays", "Watchlist"],
        "a playlist of music is left out"
    );
    let rainy = &playlists[0];
    assert_eq!(rainy.id, PLAYLIST);
    assert_eq!(rainy.count, 4, "as the server counts them");
    let mosaic: Vec<&str> = rainy.mosaic.iter().map(|p| p.item.as_str()).collect();
    assert_eq!(
        mosaic,
        [SERIES, FILM],
        "a title with no poster skipped, an episode by its series' poster"
    );
    let asked = phone
        .fake
        .seen()
        .into_iter()
        .find(|seen| seen.path == format!("/Playlists/{PLAYLIST}/Items"))
        .expect("the playlist's first titles were asked");
    assert_eq!(asked.param("limit"), Some("4"), "four, for the mosaic");
}

#[test]
fn the_home_asks_the_ten_playlists_made_last_the_last_first() {
    let phone = signed_in();
    let playlists = phone.core.home_playlists().unwrap();
    let names: Vec<&str> = playlists.iter().map(|p| p.name.as_str()).collect();
    assert_eq!(names, ["Watchlist", "Rainy Sundays"], "the last made first");
    let asked = phone
        .fake
        .seen()
        .into_iter()
        .find(|seen| seen.param("includeItemTypes") == Some("Playlist"))
        .expect("the playlists were asked");
    assert_eq!(asked.param("limit"), Some("10"), "ten at most for the row");
    assert_eq!(asked.param("sortBy"), Some("DateCreated"));
    let favourites = phone
        .fake
        .seen()
        .iter()
        .filter(|seen| seen.param("filters") == Some("IsFavorite"))
        .count();
    assert_eq!(
        favourites, 0,
        "the favourites are not asked for the playlists"
    );
}

#[test]
fn a_playlist_shows_its_titles_in_order() {
    let phone = signed_in();
    let lines = phone.core.playlist(PLAYLIST.into()).unwrap();
    let entries: Vec<&str> = lines.iter().map(|line| line.entry.as_str()).collect();
    assert_eq!(
        entries, ENTRIES,
        "in the playlist's order, the music left out"
    );
    let ids: Vec<&str> = lines.iter().map(|line| line.id.as_str()).collect();
    assert_eq!(ids, [NORTHBOUND, EPISODE, FILM]);

    let northbound = &lines[0];
    assert_eq!(
        (northbound.title.as_str(), northbound.caption.as_str()),
        ("Northbound", "2011")
    );
    assert_eq!(northbound.opens, Opens::Film);
    assert!(!northbound.watched);

    let low_water = &lines[1];
    assert_eq!(low_water.title, "Tidewater", "an episode by its series");
    assert_eq!(low_water.caption, "S1 · E1 · Low Water");
    assert_eq!(
        (low_water.opens, low_water.page.as_str()),
        (Opens::Series, SERIES),
        "it opens its series"
    );
    assert_eq!(
        low_water.picture.as_ref().map(|p| p.tag.as_str()),
        Some("still-lw"),
        "an episode shows its still"
    );
    assert!(lines[2].watched, "The Quiet Harbour was watched");
}

#[test]
fn a_title_taken_out_is_told_to_the_server() {
    let phone = signed_in();
    phone
        .core
        .remove_from_playlist(PLAYLIST.into(), ENTRIES[1].into())
        .unwrap();
    let asked = phone
        .fake
        .seen()
        .into_iter()
        .find(|seen| seen.method == "DELETE")
        .expect("the server was asked");
    assert_eq!(asked.path, format!("/Playlists/{PLAYLIST}/Items"));
    assert_eq!(
        asked.param("entryIds"),
        Some(ENTRIES[1]),
        "the place taken out, not the title"
    );
}

#[test]
fn a_series_added_to_a_playlist_says_how_many_episodes_went_in() {
    let phone = signed_in();
    let told = phone
        .core
        .add_to_playlist(PLAYLIST.into(), SERIES.into(), true)
        .unwrap();
    assert_eq!(told, Some(format!("Added {SERIES_EPISODES} episodes.")));
    let told = phone
        .core
        .add_to_playlist(PLAYLIST.into(), FILM.into(), false)
        .unwrap();
    assert_eq!(told, None, "a film says nothing more");
}

#[test]
fn a_new_playlist_made_from_a_title_holds_it() {
    let phone = signed_in();
    let made = phone
        .core
        .create_playlist("  Road trip ".into(), FILM.into(), false)
        .unwrap();
    assert_eq!(made.id, NEW_PLAYLIST);
    assert_eq!(made.told, None);
    let asked = phone
        .fake
        .seen()
        .into_iter()
        .find(|seen| seen.method == "POST" && seen.path == "/Playlists")
        .expect("the server was asked to make it");
    let body = asked.json();
    assert_eq!(body["Name"], "Road trip");
    assert_eq!(body["Ids"], serde_json::json!([FILM]), "it holds the title");

    let made = phone
        .core
        .create_playlist("Snow days".into(), SERIES.into(), true)
        .unwrap();
    assert_eq!(
        made.told,
        Some(format!("Added {SERIES_EPISODES} episodes."))
    );
}

#[test]
fn a_playlist_one_may_not_change_says_so() {
    let phone = signed_in();
    let path = format!("/Playlists/{PLAYLIST}/Items");
    phone.fake.state.lock().unwrap().broken.push((path, 403));
    let refused = phone
        .core
        .remove_from_playlist(PLAYLIST.into(), ENTRIES[0].into());
    assert_eq!(
        refused,
        Err(MobileError::Refused {
            why: "You can't change this playlist.".into()
        })
    );
    let refused = phone
        .core
        .add_to_playlist(PLAYLIST.into(), FILM.into(), false);
    assert_eq!(
        refused,
        Err(MobileError::Refused {
            why: "You can't change this playlist.".into()
        })
    );
}

#[test]
fn a_change_the_server_fails_says_the_playlist_could_not_be_changed() {
    let phone = signed_in();
    let path = format!("/Playlists/{PLAYLIST}/Items");
    phone.fake.state.lock().unwrap().broken.push((path, 500));
    let refused = phone
        .core
        .remove_from_playlist(PLAYLIST.into(), ENTRIES[0].into());
    assert_eq!(
        refused,
        Err(MobileError::Refused {
            why: "The playlist could not be changed.".into()
        })
    );
}

#[test]
fn the_sheet_checks_the_playlists_that_hold_the_title() {
    let phone = signed_in();
    let held = |item: &str| -> Vec<(String, bool)> {
        phone
            .core
            .playlist_choices(item.into())
            .unwrap()
            .into_iter()
            .map(|choice| (choice.name, choice.holds))
            .collect()
    };
    assert_eq!(
        held(NORTHBOUND),
        [("Rainy Sundays".into(), true), ("Watchlist".into(), false)]
    );
    assert_eq!(
        held(SERIES),
        [("Rainy Sundays".into(), false), ("Watchlist".into(), false)],
        "one of its episodes in a playlist does not put the series there"
    );
}
