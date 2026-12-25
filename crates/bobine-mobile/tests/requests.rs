//! Seerr on the phone (#246), against the core's fake Jellyfin server and its fake Seerr server: the
//! key kept only once Seerr accepts it, sealed by the app's vault and nowhere else; Discover, a
//! title's page, a request and its refusal in the desktop's words; the search's last section; the
//! viewer's requests; and signing out, which forgets the key.

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bobine_core::jellyfin::fake::{FILM, FakeServer, OTHER_USER, PASSWORD, SERIES, USER};
use bobine_core::seerr::fake::{
    COPPER_COAST, FakeSeerr, HARBOUR_NIGHTS, KEY, LIGHTHOUSE, NORTHERN_LINE, PICTURE, REQUEST,
    REQUEST_4K,
};
use bobine_mobile::{Core, MobileError, SeerrKind, TokenVault, UpcomingEpisode};
use tempfile::TempDir;

/// What the app's vault was handed, by name, and how many times it was read.
#[derive(Default)]
struct MemoryVault(Mutex<HashMap<String, Vec<u8>>>, AtomicUsize);

impl MemoryVault {
    fn reads(&self) -> usize {
        self.1.load(Ordering::SeqCst)
    }

    fn names(&self) -> Vec<String> {
        self.0.lock().unwrap().keys().cloned().collect()
    }

    fn holds(&self, secret: &str) -> bool {
        (self.0.lock().unwrap().values()).any(|kept| kept.as_slice() == secret.as_bytes())
    }
}

impl TokenVault for MemoryVault {
    fn keep(&self, account: String, token: Vec<u8>) -> Result<(), MobileError> {
        self.0.lock().unwrap().insert(account, token);
        Ok(())
    }

    fn read(&self, account: String) -> Result<Option<Vec<u8>>, MobileError> {
        self.1.fetch_add(1, Ordering::SeqCst);
        Ok(self.0.lock().unwrap().get(&account).cloned())
    }

    fn forget(&self, account: String) -> Result<(), MobileError> {
        self.0.lock().unwrap().remove(&account);
        Ok(())
    }
}

struct Phone {
    jellyfin: FakeServer,
    seerr: FakeSeerr,
    folder: TempDir,
    vault: Arc<MemoryVault>,
    core: Arc<Core>,
}

impl Phone {
    /// Signed in to the fake Jellyfin server, Seerr not configured yet. TMDb's pictures come from
    /// the fake Seerr server: no test reaches the internet.
    fn signed_in() -> Phone {
        let jellyfin = FakeServer::start();
        let seerr = FakeSeerr::start();
        let folder = tempfile::tempdir().unwrap();
        let vault = Arc::new(MemoryVault::default());
        let core = Core::new(
            folder.path().to_string_lossy().into_owned(),
            "Invented Phone".into(),
            vault.clone(),
        )
        .unwrap();
        core.sign_in(jellyfin.url.clone(), USER.into(), PASSWORD.into())
            .unwrap();
        core.seerr_pictures_from(seerr.url.clone());
        Phone {
            jellyfin,
            seerr,
            folder,
            vault,
            core,
        }
    }

    /// Signed in, Seerr saved with its right key.
    fn configured() -> Phone {
        let phone = Phone::signed_in();
        phone
            .core
            .save_seerr(phone.seerr.url.clone(), Some(KEY.into()))
            .expect("the right key is refused");
        phone
    }

    /// Every file the core wrote in the app's folder, read as text.
    fn files(&self) -> String {
        std::fs::read_dir(self.folder.path())
            .unwrap()
            .map(|entry| std::fs::read_to_string(entry.unwrap().path()).unwrap_or_default())
            .collect()
    }
}

fn why(error: MobileError) -> String {
    match error {
        MobileError::Refused { why }
        | MobileError::SignedOut { why }
        | MobileError::Unreachable { why } => why,
    }
}

