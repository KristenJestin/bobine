//! A person's page (#240), against the core's fake Jellyfin server: what a face or a director's
//! name opens, their films then their series, the newest first.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{FILM, FakeServer, PASSWORD, USER};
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
    _fake: FakeServer,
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
        _fake: fake,
        _folder: folder,
        core,
    }
}

fn titles(cards: &[bobine_mobile::Card]) -> Vec<&str> {
    cards.iter().map(|card| card.title.as_str()).collect()
}

#[test]
fn a_tap_on_a_face_opens_the_persons_page_with_their_films_and_series() {
    let phone = signed_in();
    let page = phone
        .core
        .person("9e000000000000000000000000000001".into())
        .unwrap();
    // Newest year first; within a year A to Z whatever the case; no year last.
    assert_eq!(
        titles(&page.films),
        [
            "amber Coast",
            "The Quiet Harbour",
            "Copper Sky",
            "Undated Reel"
        ]
    );
    assert!(page.films.iter().all(|card| card.opens == Opens::Film));
    assert_eq!(page.films[1].id, FILM);
    assert_eq!(page.films[1].caption.as_deref(), Some("1998"));
    assert!(page.films[1].poster.is_some(), "a film's poster is lost");
    assert_eq!(titles(&page.series), ["Dockside", "Harbour Lights"]);
    assert!(page.series.iter().all(|card| card.opens == Opens::Series));
    assert_eq!(page.series[1].caption.as_deref(), Some("2016"));
}

#[test]
fn the_directors_name_opens_their_page_when_the_server_gives_their_id() {
    let phone = signed_in();
    let film = phone.core.film(FILM.into()).unwrap();
    let directors: Vec<(Option<&str>, &str)> = film
        .directors
        .iter()
        .map(|director| (director.id.as_deref(), director.name.as_str()))
        .collect();
    assert_eq!(
        directors,
        [(Some("p0000000000000000000000000000001"), "Ines Varga")]
    );
}
