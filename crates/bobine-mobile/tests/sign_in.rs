//! The mobile core against the core's fake Jellyfin server, with a vault in memory standing for the
//! app's Keystore-sealed one.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use bobine_core::jellyfin::fake::{FakeServer, PASSWORD, TOKEN, USER};
use bobine_mobile::{Account, Core, MobileError, TokenVault};
use tempfile::TempDir;

/// What the app's vault was handed, as it was handed.
#[derive(Default)]
struct MemoryVault {
    tokens: Mutex<HashMap<String, Vec<u8>>>,
}

impl MemoryVault {
    fn tokens(&self) -> Vec<Vec<u8>> {
        self.tokens.lock().unwrap().values().cloned().collect()
    }
}

impl TokenVault for MemoryVault {
    fn keep(&self, account: String, token: Vec<u8>) -> Result<(), MobileError> {
        self.tokens.lock().unwrap().insert(account, token);
        Ok(())
    }

    fn read(&self, account: String) -> Result<Option<Vec<u8>>, MobileError> {
        Ok(self.tokens.lock().unwrap().get(&account).cloned())
    }

    fn forget(&self, account: String) -> Result<(), MobileError> {
        self.tokens.lock().unwrap().remove(&account);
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
    fn new() -> Phone {
        let fake = FakeServer::start();
        let folder = tempfile::tempdir().unwrap();
        let vault = Arc::new(MemoryVault::default());
        let core = Core::new(
            folder.path().to_string_lossy().into_owned(),
            "Invented Phone".into(),
            vault.clone(),
        )
        .unwrap();
        Phone {
            fake,
            folder,
            vault,
            core,
        }
    }

    fn sign_in(&self) -> Result<Account, MobileError> {
        self.core
            .sign_in(self.fake.url.clone(), USER.into(), PASSWORD.into())
    }

    /// The app started again, on the same folder and vault.
    fn restart(&self) -> Arc<Core> {
        Core::new(
            self.folder.path().to_string_lossy().into_owned(),
            "Invented Phone".into(),
            self.vault.clone(),
        )
        .unwrap()
    }

    /// Every file the core wrote in the app's folder, read as text.
    fn files(&self) -> String {
        std::fs::read_dir(self.folder.path())
            .unwrap()
            .map(|entry| std::fs::read_to_string(entry.unwrap().path()).unwrap_or_default())
            .collect()
    }
}

fn zoe() -> Account {
    Account {
        server_name: "Lighthouse".into(),
        user_name: USER.into(),
    }
}

#[test]
fn a_server_says_its_name_before_anyone_signs_in() {
    let phone = Phone::new();
    let server = phone.core.probe(phone.fake.url.clone()).unwrap();
    assert_eq!(server.name, "Lighthouse");
    assert_eq!(server.version, "10.10.7");
}

#[test]
fn signing_in_hands_the_token_to_the_vault_alone() {
    let phone = Phone::new();
    assert_eq!(phone.sign_in(), Ok(zoe()));
    assert_eq!(phone.vault.tokens(), vec![TOKEN.as_bytes().to_vec()]);
    let files = phone.files();
    assert!(!files.contains(TOKEN), "the token is in a file: {files}");
    assert!(!files.contains(PASSWORD), "the password is in a file");
}

#[test]
fn the_server_shows_the_phone_by_its_name() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    let seen = phone.fake.state.lock().unwrap().seen.clone();
    let login = seen
        .iter()
        .find(|request| request.path == "/Users/AuthenticateByName")
        .unwrap();
    let authorization = login.authorization.clone().unwrap_or_default();
    assert!(
        authorization.contains("Device=\"Invented Phone\""),
        "{authorization}"
    );
}

#[test]
fn a_wrong_password_is_refused_and_keeps_nothing() {
    let phone = Phone::new();
    let refused = phone
        .core
        .sign_in(phone.fake.url.clone(), USER.into(), "not it".into());
    assert_eq!(
        refused,
        Err(MobileError::Refused {
            why: "Wrong username or password.".into()
        })
    );
    assert!(phone.vault.tokens().is_empty());
}

#[test]
fn a_signed_in_user_is_restored_at_the_next_start_and_proved_by_the_server() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    let core = phone.restart();
    assert_eq!(core.restore(), Ok(Some(zoe())));
    assert_eq!(core.who_am_i(), Ok(zoe()));
}

#[test]
fn a_token_the_server_revoked_signs_out() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    phone.fake.state.lock().unwrap().revoked = true;
    assert!(
        matches!(phone.core.who_am_i(), Err(MobileError::SignedOut { .. })),
        "a revoked token still answers"
    );
}

#[test]
fn signing_out_forgets_the_token() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    assert_eq!(phone.core.sign_out(), Ok(()));
    assert!(phone.vault.tokens().is_empty());
    assert_eq!(phone.restart().restore(), Ok(None));
    assert_eq!(phone.core.last_address(), Some(phone.fake.url.clone()));
}

#[test]
fn no_error_carries_the_token_or_the_password() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    phone.fake.state.lock().unwrap().revoked = true;
    let answer = phone.core.who_am_i();
    assert!(answer.is_err(), "a revoked token still answers");
    let error = answer.unwrap_err();
    let shown = format!("{error} {error:?}");
    assert!(!shown.contains(TOKEN), "{shown}");
    assert!(!shown.contains(PASSWORD), "{shown}");
}

#[test]
fn a_sign_out_that_cannot_be_saved_says_so() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    // The account file cannot be written anew: the place of its temporary file is taken.
    std::fs::create_dir(phone.folder.path().join("jellyfin.toml.tmp")).unwrap();
    let out = phone.core.sign_out();
    assert!(
        matches!(&out, Err(MobileError::Refused { .. })),
        "a sign-out that was not saved says it went well: {out:?}"
    );
    // Still signed in, as the next start will be: the screen does not say otherwise.
    assert_eq!(phone.core.who_am_i(), Ok(zoe()));
    assert_eq!(phone.restart().restore(), Ok(Some(zoe())));
}

#[test]
fn a_damaged_account_file_asks_to_sign_in_again() {
    let folder = tempfile::tempdir().unwrap();
    std::fs::write(
        folder.path().join("jellyfin.toml"),
        "address = \"https://media.invented.example\"\ndevice_id = [ not toml\n",
    )
    .unwrap();
    let refused = Core::new(
        folder.path().to_string_lossy().into_owned(),
        "Invented Phone".into(),
        Arc::new(MemoryVault::default()),
    );
    assert_eq!(
        refused.err(),
        Some(MobileError::Refused {
            why: "Your sign-in on this phone could not be read. Sign in again.".into()
        })
    );
}

#[test]
fn a_page_asked_with_no_one_signed_in_says_to_sign_in() {
    let phone = Phone::new();
    assert_eq!(
        phone.core.who_am_i(),
        Err(MobileError::SignedOut {
            why: "No one is signed in. Sign in to go on.".into()
        })
    );
}

#[test]
fn a_sign_out_not_saved_says_to_try_again() {
    let phone = Phone::new();
    phone.sign_in().unwrap();
    std::fs::create_dir(phone.folder.path().join("jellyfin.toml.tmp")).unwrap();
    assert_eq!(
        phone.core.sign_out(),
        Err(MobileError::Refused {
            why: "The phone could not save your sign-in. Try again.".into()
        })
    );
}