#[test]
fn not_configured_nothing_of_seerr_shows() {
    let phone = Phone::signed_in();
    let settings = phone.core.seerr_settings().unwrap();
    assert_eq!(settings.address, None);
    assert!(!settings.key_saved);
    assert!(
        phone
            .core
            .seerr_search("harbour".into())
            .unwrap()
            .is_empty(),
        "the search's last section"
    );
    assert!(phone.core.seerr_discover().is_err());
    assert!(phone.seerr.seen().is_empty(), "Seerr was asked something");
}

#[test]
fn a_wrong_key_says_so_and_is_not_kept() {
    let phone = Phone::signed_in();
    let refused = phone
        .core
        .save_seerr(phone.seerr.url.clone(), Some("not-the-key".into()))
        .unwrap_err();
    assert_eq!(why(refused), "Seerr refused the API key.");
    let settings = phone.core.seerr_settings().unwrap();
    assert!(!settings.key_saved, "the wrong key was kept");
    assert_eq!(settings.address, None, "the address was kept with it");
    assert!(!phone.vault.holds("not-the-key"));
    assert!(phone.core.seerr_discover().is_err(), "Discover shows");
}

#[test]
fn the_right_key_is_tested_then_kept_sealed_by_the_vault() {
    let phone = Phone::signed_in();
    let check = phone
        .core
        .save_seerr(format!(" {}/ ", phone.seerr.url), Some(format!(" {KEY} ")))
        .unwrap();
    assert_eq!(check.line, "Connected to Seerr 2.7.3.");
    assert_eq!(check.owner_line, None, "the viewer is a Seerr user");
    let settings = phone.core.seerr_settings().unwrap();
    assert_eq!(settings.address, Some(phone.seerr.url.clone()));
    assert!(settings.key_saved);
    assert!(phone.vault.holds(KEY), "the key is not in the vault");
    assert!(
        phone
            .vault
            .names()
            .iter()
            .any(|name| name.starts_with("seerr-api-key:")),
        "the key is not under a name of its own: {:?}",
        phone.vault.names()
    );
    // Saved again without a key typed: the one kept goes on.
    phone
        .core
        .save_seerr(phone.seerr.url.clone(), None)
        .expect("the key kept was not used");
    assert_eq!(
        phone.core.test_seerr().unwrap().line,
        "Connected to Seerr 2.7.3."
    );
}

#[test]
fn discover_shows_seerr_s_rows_each_title_with_its_state() {
    let phone = Phone::configured();
    let shelves = phone.core.seerr_discover().unwrap();
    let headings: Vec<&str> = shelves.iter().map(|s| s.heading.as_str()).collect();
    assert_eq!(
        headings,
        ["Trending", "Popular films", "Popular series", "Upcoming"]
    );
    let trending = &shelves[0].cards;
    let status = |title: &str| {
        trending
            .iter()
            .find(|card| card.title == title)
            .unwrap_or_else(|| panic!("no {title}"))
            .status
            .clone()
    };
    assert_eq!(status("Paper Moons").as_deref(), Some("Pending"));
    assert_eq!(status("Glass Rivers").as_deref(), Some("Requested"));
    assert_eq!(status("Harbour Nights"), None, "nobody asked for it");
    assert_eq!(trending[0].caption, "2017 · Film");
    assert_eq!(trending[0].poster.as_deref(), Some("/poster-9001.jpg"));
}

#[test]
fn a_title_already_on_the_server_opens_its_page() {
    let phone = Phone::configured();
    let shelves = phone.core.seerr_discover().unwrap();
    let keeper = (shelves[0].cards.iter())
        .find(|card| card.tmdb == LIGHTHOUSE)
        .unwrap();
    assert_eq!(keeper.in_library.as_deref(), Some(FILM));
    assert_eq!(keeper.status.as_deref(), Some("In library"));
    let line = (shelves[2].cards.iter())
        .find(|card| card.tmdb == NORTHERN_LINE)
        .unwrap();
    assert_eq!(line.in_library.as_deref(), Some(SERIES));
    let page = phone
        .core
        .seerr_title(SeerrKind::Movie, LIGHTHOUSE)
        .unwrap();
    assert_eq!(page.in_library.as_deref(), Some(FILM));
    assert!(!page.can_request, "a title of the library is offered");
}

