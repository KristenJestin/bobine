//! The watchlist on the phone (#338), against the core's fake Jellyfin server: chosen in the
//! Settings (a playlist, a new one, none), its page and its tile, the button of a title's page, the
//! playlists it leaves, and the Home kept with it. The rules are the core's (#337): these tests
//! check what the phone is handed of them.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use bobine_core::jellyfin::fake::{
    EPISODE, FILM, FakeServer, NEW_PLAYLIST, PASSWORD, PLAYLIST, SERIES, USER,
};
use bobine_mobile::{Core, MobileError, Opens, TokenVault, WatchDelay};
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
    folder: TempDir,
    vault: Arc<MemoryVault>,
    core: Arc<Core>,
}

impl Phone {
    /// The app started again over the same private folder and vault, its session restored.
    fn started_again(&self) -> Arc<Core> {
        let core = Core::new(
            self.folder.path().to_string_lossy().into_owned(),
            "Invented Phone".into(),
            self.vault.clone(),
        )
        .unwrap();
        core.restore().unwrap();
        core
    }

    /// Bobine's own preferences on the server, as a client wrote them before.
    fn preferences(&self, custom: serde_json::Value) {
        let record =
            serde_json::json!({ "Id": "bobine", "CustomPrefs": custom, "Client": "Bobine" });
        self.fake.state.lock().unwrap().display_preferences.push((
            "bobine".into(),
            "Bobine".into(),
            record,
        ));
    }

    /// The requests the server was sent, as `METHOD /path`.
    fn sent(&self, method: &str, path: &str) -> usize {
        self.fake
            .seen()
            .iter()
            .filter(|seen| seen.method == method && seen.path == path)
            .count()
    }
}

fn signed_in() -> Phone {
    let fake = FakeServer::start();
    let folder = tempfile::tempdir().unwrap();
    let vault = Arc::new(MemoryVault::default());
    let core = Core::new(
        folder.path().to_string_lossy().into_owned(),
        "Invented Phone".into(),
        vault.clone(),
    )
    .unwrap();
    core.sign_in(fake.url.clone(), USER.into(), PASSWORD.into())
        .unwrap();
    Phone {
        fake,
        folder,
        vault,
        core,
    }
}

/// The film of Rainy Sundays not watched.
const NORTHBOUND: &str = "f0000000000000000000000000000003";
/// The playlist named Watchlist, empty.
const EMPTY: &str = "p0000000000000000000000000000002";
/// The places of Rainy Sundays' titles: Northbound, Low Water, The Quiet Harbour.
const ENTRIES: [&str; 3] = [
    "a1000000000000000000000000000001",
    "a1000000000000000000000000000002",
    "a1000000000000000000000000000003",
];
const PREFERENCES: &str = "/DisplayPreferences/bobine";
const DAY: u64 = 24 * 60 * 60;

fn seconds_ago(ago: u64) -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_secs()
        - ago
}

fn names(cards: &[bobine_mobile::Card]) -> Vec<&str> {
    cards.iter().map(|card| card.title.as_str()).collect()
}

#[test]
fn with_no_watchlist_chosen_nothing_changes_anywhere() {
    let phone = signed_in();
    assert_eq!(phone.core.watchlist().unwrap(), None, "a watchlist shows");
    assert_eq!(
        phone.core.in_watchlist(FILM.into()).unwrap(),
        None,
        "a title's page has the button"
    );
    let all: Vec<String> = phone
        .core
        .playlists()
        .unwrap()
        .into_iter()
        .map(|p| p.id)
        .collect();
    assert!(all.contains(&PLAYLIST.to_string()) && all.contains(&EMPTY.to_string()));
    let choices: Vec<String> = phone
        .core
        .playlist_choices(FILM.into())
        .unwrap()
        .into_iter()
        .map(|p| p.name)
        .collect();
    assert_eq!(choices, ["Rainy Sundays", "Watchlist"], "their own order");
    assert_eq!(
        phone.core.kept_home().and_then(|kept| kept.watchlist),
        None,
        "a watchlist is kept"
    );
    assert_eq!(phone.sent("POST", PREFERENCES), 0, "a preference written");
    assert_eq!(
        phone.sent("DELETE", &format!("/Playlists/{PLAYLIST}/Items")),
        0,
        "a title taken out"
    );
}

#[test]
fn the_settings_choose_a_playlist_and_how_long_watched_titles_stay() {
    let phone = signed_in();
    let before = phone.core.watchlist_choices().unwrap();
    assert_eq!(before.chosen, None);
    assert_eq!(before.delay, WatchDelay::SevenDays, "the default");
    assert!(before.playlists.iter().all(|p| !p.holds));

    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::ThirtyDays)
        .unwrap();
    let after = phone.core.watchlist_choices().unwrap();
    assert_eq!(after.chosen.as_deref(), Some(PLAYLIST));
    assert_eq!(after.delay, WatchDelay::ThirtyDays);
    let checked: Vec<&str> = after
        .playlists
        .iter()
        .filter(|p| p.holds)
        .map(|p| p.name.as_str())
        .collect();
    assert_eq!(checked, ["Rainy Sundays"]);
    let written = phone.fake.last("POST", PREFERENCES).json();
    assert_eq!(written["CustomPrefs"]["watchlist.playlist"], PLAYLIST);
    assert_eq!(written["CustomPrefs"]["watchlist.leave"], "30");

    phone
        .core
        .choose_watchlist(None, WatchDelay::SevenDays)
        .unwrap();
    assert_eq!(phone.core.watchlist_choices().unwrap().chosen, None);
    assert_eq!(phone.core.watchlist().unwrap(), None);
}

