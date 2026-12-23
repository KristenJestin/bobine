//! The server's collections (#240), against the core's fake Jellyfin server: the row of a film's
//! page, the grid of them all with their posters, a collection's page, and the Home's pill.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{FILM, FakeServer, PASSWORD, USER};
use bobine_mobile::{Core, MobileError, Opens, PictureKind, TokenVault};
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

const HARBOUR_TRILOGY: &str = "b0000000000000000000000000000002";
const LONE_WOLVES: &str = "b0000000000000000000000000000003";
const PAPER_MOONS: &str = "b0000000000000000000000000000004";

#[test]
fn a_film_of_a_collection_shows_its_other_films_by_year() {
    let phone = signed_in();
    let row = phone
        .core
        .collection_of(FILM.into())
        .unwrap()
        .expect("the film is in no collection");
    assert_eq!(
        (row.id.as_str(), row.name.as_str()),
        (HARBOUR_TRILOGY, "Harbour Trilogy")
    );
    assert_eq!(
        titles(&row.films),
        ["Return to the Harbour", "Harbour Lights"]
    );
    let years: Vec<Option<&str>> = row
        .films
        .iter()
        .map(|card| card.caption.as_deref())
        .collect();
    assert_eq!(years, [Some("2002"), Some("2006")]);
    assert!(row.films.iter().all(|card| card.opens == Opens::Film));
    assert_eq!(
        row.films[0]
            .poster
            .as_ref()
            .map(|poster| poster.tag.as_str()),
        Some("poster-rh")
    );
}

#[test]
fn a_film_in_no_collection_shows_no_such_row() {
    let phone = signed_in();
    let row = phone
        .core
        .collection_of("f0000000000000000000000000000009".into())
        .unwrap();
    assert_eq!(row, None);
}

#[test]
fn a_failed_collection_lookup_leaves_the_page_as_it_is() {
    let phone = signed_in();
    phone.fake.state.lock().unwrap().broken_parent = Some(HARBOUR_TRILOGY.into());
    assert!(
        phone.core.collection_of(FILM.into()).is_err(),
        "a failed lookup is not a film in no collection"
    );
    let film = phone.core.film(FILM.into()).unwrap();
    assert_eq!(
        film.title, "The Quiet Harbour",
        "the film's page fails with its row"
    );
}

#[test]
fn the_collections_grid_shows_each_with_a_poster() {
    let phone = signed_in();
    let cards = phone.core.collections().unwrap();
    let names: Vec<&str> = cards.iter().map(|card| card.name.as_str()).collect();
    assert_eq!(
        names,
        [
            "Sea Stories",
            "Harbour Trilogy",
            "Lone Wolves",
            "Paper Moons",
            "Tide Tales"
        ]
    );
    assert_eq!(cards[1].id, HARBOUR_TRILOGY);
    assert_eq!(cards[1].films, Some(3));
    assert_eq!(
        cards[1].poster.as_ref().map(|poster| poster.tag.as_str()),
        Some("poster-ht"),
        "a collection's own picture"
    );
    assert_eq!(
        cards[2].films, None,
        "a count the server does not give is not invented"
    );
    assert_eq!(cards[2].poster, None);

    // A collection with no picture of its own shows its first film's.
    let first = phone
        .core
        .collection_poster(LONE_WOLVES.into())
        .unwrap()
        .expect("no poster for a collection whose film has one");
    assert_eq!(
        (first.item.as_str(), first.kind, first.tag.as_str()),
        (
            "f00000000000000000000000000000a1",
            PictureKind::Primary,
            "poster-hd"
        )
    );
    assert_eq!(
        phone.core.collection_poster(PAPER_MOONS.into()).unwrap(),
        None
    );
}

#[test]
fn a_collections_page_holds_its_backdrop_overview_and_films_by_year() {
    let phone = signed_in();
    let page = phone.core.collection(HARBOUR_TRILOGY.into()).unwrap();
    assert_eq!(page.name, "Harbour Trilogy");
    assert_eq!(
        page.overview.as_deref(),
        Some("A lighthouse, a return, and the lights that follow.")
    );
    assert_eq!(
        page.backdrop.as_ref().map(|b| (b.kind, b.tag.as_str())),
        Some((PictureKind::Backdrop, "backdrop-ht"))
    );
    assert_eq!(
        titles(&page.films),
        [
            "The Quiet Harbour",
            "Return to the Harbour",
            "Harbour Lights"
        ]
    );
}

#[test]
fn the_homes_libraries_end_with_collections_when_the_server_has_some() {
    let phone = signed_in();
    assert!(phone.core.home().unwrap().collections);

    // Collections that cannot be asked leave the pill out, never the Home.
    phone
        .fake
        .state
        .lock()
        .unwrap()
        .broken
        .push(("/Items".into(), 500));
    let home = phone.core.home().unwrap();
    assert!(!home.collections);
    assert!(!home.libraries.is_empty());
}
