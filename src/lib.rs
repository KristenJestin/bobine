//! `bobine`: a native client for films and series. The library holds what the window is built
//! on: the core shared with the Android app (`bobine-core`), and the desktop's keyring.

mod keyring;

pub use bobine_core::{FULL_VERSION, VERSION, jellyfin, requests, seerr};

/// The core's port to a media server, and the desktop's keyring to keep its token in.
pub mod provider {
    pub use crate::keyring::SecretServiceStore;
    pub use bobine_core::provider::*;
}

/// The window's app id: what the compositor matches to `<APP_ID>.desktop` for the icon.
pub const APP_ID: &str = "bobine";
