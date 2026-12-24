//! The last Home kept on the phone (#324), against the core's fake Jellyfin server: for the
//! account signed in only, gone at a sign-out, never an error, and nothing secret in it.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{FakeServer, PASSWORD, TOKEN, USER};
use bobine_mobile::{Core, KeptHome, MobileError, TokenVault};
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
    /// The app started again over the same private folder and vault: a new core.
    fn started_again(&self) -> Arc<Core> {
        Core::new(
            self.folder.path().to_string_lossy().into_owned(),
            "Invented Phone".into(),
            self.vault.clone(),
        )
        .unwrap()
    }

    /// Where the Home is kept, in the app's private folder.
    fn kept_file(&self) -> PathBuf {
        self.folder.path().join("home.json")
    }

    /// The Home and every row asked beside it, as the Home asks them.
    fn home_shown(&self) -> KeptHome {
        KeptHome {
            home: self.core.home().unwrap(),
            featured: self.core.featured().unwrap(),
            my_list: self.core.my_list().unwrap(),
            playlists: self.core.home_playlists().unwrap(),
            watchlist: self.core.watchlist().unwrap(),
        }
    }
}

/// A phone signed in to the fake server.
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

#[test]
fn the_last_home_is_kept_for_its_user_only() {
    let phone = signed_in();
    let shown = phone.home_shown();
    assert!(!shown.featured.is_empty() && !shown.my_list.is_empty() && !shown.playlists.is_empty());
    assert_eq!(phone.core.kept_home(), Some(shown.clone()));

    // The next start, its session restored: the Home kept, before any request.
    let next = phone.started_again();
    assert_eq!(next.kept_home(), None, "shown before anyone is signed in");
    next.restore().unwrap();
    let before = phone.fake.seen().len();
    assert_eq!(next.kept_home(), Some(shown));
    assert_eq!(
        phone.fake.seen().len(),
        before,
        "the Home kept asked the server"
    );

    // Kept for another account: nothing of it shows to this one.
    let text = std::fs::read_to_string(phone.kept_file()).unwrap();
    let mut kept: serde_json::Value = serde_json::from_str(&text).unwrap();
    kept["account"] = "invented-server/another-user".into();
    std::fs::write(phone.kept_file(), kept.to_string()).unwrap();
    assert_eq!(next.kept_home(), None, "another account's Home shows");
}

#[test]
fn a_sign_out_removes_the_home_kept() {
    let phone = signed_in();
    phone.home_shown();
    assert!(phone.core.kept_home().is_some(), "nothing kept");

    phone.core.sign_out().unwrap();
    assert!(
        !phone.kept_file().exists(),
        "the Home kept stays on the phone"
    );
    phone
        .core
        .sign_in(phone.fake.url.clone(), USER.into(), PASSWORD.into())
        .unwrap();
    assert_eq!(
        phone.core.kept_home(),
        None,
        "the last account's Home shows"
    );

    // The server ended the session: the app signs out, the Home kept goes too.
    phone.home_shown();
    assert!(phone.core.kept_home().is_some(), "nothing kept");
    phone.fake.state.lock().unwrap().revoked = true;
    let _ = phone.core.sign_out();
    assert!(
        !phone.kept_file().exists(),
        "the Home kept stays on the phone"
    );
}

#[test]
fn a_home_kept_that_cannot_be_read_is_none() {
    let phone = signed_in();
    phone.home_shown();
    assert!(phone.core.kept_home().is_some(), "nothing kept");

    std::fs::write(phone.kept_file(), "{\"account\": [half a file").unwrap();
    assert_eq!(phone.core.kept_home(), None);
    std::fs::write(phone.kept_file(), [0xff, 0xfe, 0x00]).unwrap();
    assert_eq!(phone.core.kept_home(), None);

    // The next Home is kept over it.
    phone.home_shown();
    assert!(
        phone.core.kept_home().is_some(),
        "the Home is no longer kept"
    );
}

#[test]
fn the_home_kept_holds_no_token_and_no_address() {
    let phone = signed_in();
    phone.home_shown();
    let text = std::fs::read_to_string(phone.kept_file()).expect("nothing kept");
    assert!(text.contains("The Quiet Harbour"), "{text}");
    assert!(!text.contains(TOKEN), "the token is kept");
    assert!(!text.contains(PASSWORD), "the password is kept");
    assert!(
        !text.contains(&phone.fake.url),
        "the server's address is kept"
    );
    assert!(!text.contains("127.0.0.1"), "the server's address is kept");
}

#[test]
fn a_home_kept_by_the_version_before_the_hearts_is_still_read() {
    let phone = signed_in();
    let shown = phone.home_shown();
    let episode = shown
        .my_list
        .iter()
        .find(|card| card.season.is_some())
        .expect("an episode among the favourites, with its season (#327)");
    assert_eq!(
        phone.core.kept_home().unwrap().my_list,
        shown.my_list,
        "the season was not kept"
    );
    assert!(episode.favourite.is_some());

    // The file as the version before wrote it: no card says its season.
    let text = std::fs::read_to_string(phone.kept_file()).unwrap();
    let mut kept: serde_json::Value = serde_json::from_str(&text).unwrap();
    for row in ["/my_list", "/home/continue_watching", "/home/next_up"] {
        for card in kept.pointer_mut(row).unwrap().as_array_mut().unwrap() {
            card.as_object_mut().unwrap().remove("season");
        }
    }
    std::fs::write(phone.kept_file(), kept.to_string()).unwrap();
    let read = phone
        .core
        .kept_home()
        .expect("the Home kept before is no longer read");
    assert!(read.my_list.iter().all(|card| card.season.is_none()));
    assert_eq!(read.my_list.len(), shown.my_list.len());
}
