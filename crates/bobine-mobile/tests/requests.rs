//! Seerr on the phone (#246), against the core's fake Jellyfin server and its fake Seerr server: the
//! key kept only once Seerr accepts it, sealed by the app's vault and nowhere else; Discover, a
//! title's page, a request and its refusal in the desktop's words; the search's last section; the
//! viewer's requests; and signing out, which forgets the key.

use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bobine_core::jellyfin::fake::{FILM, FakeServer, OTHER_USER, PASSWORD, SERIES, USER};
use bobine_core::provider::ProviderError;
use bobine_core::seerr::fake::{
    COPPER_COAST, FakeSeerr, HARBOUR_NIGHTS, KEY, LIGHTHOUSE, NORTHERN_LINE, PICTURE,
};
use bobine_mobile::{Core, MobileError, SeerrKind, TokenVault};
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
        ["Trending", "Popular movies", "Popular series", "Upcoming"]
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
    assert_eq!(trending[0].caption, "2017 · Movie");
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
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new())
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
        .seerr_request(SeerrKind::Tv, COPPER_COAST, vec![1, 3])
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
        .seerr_request(SeerrKind::Tv, COPPER_COAST, Vec::new())
        .unwrap_err();
    assert_eq!(why(none), "Choose a season.");
}

#[test]
fn a_quota_reached_says_so() {
    let phone = Phone::configured();
    phone.seerr.state.lock().unwrap().movie_quota = Some(0);
    let refused = phone
        .core
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new())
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
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new())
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
        .seerr_request(SeerrKind::Movie, HARBOUR_NIGHTS, Vec::new())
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
        .seerr_request(SeerrKind::Tv, COPPER_COAST, vec![1, 3])
        .expect("the request went through, the page says it failed");
    assert_eq!(page.status.as_deref(), Some("Pending"));
    let left: Vec<u32> = page.seasons.iter().map(|s| s.number).collect();
    assert_eq!(left, [2]);
    assert_eq!(phone.seerr.posts().len(), 1);
}

#[test]
fn without_the_library_s_index_nothing_is_offered() {
    let phone = Phone::configured();
    phone.jellyfin.state.lock().unwrap().tmdb_index_error =
        Some(ProviderError::Unreachable("down".into()));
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
    phone.jellyfin.state.lock().unwrap().tmdb_index_error = None;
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
        Some("Seerr gave an unexpected answer.")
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
        "Seerr cannot be reached."
    );
    assert_eq!(
        why(phone
            .core
            .seerr_title(SeerrKind::Movie, HARBOUR_NIGHTS)
            .unwrap_err()),
        "Seerr cannot be reached."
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
        "Seerr gave an unexpected answer."
    );
    assert_eq!(
        why(phone.core.seerr_requests().unwrap_err()),
        "Seerr gave an unexpected answer."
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
