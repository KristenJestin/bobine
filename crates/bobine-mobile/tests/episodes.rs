//! The phone's check of new episodes (#243), against the core's fake Jellyfin server: the
//! desktop's rule, what it saw kept per account in the app's folder, and run with the app closed
//! from the session of the last start.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{
    FakeServer, PASSWORD, SEASON, SERIES, SERVER_ID, TOKEN, USER, USER_ID,
};
use bobine_mobile::{Core, MobileError, NewEpisodes, Picture, PictureKind, TokenVault};
use tempfile::TempDir;

/// Tidewater's S2 · E2, not played: Tidewater is in Favorites and has an episode up next.
const BELL_TOWER: &str = "e0000000000000000000000000000022";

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
    /// A phone that never signed in.
    fn new() -> Phone {
        let fake = FakeServer::start();
        let folder = tempfile::tempdir().unwrap();
        let vault = Arc::new(MemoryVault::default());
        let core = core(&folder, &vault);
        Phone {
            fake,
            folder,
            vault,
            core,
        }
    }

    fn signed_in() -> Phone {
        let phone = Phone::new();
        phone
            .core
            .sign_in(phone.fake.url.clone(), USER.into(), PASSWORD.into())
            .unwrap();
        phone
    }

    /// The core a work makes with the app closed: the same folder and vault, no sign-in.
    fn closed(&self) -> Arc<Core> {
        core(&self.folder, &self.vault)
    }

    fn not_added_yet(&self, ids: &[&str]) {
        self.fake.state.lock().unwrap().not_added_yet =
            ids.iter().map(|id| id.to_string()).collect();
    }
}

fn core(folder: &TempDir, vault: &Arc<MemoryVault>) -> Arc<Core> {
    Core::new(
        folder.path().to_string_lossy().into_owned(),
        "Invented Phone".into(),
        vault.clone(),
    )
    .unwrap()
}

fn bell_tower() -> NewEpisodes {
    NewEpisodes {
        series_title: "Tidewater".into(),
        body: "S2 · E2 is available".into(),
        poster: Some(Picture {
            item: SERIES.into(),
            kind: PictureKind::Primary,
            tag: "poster-tw".into(),
        }),
        series: SERIES.into(),
        season: SEASON.into(),
        episode: BELL_TOWER.into(),
    }
}

#[test]
fn the_first_check_tells_nothing() {
    let phone = Phone::signed_in();
    let first = phone.core.check_new_episodes().unwrap();
    assert_eq!(first.gained, [], "a new install floods the phone");
    let second = phone.core.check_new_episodes().unwrap();
    assert_eq!(
        second.gained,
        [],
        "the episodes there at the first check are told"
    );
}

#[test]
fn a_new_episode_of_a_followed_series_is_told_once() {
    let phone = Phone::signed_in();
    phone.not_added_yet(&[BELL_TOWER]);
    assert_eq!(phone.core.check_new_episodes().unwrap().gained, []);
    phone.not_added_yet(&[]);
    let told = phone.core.check_new_episodes().unwrap();
    assert_eq!(told.gained, [bell_tower()]);
    assert_eq!(
        phone.core.check_new_episodes().unwrap().gained,
        [],
        "told again"
    );
}

#[test]
fn what_was_seen_is_kept_for_the_checks_made_with_the_app_closed() {
    let phone = Phone::signed_in();
    phone.not_added_yet(&[BELL_TOWER]);
    phone.core.check_new_episodes().unwrap();
    phone.not_added_yet(&[]);
    let closed = phone.closed();
    assert_eq!(closed.check_new_episodes().unwrap().gained, [bell_tower()]);
    assert_eq!(
        phone.closed().check_new_episodes().unwrap().gained,
        [],
        "told again after a restart"
    );
}

#[test]
fn a_check_names_the_account_it_was_made_for() {
    let phone = Phone::signed_in();
    let account = format!("{SERVER_ID}/{USER_ID}");
    assert_eq!(phone.core.account_key(), Some(account.clone()));
    assert_eq!(phone.core.check_new_episodes().unwrap().account, account);
    assert_eq!(Phone::new().core.account_key(), None);
}

#[test]
fn signed_out_nothing_is_checked() {
    let phone = Phone::new();
    assert!(
        matches!(
            phone.core.check_new_episodes(),
            Err(MobileError::SignedOut { .. })
        ),
        "checked with no one signed in"
    );
    assert!(phone.fake.seen().is_empty(), "the server was asked");

    let phone = Phone::signed_in();
    phone.core.sign_out().unwrap();
    assert!(matches!(
        phone.closed().check_new_episodes(),
        Err(MobileError::SignedOut { .. })
    ));
}

#[test]
fn the_session_ended_by_the_server_stops_the_checks() {
    let phone = Phone::signed_in();
    phone.fake.state.lock().unwrap().revoked = true;
    let refused = phone.core.check_new_episodes();
    assert!(
        matches!(refused, Err(MobileError::SignedOut { .. })),
        "{refused:?}"
    );
    let shown = format!("{refused:?}");
    assert!(!shown.contains(TOKEN), "{shown}");
}

#[test]
fn what_was_seen_is_kept_in_the_apps_folder_without_the_token() {
    let phone = Phone::signed_in();
    phone.core.check_new_episodes().unwrap();
    let kept = std::fs::read_to_string(phone.folder.path().join("new-episodes.toml")).unwrap();
    assert!(kept.contains(&format!("{SERVER_ID}/{USER_ID}")), "{kept}");
    assert!(!kept.contains(TOKEN), "{kept}");
    assert!(!kept.contains(&phone.fake.url), "{kept}");
}
