//! `Cargo.toml` stays at 0.0.0: CI names the version it computed (`tools/version.sh`) and its
//! channel in `BOBINE_BUILD_VERSION` and `BOBINE_BUILD_CHANNEL`; a local build is `0.0.0-dev`,
//! channel `local` (docs/releases.md).

use std::process::Command;

/// What CI gave this build, read the way `build.rs` reads it: an empty value is none.
fn given(value: Option<&'static str>) -> Option<&'static str> {
    value.filter(|value| !value.is_empty())
}

#[test]
fn the_version_comes_from_the_build_not_from_cargo_toml() {
    match given(option_env!("BOBINE_BUILD_VERSION")) {
        Some(named) => assert_eq!(bobine::VERSION, named),
        None => {
            assert_eq!(bobine::VERSION, "0.0.0-dev");
            assert_ne!(bobine::VERSION, env!("CARGO_PKG_VERSION"));
        }
    }
}

#[test]
fn version_on_the_command_line_says_the_channel_and_the_commit() {
    let output = Command::new(env!("CARGO_BIN_EXE_bobine"))
        .arg("--version")
        // No display: if this opened a window it would fail instead of printing.
        .env_remove("WAYLAND_DISPLAY")
        .env_remove("DISPLAY")
        .output()
        .unwrap();
    assert!(output.status.success());
    let said = String::from_utf8(output.stdout).unwrap();
    let channel = given(option_env!("BOBINE_BUILD_CHANNEL")).unwrap_or("local");
    // `bobine 0.3.0-beta.4 (beta, 3f2a9c1d7b44)`; without git at build time, no commit.
    let start = format!("bobine {} ({channel}", bobine::VERSION);
    let rest = said
        .strip_prefix(&start)
        .and_then(|rest| rest.strip_suffix(")\n"))
        .unwrap_or_else(|| panic!("{said:?} is not `{start}, <commit>)`"));
    if let Some(commit) = rest.strip_prefix(", ") {
        assert_eq!(commit.len(), 12, "{said:?}");
        assert!(commit.chars().all(|c| c.is_ascii_hexdigit()), "{said:?}");
    } else {
        assert_eq!(rest, "", "{said:?}");
    }
}
