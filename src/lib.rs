//! `bobine`: a native client for films and series. The library holds what the window is built
//! on: the port to a media server and its implementations.

pub mod jellyfin;
pub mod provider;
pub mod requests;
pub mod seerr;

/// The window's app id: what the compositor matches to `<APP_ID>.desktop` for the icon.
pub const APP_ID: &str = "bobine";

/// The version of this build. `Cargo.toml` stays at 0.0.0: CI names the version it computed in
/// `BOBINE_BUILD_VERSION`, and a local build is `0.0.0-dev` (`build.rs`, docs/releases.md).
pub const VERSION: &str = env!("BOBINE_VERSION_NUMBER");

/// What `bobine --version` says: the version, the channel and the commit
/// (`0.3.0-beta.4 (beta, 3f2a9c1d7b44)`).
pub const FULL_VERSION: &str = env!("BOBINE_FULL_VERSION");