#[test]
fn a_new_playlist_made_in_the_settings_is_the_watchlist() {
    let phone = signed_in();
    let made = phone
        .core
        .make_watchlist("  To watch ".into(), WatchDelay::OneDay)
        .unwrap();
    assert_eq!(made, NEW_PLAYLIST);
    let body = phone.fake.last("POST", "/Playlists").json();
    assert_eq!(body["Name"], "To watch");
    assert_eq!(
        body["Ids"],
        serde_json::json!([]),
        "made with a title in it"
    );
    let choices = phone.core.watchlist_choices().unwrap();
    assert_eq!(choices.chosen.as_deref(), Some(NEW_PLAYLIST));
    assert_eq!(choices.delay, WatchDelay::OneDay);
}

#[test]
fn the_page_lists_what_is_left_to_watch_then_the_watched_titles() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    let page = phone.core.watchlist().unwrap().expect("no watchlist");
    assert_eq!(names(&page.to_watch), ["Northbound", "Tidewater"]);
    let series = &page.to_watch[1];
    assert_eq!(
        (series.opens, series.id.as_str(), series.key.as_str()),
        (Opens::Series, SERIES, EPISODE),
        "a series opens its page and plays its next episode"
    );
    assert_eq!(series.caption.as_deref(), Some("1 episode left"));
    assert_eq!(page.to_watch[0].caption.as_deref(), Some("2011"));
    assert_eq!(names(&page.watched), ["The Quiet Harbour"]);
    assert_eq!(page.watched[0].id, FILM);
    assert_eq!(
        page.watched[0].caption.as_deref(),
        Some("Leaves in 7 days"),
        "just seen watched"
    );
    assert_eq!(
        phone.sent("DELETE", &format!("/Playlists/{PLAYLIST}/Items")),
        0,
        "a title left before its day"
    );
}

#[test]
fn with_never_a_watched_title_says_nothing_of_leaving() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::Never)
        .unwrap();
    let page = phone.core.watchlist().unwrap().unwrap();
    assert_eq!(names(&page.watched), ["The Quiet Harbour"]);
    assert_eq!(page.watched[0].caption, None);
}

#[test]
fn a_watched_title_past_its_day_leaves_the_playlist_when_it_is_read() {
    let phone = signed_in();
    let watched = format!("{{\"{FILM}\":{}}}", seconds_ago(2 * DAY));
    phone.preferences(serde_json::json!({
        "watchlist.playlist": PLAYLIST,
        "watchlist.leave": "1",
        "watchlist.watched": watched,
    }));
    let page = phone.core.watchlist().unwrap().unwrap();
    let out = phone
        .fake
        .last("DELETE", &format!("/Playlists/{PLAYLIST}/Items"));
    assert_eq!(out.param("entryIds"), Some(ENTRIES[2]));
    assert!(page.watched.is_empty(), "the title gone is still shown");
    assert_eq!(names(&page.to_watch), ["Northbound", "Tidewater"]);
}

#[test]
fn keep_puts_a_watched_title_back_to_watch() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    phone.core.watchlist().unwrap();
    phone.core.keep_in_watchlist(FILM.into()).unwrap();
    let written = phone.fake.last("POST", PREFERENCES).json();
    assert!(
        written["CustomPrefs"]["watchlist.kept"]
            .as_str()
            .unwrap()
            .contains(FILM)
    );
    let page = phone.core.watchlist().unwrap().unwrap();
    assert_eq!(
        names(&page.to_watch),
        ["Northbound", "Tidewater", "The Quiet Harbour"]
    );
    assert!(page.watched.is_empty());
}

#[test]
fn the_button_says_whether_a_title_is_in_the_watchlist_and_changes_it() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    assert_eq!(
        phone.core.in_watchlist(NORTHBOUND.into()).unwrap(),
        Some(true)
    );
    assert_eq!(
        phone.core.in_watchlist(SERIES.into()).unwrap(),
        Some(true),
        "a series by its episodes"
    );
    assert_eq!(
        phone
            .core
            .in_watchlist("f0000000000000000000000000000002".into())
            .unwrap(),
        Some(false)
    );

    phone
        .core
        .set_in_watchlist("f0000000000000000000000000000002".into(), true, false)
        .unwrap();
    let added = phone
        .fake
        .last("POST", &format!("/Playlists/{PLAYLIST}/Items"));
    assert_eq!(added.param("ids"), Some("f0000000000000000000000000000002"));

    phone
        .core
        .set_in_watchlist(NORTHBOUND.into(), false, false)
        .unwrap();
    let out = phone
        .fake
        .last("DELETE", &format!("/Playlists/{PLAYLIST}/Items"));
    assert_eq!(out.param("entryIds"), Some(ENTRIES[0]));
}