#[test]
fn a_title_s_page_has_its_facts_its_cast_and_its_seasons() {
    let phone = Phone::configured();
    let film = phone
        .core
        .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
        .unwrap();
    assert_eq!(film.title, "Harbour Nights");
    assert_eq!(film.facts, "2022 · 1h 52m");
    assert_eq!(film.genres, ["Drama"]);
    assert_eq!(film.cast[0].name, "Ines Varga");
    assert_eq!(film.cast[0].character.as_deref(), Some("The keeper"));
    assert_eq!(film.backdrop.as_deref(), Some("/backdrop-9003.jpg"));
    assert_eq!(film.status, None);
    assert!(film.can_request);
    let series = phone.core.seerr_title(SeerrKind::Tv, COPPER_COAST).unwrap();
    assert_eq!(series.facts, "2024 · 3 seasons");
    let offered: Vec<u32> = series.seasons.iter().map(|s| s.number).collect();
    assert_eq!(offered, [1, 2, 3], "the specials are left out");
    assert_eq!(series.seasons[0].episodes, 8);
    assert!(series.can_request);
}

#[test]
fn a_film_asked_for_shows_as_asked_at_once() {
    let phone = Phone::configured();
    let page = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), false)
        .unwrap();
    assert_eq!(page.status.as_deref(), Some("Pending"));
    assert!(!page.can_request, "it can be asked for again");
    let posts = phone.seerr.posts();
    assert_eq!(posts.len(), 1);
    assert_eq!(posts[0]["mediaType"], "movie");
    assert_eq!(posts[0]["mediaId"], HARBOUR_NIGHTS);
}

#[test]
fn a_series_is_asked_for_by_season() {
    let phone = Phone::configured();
    let page = phone
        .core
        .seerr_request(SeerrKind::Tv, COPPER_COAST, vec![1, 3], false)
        .unwrap();
    let posts = phone.seerr.posts();
    assert_eq!(posts.len(), 1);
    assert_eq!(posts[0]["mediaType"], "tv");
    assert_eq!(posts[0]["seasons"], serde_json::json!([1, 3]));
    let left: Vec<u32> = page.seasons.iter().map(|s| s.number).collect();
    assert_eq!(left, [2], "the seasons asked for are offered again");
    assert!(page.can_request, "season 2 is still to ask for");
    let none = phone
        .core
        .seerr_request(SeerrKind::Tv, COPPER_COAST, Vec::new(), false)
        .unwrap_err();
    assert_eq!(why(none), "Choose a season.");
}

impl Phone {
    /// Configured, Seerr with a 4K Radarr and a 4K Sonarr, the viewer allowed to ask in 4K.
    fn with_4k() -> Phone {
        let phone = Phone::configured();
        {
            let mut state = phone.seerr.state.lock().unwrap();
            state.movie_4k = true;
            state.series_4k = true;
            state.viewer_permissions = REQUEST | REQUEST_4K;
        }
        phone
    }
}

#[test]
fn with_a_4k_server_a_film_s_page_offers_4k_beside_the_standard_request() {
    let phone = Phone::with_4k();
    let film = phone
        .core
        .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
        .unwrap();
    assert!(film.can_request);
    let ultra_hd = film.ultra_hd.expect("no 4K offered");
    assert!(ultra_hd.can_request);
    assert_eq!(ultra_hd.status, None, "nobody asked for it in 4K");
}

#[test]
fn a_film_asked_for_in_4k_shows_as_asked_at_once_its_standard_version_still_offered() {
    let phone = Phone::with_4k();
    let page = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), true)
        .unwrap();
    let posts = phone.seerr.posts();
    assert_eq!(posts.len(), 1);
    assert_eq!(posts[0]["is4k"], true);
    let ultra_hd = page.ultra_hd.expect("no 4K shown");
    assert_eq!(ultra_hd.status.as_deref(), Some("4K · Pending"));
    assert!(!ultra_hd.can_request, "it can be asked for in 4K again");
    assert_eq!(page.status, None, "the standard version is said asked");
    assert!(
        page.can_request,
        "the standard version is no longer offered"
    );
}

