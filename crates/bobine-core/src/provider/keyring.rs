//! Where the access token is kept between two starts, behind a port: the platform's keyring
//! implements it (the Secret Service on the desktop), and the tests never touch the real one.

use super::{ProviderError, Token};
#[cfg(test)]
use std::collections::HashMap;

/// Keeps one token per account (an opaque key the provider chooses).
pub trait TokenStore: Send + Sync {
    fn save(&self, account: &str, token: &Token) -> Result<(), ProviderError>;
    fn load(&self, account: &str) -> Result<Option<Token>, ProviderError>;
    fn delete(&self, account: &str) -> Result<(), ProviderError>;
}

/// A keyring in memory, for the tests.
#[cfg(test)]
#[derive(Default)]
pub struct MemoryStore {
    pub tokens: std::sync::Mutex<HashMap<String, Token>>,
    /// The keyring cannot be reached when a token is deleted.
    pub delete_fails: std::sync::atomic::AtomicBool,
}

#[cfg(test)]
impl TokenStore for MemoryStore {
    fn save(&self, account: &str, token: &Token) -> Result<(), ProviderError> {
        let mut tokens = self.tokens.lock().unwrap();
        tokens.insert(account.to_string(), token.clone());
        Ok(())
    }

    fn load(&self, account: &str) -> Result<Option<Token>, ProviderError> {
        Ok(self.tokens.lock().unwrap().get(account).cloned())
    }

    fn delete(&self, account: &str) -> Result<(), ProviderError> {
        if self.delete_fails.load(std::sync::atomic::Ordering::SeqCst) {
            return Err(ProviderError::Keyring("locked".into()));
        }
        self.tokens.lock().unwrap().remove(account);
        Ok(())
    }
}
