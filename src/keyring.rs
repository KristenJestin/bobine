//! The desktop's keyring: the Secret Service (D-Bus), where the access token is kept between two
//! starts. The core asks it through its port, `TokenStore`.

use bobine_core::provider::{ProviderError, Token, TokenStore};
use secret_service::EncryptionType;
use secret_service::blocking::SecretService;
use std::collections::HashMap;

/// The keyring of the session (GNOME Keyring, KWallet…) through the Secret Service D-Bus API.
pub struct SecretServiceStore {
    /// A locked token is unlocked: the keyring shows its dialog, and the call waits for the
    /// user. Without, a locked token is `KeyringLocked`, at once.
    unlock: bool,
}

impl SecretServiceStore {
    /// The window's: it may ask the user to unlock the keyring.
    pub const UNLOCKING: Self = Self { unlock: true };
    /// The command line's: run at each keystroke of the launcher, it never shows a dialog nor
    /// waits for one.
    pub const WITHOUT_PROMPT: Self = Self { unlock: false };
}

const APPLICATION: &str = "bobine";

fn attributes(account: &str) -> HashMap<&str, &str> {
    HashMap::from([("application", APPLICATION), ("account", account)])
}

fn failed(e: secret_service::Error) -> ProviderError {
    ProviderError::Keyring(e.to_string())
}

impl TokenStore for SecretServiceStore {
    fn save(&self, account: &str, token: &Token) -> Result<(), ProviderError> {
        let ss = SecretService::connect(EncryptionType::Dh).map_err(failed)?;
        let collection = ss.get_default_collection().map_err(failed)?;
        collection.unlock().map_err(failed)?;
        collection
            .create_item(
                &format!("Bobine ({account})"),
                attributes(account),
                token.expose_secret().as_bytes(),
                true,
                "text/plain",
            )
            .map_err(failed)?;
        Ok(())
    }

    fn load(&self, account: &str) -> Result<Option<Token>, ProviderError> {
        let ss = SecretService::connect(EncryptionType::Dh).map_err(failed)?;
        let found = ss.search_items(attributes(account)).map_err(failed)?;
        let item = match (found.unlocked.first(), found.locked.first()) {
            (Some(item), _) => item,
            (None, Some(item)) if self.unlock => {
                item.unlock().map_err(failed)?;
                item
            }
            (None, Some(_)) => return Err(ProviderError::KeyringLocked),
            (None, None) => return Ok(None),
        };
        let raw = item.get_secret().map_err(failed)?;
        // A secret that is not text is no token: the user signs in again.
        Ok(String::from_utf8(raw).ok().map(Token::new))
    }

    fn delete(&self, account: &str) -> Result<(), ProviderError> {
        let ss = SecretService::connect(EncryptionType::Dh).map_err(failed)?;
        let found = ss.search_items(attributes(account)).map_err(failed)?;
        for item in found.unlocked.iter().chain(found.locked.iter()) {
            item.unlock().map_err(failed)?;
            item.delete().map_err(failed)?;
        }
        Ok(())
    }
}