#[test]
fn a_film_asked_for_in_4k_when_seerr_cannot_be_read_again_still_shows_as_asked() {
    let phone = Phone::with_4k();
    phone.seerr.state.lock().unwrap().failing_once_requested = true;
    let page = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), true)
        .unwrap();
    let ultra_hd = page.ultra_hd.unwrap();
    assert_eq!(ultra_hd.status.as_deref(), Some("4K · Pending"));
    assert!(!ultra_hd.can_request);
}

/// Each season's number, and whether it may be asked for in standard and in 4K.
fn seasons(page: &bobine_mobile::SeerrTitle) -> Vec<(u32, bool, bool)> {
    (page.seasons.iter())
        .map(|s| (s.number, s.standard, s.ultra_hd))
        .collect()
}

#[test]
fn a_series_offers_each_season_in_standard_and_in_4k_apart() {
    let phone = Phone::with_4k();
    // The first had in both; the second asked for in standard; the third asked for in 4K.
    let line = phone
        .core
        .seerr_title(SeerrKind::Tv, NORTHERN_LINE)
        .unwrap();
    assert_eq!(seasons(&line), [(2, false, true), (3, true, false)]);
    let ultra_hd = line.ultra_hd.unwrap();
    assert_eq!(ultra_hd.status.as_deref(), Some("4K · Partially available"));
    assert!(
        !ultra_hd.can_request,
        "a series of the library is offered in 4K"
    );
    // A series nobody asked for: season 2 asked in 4K, the others still in 4K, all in standard.
    let page = phone
        .core
        .seerr_request(SeerrKind::Tv, COPPER_COAST, vec![2], true)
        .unwrap();
    assert_eq!(phone.seerr.posts()[0]["seasons"], serde_json::json!([2]));
    assert_eq!(phone.seerr.posts()[0]["is4k"], true);
    assert_eq!(
        seasons(&page),
        [(1, true, true), (2, true, false), (3, true, true)]
    );
    let ultra_hd = page.ultra_hd.unwrap();
    assert_eq!(ultra_hd.status.as_deref(), Some("4K · Pending"));
    assert!(
        ultra_hd.can_request,
        "seasons 1 and 3 are still to ask in 4K"
    );
    assert!(page.can_request);
}

#[test]
fn without_a_4k_server_nothing_of_4k_shows() {
    let phone = Phone::configured();
    phone.seerr.state.lock().unwrap().viewer_permissions = REQUEST | REQUEST_4K;
    let film = phone
        .core
        .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
        .unwrap();
    assert_eq!(film.ultra_hd, None);
    let series = phone
        .core
        .seerr_title(SeerrKind::Tv, NORTHERN_LINE)
        .unwrap();
    assert_eq!(series.ultra_hd, None);
    assert_eq!(
        seasons(&series),
        [(3, true, false)],
        "a season offered in 4K"
    );
}

#[test]
fn a_viewer_not_allowed_to_ask_in_4k_sees_nothing_of_4k() {
    let phone = Phone::with_4k();
    phone.seerr.state.lock().unwrap().viewer_permissions = REQUEST;
    let film = phone
        .core
        .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
        .unwrap();
    assert_eq!(film.ultra_hd, None);
}

#[test]
fn seerr_s_settings_that_cannot_be_read_show_nothing_of_4k() {
    let phone = Phone::with_4k();
    (phone.seerr.state.lock().unwrap().failing_paths).push("/api/v1/settings/public".into());
    let film = phone
        .core
        .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
        .unwrap();
    assert_eq!(film.ultra_hd, None);
    assert!(
        film.can_request,
        "the standard request is offered all the same"
    );
}

#[test]
fn a_quota_reached_says_so() {
    let phone = Phone::configured();
    phone.seerr.state.lock().unwrap().movie_quota = Some(0);
    let refused = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), false)
        .unwrap_err();
    assert_eq!(why(refused), "Your request quota is reached.");
}

#[test]
fn a_title_asked_for_twice_says_it_was_requested_already() {
    let phone = Phone::configured();
    phone
        .seerr
        .state
        .lock()
        .unwrap()
        .requested
        .push(HARBOUR_NIGHTS);
    let refused = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), false)
        .unwrap_err();
    assert_eq!(why(refused), "It was requested already.");
}