#[test]
fn a_change_the_server_refuses_says_why() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    let path = format!("/Playlists/{PLAYLIST}/Items");
    phone.fake.state.lock().unwrap().broken.push((path, 403));
    assert_eq!(
        phone.core.set_in_watchlist(FILM.into(), true, true),
        Err(MobileError::Refused {
            why: "You can't change this playlist.".into()
        })
    );
}

#[test]
fn the_watchlist_leaves_the_other_playlists_and_comes_first_in_add_to_a_playlist() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(EMPTY.into()), WatchDelay::SevenDays)
        .unwrap();
    let all: Vec<String> = phone
        .core
        .playlists()
        .unwrap()
        .into_iter()
        .map(|p| p.id)
        .collect();
    assert!(!all.contains(&EMPTY.to_string()), "among the playlists");
    assert!(all.contains(&PLAYLIST.to_string()));
    let home: Vec<String> = phone
        .core
        .home_playlists()
        .unwrap()
        .into_iter()
        .map(|p| p.id)
        .collect();
    assert!(!home.contains(&EMPTY.to_string()), "on the Home's row");
    assert!(home.contains(&PLAYLIST.to_string()));
    let choices: Vec<String> = phone
        .core
        .playlist_choices(FILM.into())
        .unwrap()
        .into_iter()
        .map(|p| p.name)
        .collect();
    assert_eq!(choices, ["Watchlist", "Rainy Sundays"], "not first");
}

#[test]
fn the_watchlist_is_kept_with_the_home_for_the_next_start() {
    let phone = signed_in();
    phone.core.home().unwrap();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    let page = phone.core.watchlist().unwrap();
    assert!(page.is_some());
    let next = phone.started_again();
    let before = phone.fake.seen().len();
    assert_eq!(next.kept_home().and_then(|kept| kept.watchlist), page);
    assert_eq!(phone.fake.seen().len(), before, "the server was asked");

    // None chosen: the next start has no tile.
    next.choose_watchlist(None, WatchDelay::SevenDays).unwrap();
    assert_eq!(next.kept_home().and_then(|kept| kept.watchlist), None);
}

#[test]
fn a_titles_page_says_at_once_what_the_last_read_held() {
    let phone = signed_in();
    phone.core.home().unwrap();
    let other = "f0000000000000000000000000000002";
    assert_eq!(
        phone.core.in_watchlist_known(NORTHBOUND.into()),
        None,
        "known before any read"
    );
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    phone.core.watchlist().unwrap();
    let before = phone.fake.seen().len();
    assert_eq!(phone.core.in_watchlist_known(NORTHBOUND.into()), Some(true));
    assert_eq!(
        phone.core.in_watchlist_known(SERIES.into()),
        Some(true),
        "a series by its id"
    );
    assert_eq!(phone.core.in_watchlist_known(other.into()), Some(false));
    assert_eq!(phone.fake.seen().len(), before, "the server was asked");

    // What the phone put in and took out since.
    phone
        .core
        .set_in_watchlist(other.into(), true, false)
        .unwrap();
    assert_eq!(phone.core.in_watchlist_known(other.into()), Some(true));
    phone
        .core
        .set_in_watchlist(NORTHBOUND.into(), false, false)
        .unwrap();
    assert_eq!(
        phone.core.in_watchlist_known(NORTHBOUND.into()),
        Some(false)
    );

    // The next start: what the Home kept held, with no request.
    let next = phone.started_again();
    assert_eq!(next.in_watchlist_known(NORTHBOUND.into()), None);
    next.kept_home().unwrap();
    assert_eq!(next.in_watchlist_known(NORTHBOUND.into()), Some(true));

    // None chosen: nothing is known, and no button shows.
    next.choose_watchlist(None, WatchDelay::SevenDays).unwrap();
    assert_eq!(next.in_watchlist_known(NORTHBOUND.into()), None);
}

#[test]
fn the_watchlist_of_an_account_signed_out_is_not_the_next_ones() {
    let phone = signed_in();
    phone
        .core
        .choose_watchlist(Some(PLAYLIST.into()), WatchDelay::SevenDays)
        .unwrap();
    phone.core.watchlist().unwrap();
    assert_eq!(phone.core.in_watchlist(FILM.into()).unwrap(), Some(true));

    // Another server, where no watchlist is chosen.
    phone.core.sign_out().unwrap();
    let other = FakeServer::start();
    phone
        .core
        .sign_in(other.url.clone(), USER.into(), PASSWORD.into())
        .unwrap();
    assert_eq!(phone.core.in_watchlist_known(FILM.into()), None);
    assert_eq!(phone.core.in_watchlist(FILM.into()).unwrap(), None);
    assert_eq!(phone.core.watchlist().unwrap(), None);
}
