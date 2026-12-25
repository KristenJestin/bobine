//! `bobine-core`: what Bobine's desktop and Android apps share, with no window: the port to a
//! media server and its implementations, the downloads and their offline journal, and what the
//! server is told of a playback. It is given the token, and never reads a keyring.

pub mod downloads;
pub mod episodes;
#[cfg(any(test, feature = "test-support"))]
pub mod fake;
pub mod images;
pub mod jellyfin;
pub mod library;
pub mod playlists;
pub mod provider;
pub mod quality;
pub mod reports;
pub mod requests;
pub mod seerr;
pub mod upcoming;
pub mod watchlist;

/// The version of this build. `Cargo.toml` stays at 0.0.0: CI names the version it computed in
/// `BOBINE_BUILD_VERSION`, and a local build is `0.0.0-dev` (`build.rs`, docs/releases.md).
pub const VERSION: &str = env!("BOBINE_VERSION_NUMBER");

/// What `bobine --version` says: the version, the channel and the commit
/// (`0.3.0-beta.4 (beta, 3f2a9c1d7b44)`).
pub const FULL_VERSION: &str = env!("BOBINE_FULL_VERSION");