#[test]
fn the_search_ends_with_what_is_not_on_the_server() {
    let phone = Phone::configured();
    let found = phone.core.seerr_search("harbour".into()).unwrap();
    let titles: Vec<&str> = found.iter().map(|card| card.title.as_str()).collect();
    // Harbour Lights is TMDb 9002, which the library holds.
    assert_eq!(titles, ["Harbour Nights", "Harbour Dawn"]);
    assert!(found.iter().all(|card| card.in_library.is_none()));
}

#[test]
fn my_requests_say_where_each_one_is() {
    let phone = Phone::configured();
    let mine = phone.core.seerr_requests().unwrap();
    let said: Vec<(&str, &str)> = (mine.iter())
        .map(|request| (request.card.title.as_str(), request.label.as_str()))
        .collect();
    assert_eq!(
        said,
        [("Northern Line", "Pending"), ("Paper Moons", "Requested")]
    );
}

#[test]
fn tmdb_s_pictures_come_as_bytes_without_the_key() {
    let phone = Phone::configured();
    let bytes = phone
        .core
        .seerr_image("/poster-9001.jpg".into(), 300)
        .unwrap();
    assert_eq!(bytes, PICTURE);
    let pictures: Vec<_> = (phone.seerr.seen().into_iter())
        .filter(|seen| seen.path.starts_with("/t/p/"))
        .collect();
    assert_eq!(pictures.len(), 1);
    assert_eq!(pictures[0].path, "/t/p/w342/poster-9001.jpg");
    assert_eq!(pictures[0].api_key, None, "the key went to TMDb");
}

#[test]
fn signing_out_forgets_the_key() {
    let phone = Phone::configured();
    phone.core.sign_out().unwrap();
    assert!(!phone.vault.holds(KEY), "the key is still in the vault");
    assert!(
        !phone.files().contains(&format!("\"{}\"", phone.seerr.url)),
        "the address is still kept"
    );
    phone
        .core
        .sign_in(phone.jellyfin.url.clone(), USER.into(), PASSWORD.into())
        .unwrap();
    let settings = phone.core.seerr_settings().unwrap();
    assert_eq!(settings.address, None);
    assert!(!settings.key_saved);
}

#[test]
fn the_key_is_in_no_log_record_or_saved_state() {
    let phone = Phone::configured();
    let mut records = vec![
        format!("{:?}", phone.core.seerr_settings().unwrap()),
        format!("{:?}", phone.core.test_seerr().unwrap()),
        format!("{:?}", phone.core.seerr_discover().unwrap()),
        format!("{:?}", phone.core.seerr_requests().unwrap()),
        format!("{:?}", phone.core.seerr_search("harbour".into()).unwrap()),
        format!(
            "{:?}",
            phone.core.seerr_title(SeerrKind::Tv, COPPER_COAST).unwrap()
        ),
    ];
    phone.seerr.state.lock().unwrap().movie_quota = Some(0);
    records.push(why(phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), false)
        .unwrap_err()));
    records.push(why(phone
        .core
        .save_seerr(phone.seerr.url.clone(), Some("not-the-key".into()))
        .unwrap_err()));
    for record in &records {
        assert!(!record.contains(KEY), "the key is in {record}");
    }
    let files = phone.files();
    assert!(!files.contains(KEY), "the key is in a file: {files}");
    // The key went to Seerr's API only, in its header.
    for seen in phone.seerr.seen() {
        if seen.api_key.is_some() {
            assert!(
                seen.path.starts_with("/api/v1/"),
                "the key went to {}",
                seen.path
            );
        }
        assert!(!seen.raw_query.contains(KEY), "the key is in an address");
    }
    let jellyfin = phone.jellyfin.seen();
    assert!(
        !format!("{jellyfin:?}").contains(KEY),
        "the key went to Jellyfin"
    );
}

