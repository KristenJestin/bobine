//! What the phone marks (#236), against the core's fake Jellyfin server: watched or not, in My
//! list or not, told to the server; a refusal said; and what the pages and posters hold of it.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{EPISODE, FILM, FakeServer, PASSWORD, SEASON, SERIES, USER};
use bobine_mobile::{Core, MobileError, TokenVault};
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

/// The requests made to `path`, by method, oldest first.
fn asked(phone: &Phone, path: &str) -> Vec<String> {
    phone
        .fake
        .seen()
        .into_iter()
        .filter(|seen| seen.path == path)
        .map(|seen| seen.method)
        .collect()
}

#[test]
fn a_film_marked_as_watched_is_told_to_the_server() {
    let phone = signed_in();
    phone.core.set_watched(FILM.into(), true).unwrap();
    phone.core.set_watched(FILM.into(), false).unwrap();
    assert_eq!(
        asked(&phone, &format!("/UserPlayedItems/{FILM}")),
        ["POST", "DELETE"],
        "watched, then no longer"
    );
}

#[test]
fn an_episode_marked_as_watched_is_told_to_the_server() {
    let phone = signed_in();
    phone.core.set_watched(EPISODE.into(), true).unwrap();
    assert_eq!(
        asked(&phone, &format!("/UserPlayedItems/{EPISODE}")),
        ["POST"]
    );
}

#[test]
fn a_season_marked_as_watched_marks_each_of_its_episodes() {
    // One request on the season: the server marks each of its episodes with it, as the
    // desktop's ✓ on a season does.
    let phone = signed_in();
    phone.core.set_watched(SEASON.into(), true).unwrap();
    phone.core.set_watched(SEASON.into(), false).unwrap();
    assert_eq!(
        asked(&phone, &format!("/UserPlayedItems/{SEASON}")),
        ["POST", "DELETE"]
    );
}

#[test]
fn a_film_put_in_my_list_is_in_it_on_the_server() {
    let phone = signed_in();
    assert!(!phone.core.film(FILM.into()).unwrap().favourite);
    phone.core.set_favourite(FILM.into(), true).unwrap();
    assert!(
        phone.core.film(FILM.into()).unwrap().favourite,
        "its page, read again, says it is in My list"
    );
    phone.core.set_favourite(FILM.into(), false).unwrap();
    assert!(!phone.core.film(FILM.into()).unwrap().favourite);
}

#[test]
fn a_series_put_in_my_list_is_in_it_on_the_server() {
    let phone = signed_in();
    phone.core.set_favourite(SERIES.into(), true).unwrap();
    assert!(phone.core.series(SERIES.into()).unwrap().favourite);
}

#[test]
fn a_press_that_fails_says_so() {
    let phone = signed_in();
    let path = format!("/UserPlayedItems/{FILM}");
    phone.fake.state.lock().unwrap().broken.push((path, 500));
    let refused = phone.core.set_watched(FILM.into(), true);
    assert!(
        matches!(refused, Err(MobileError::Refused { .. })),
        "{refused:?}"
    );
    let path = format!("/UserFavoriteItems/{FILM}");
    phone.fake.state.lock().unwrap().broken.push((path, 500));
    let refused = phone.core.set_favourite(FILM.into(), true);
    assert!(
        matches!(refused, Err(MobileError::Refused { .. })),
        "{refused:?}"
    );
}

#[test]
fn the_posters_say_what_they_hold() {
    let phone = signed_in();
    let home = phone.core.home().unwrap();
    let film = home
        .continue_watching
        .iter()
        .find(|card| card.key == FILM)
        .expect("the film in Continue watching");
    assert_eq!(film.watched, Some(false), "a film started, not finished");
    assert!(film.favourite.is_some(), "a film's card says its list");
    let episode = home
        .continue_watching
        .iter()
        .find(|card| card.key == EPISODE)
        .expect("the episode in Continue watching");
    assert_eq!(episode.watched, Some(false));
    assert_eq!(
        episode.favourite,
        Some(false),
        "an episode's card says its own mark, not its series' (#327)"
    );
}