#[test]
fn my_requests_show_one_card_per_title() {
    let phone = Phone::configured();
    phone.seerr.state.lock().unwrap().asked_twice = true;
    let mine = phone.core.seerr_requests().unwrap();
    let said: Vec<(&str, &str)> = (mine.iter())
        .map(|request| (request.card.title.as_str(), request.label.as_str()))
        .collect();
    assert_eq!(
        said,
        [("Northern Line", "Pending"), ("Paper Moons", "Requested")],
        "a series asked for twice is two cards"
    );
}

#[test]
fn a_request_that_went_through_shows_asked_when_the_title_cannot_be_read_again() {
    let phone = Phone::configured();
    phone.seerr.state.lock().unwrap().failing_once_requested = true;
    let page = phone
        .core
        .seerr_request(SeerrKind::Tv, COPPER_COAST, vec![1, 3], false)
        .expect("the request went through, the page says it failed");
    assert_eq!(page.status.as_deref(), Some("Pending"));
    let left: Vec<u32> = page.seasons.iter().map(|s| s.number).collect();
    assert_eq!(left, [2]);
    assert_eq!(phone.seerr.posts().len(), 1);
}

#[test]
fn without_the_library_s_index_nothing_is_offered() {
    let phone = Phone::configured();
    // The library's items cannot be listed: its index by TMDb id neither.
    (phone.jellyfin.state.lock().unwrap().broken).push(("/Items".into(), 500));
    let page = phone
        .core
        .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
        .unwrap();
    assert!(!page.can_request, "a title the library may hold is offered");
    assert!(
        phone
            .core
            .seerr_search("harbour".into())
            .unwrap()
            .is_empty(),
        "the search offers titles the library may hold"
    );
    // The library back, the next search reads it.
    phone.jellyfin.state.lock().unwrap().broken.clear();
    let found = phone.core.seerr_search("harbour".into()).unwrap();
    let titles: Vec<&str> = found.iter().map(|card| card.title.as_str()).collect();
    assert_eq!(titles, ["Harbour Nights", "Harbour Dawn"]);
}

#[test]
fn a_discover_row_that_fails_leaves_the_others_shown() {
    let phone = Phone::configured();
    (phone.seerr.state.lock().unwrap().failing_paths)
        .push("/api/v1/discover/movies/upcoming".into());
    let shelves = phone.core.seerr_discover().unwrap();
    assert_eq!(
        shelves[3].error.as_deref(),
        Some("Seerr had a problem (500). Try again in a moment.")
    );
    assert!(shelves[3].cards.is_empty());
    for shelf in &shelves[..3] {
        assert_eq!(shelf.error, None, "{} failed", shelf.heading);
        assert!(!shelf.cards.is_empty(), "{} is empty", shelf.heading);
    }
}

#[test]
fn a_save_that_ends_after_signing_out_keeps_nothing() {
    let phone = Phone::configured();
    let core = phone.core.clone();
    let address = phone.seerr.url.clone();
    let reads = phone.vault.reads();
    // Seerr answers nothing while the test holds it.
    let held = phone.seerr.state.lock().unwrap();
    let save = std::thread::spawn(move || core.save_seerr(address, None));
    // The save read the key kept: it is asking Seerr now.
    while phone.vault.reads() == reads {
        std::thread::sleep(Duration::from_millis(5));
    }
    phone.core.sign_out().unwrap();
    drop(held);
    assert!(
        save.join().unwrap().is_err(),
        "the save says it kept the key"
    );
    assert!(
        !phone.vault.holds(KEY),
        "the key came back after the sign-out"
    );
    assert!(
        !phone.files().contains(&format!("\"{}\"", phone.seerr.url)),
        "the address came back after the sign-out"
    );
}

#[test]
fn a_second_user_after_a_sign_out_sees_neither_key_nor_address() {
    let phone = Phone::configured();
    phone.core.sign_out().unwrap();
    phone
        .core
        .sign_in(
            phone.jellyfin.url.clone(),
            OTHER_USER.into(),
            PASSWORD.into(),
        )
        .unwrap();
    let settings = phone.core.seerr_settings().unwrap();
    assert_eq!(settings.address, None);
    assert!(!settings.key_saved);
    assert!(
        phone
            .vault
            .names()
            .iter()
            .all(|name| !name.starts_with("seerr-api-key:"))
    );
    assert_eq!(
        why(phone.core.seerr_discover().unwrap_err()),
        "Add the address and the API key to connect."
    );
    assert!(
        phone
            .core
            .seerr_search("harbour".into())
            .unwrap()
            .is_empty()
    );
}

#[test]
fn seerr_gone_says_it_cannot_be_reached() {
    let phone = Phone::configured();
    drop(phone.seerr);
    assert_eq!(
        why(phone.core.seerr_discover().unwrap_err()),
        "Seerr cannot be reached. Check the network."
    );
    assert_eq!(
        why(phone
            .core
            .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
            .unwrap_err()),
        "Seerr cannot be reached. Check the network."
    );
    assert!(
        phone.core.seerr_settings().unwrap().key_saved,
        "the key is forgotten"
    );
}

#[test]
fn seerr_answering_nonsense_says_so() {
    let phone = Phone::configured();
    phone.seerr.state.lock().unwrap().nonsense = true;
    assert_eq!(
        why(phone.core.seerr_discover().unwrap_err()),
        "Seerr's answer could not be read. Try again in a moment."
    );
    assert_eq!(
        why(phone.core.seerr_requests().unwrap_err()),
        "Seerr's answer could not be read. Try again in a moment."
    );
    assert_eq!(
        why(phone
            .core
            .save_seerr(phone.seerr.url.clone(), None)
            .unwrap_err()),
        "No Seerr server answers at this address."
    );
    assert!(phone.core.seerr_settings().unwrap().key_saved);
}

#[test]
fn a_4k_request_refused_says_the_account_may_not_ask_for_it() {
    let phone = Phone::with_4k();
    phone.seerr.state.lock().unwrap().viewer_permissions = REQUEST;
    let refused = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new(), true)
        .unwrap_err();
    assert_eq!(
        why(refused),
        "Seerr does not allow your account to do this."
    );
}

/// An episode of Northern Line as Seerr lists it.
fn airing(number: u32, name: &str, date: Option<&str>) -> serde_json::Value {
    serde_json::json!({
        "id": 7200 + number,
        "name": name,
        "airDate": date,
        "episodeNumber": number,
        "seasonNumber": 2,
    })
}

#[test]
fn a_series_lists_its_episodes_to_come_with_their_days_from_seerr_when_jellyfin_knows_none() {
    let phone = Phone::configured();
    {
        let mut seerr = phone.seerr.state.lock().unwrap();
        seerr.next_to_air = Some(airing(3, "Spring Tide", Some("2099-01-14")));
        seerr.season_episodes = vec![(
            2,
            vec![
                airing(3, "Spring Tide", Some("2099-01-14")),
                airing(4, "Neap Tide", None),
            ],
        )];
    }
    assert_eq!(
        phone.core.upcoming_episodes(SERIES.into()),
        [UpcomingEpisode {
            season: 2,
            number: 3,
            title: Some("Spring Tide".into()),
            day: "14 January 2099".into(),
        }]
    );
}

#[test]
fn a_series_lists_jellyfin_s_episodes_to_come_without_seerr() {
    let phone = Phone::signed_in();
    phone.jellyfin.state.lock().unwrap().upcoming = vec![serde_json::json!({
        "Id": "e0000000000000000000000000000023",
        "Name": "Spring Tide",
        "Type": "Episode",
        "IndexNumber": 3,
        "ParentIndexNumber": 2,
        "SeriesId": SERIES,
        "LocationType": "Virtual",
        "PremiereDate": "2099-01-14T00:00:00.0000000Z",
    })];
    let to_come = phone.core.upcoming_episodes(SERIES.into());
    assert_eq!(to_come.len(), 1);
    assert_eq!(to_come[0].day, "14 January 2099");
    assert!(phone.seerr.seen().is_empty(), "Seerr was asked something");
}

#[test]
fn signed_out_or_with_nothing_known_a_series_has_no_episode_to_come() {
    let phone = Phone::configured();
    assert_eq!(phone.core.upcoming_episodes(SERIES.into()), []);
    phone.core.sign_out().unwrap();
    assert_eq!(phone.core.upcoming_episodes(SERIES.into()), []);
}
