//! The core builds for Android: nothing of the desktop's window, D-Bus, keyring or player reaches
//! it, not even through another crate.

use std::collections::{HashMap, HashSet};
use std::process::Command;

use serde_json::Value;

/// The crates of the desktop alone, by the start of their names: `keyring`'s Secret Service
/// backend brings `dbus-secret-service`, `dbus` and `libdbus-sys` with it, none of them named like
/// the others.
const WINDOW: [&str; 8] = [
    "gpui",
    "zbus",
    "secret-service",
    "wayland-",
    "libmpv",
    "dbus",
    "libdbus",
    "keyring",
];

#[test]
fn the_core_depends_on_no_window_crate() {
    let cargo = std::env::var("CARGO").unwrap_or_else(|_| "cargo".into());
    let output = Command::new(cargo)
        // Every feature: one behind a flag is still the core's, for whoever turns it on.
        .args([
            "metadata",
            "--format-version",
            "1",
            "--locked",
            "--all-features",
        ])
        .arg("--manifest-path")
        .arg(concat!(env!("CARGO_MANIFEST_DIR"), "/Cargo.toml"))
        .output()
        .unwrap();
    assert!(
        output.status.success(),
        "{}",
        String::from_utf8_lossy(&output.stderr)
    );
    let metadata: Value = serde_json::from_slice(&output.stdout).unwrap();
    let names: HashMap<&str, &str> = metadata["packages"]
        .as_array()
        .unwrap()
        .iter()
        .map(|package| {
            let id = package["id"].as_str().unwrap();
            (id, package["name"].as_str().unwrap())
        })
        .collect();
    let nodes: HashMap<&str, &Value> = metadata["resolve"]["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .map(|node| (node["id"].as_str().unwrap(), node))
        .collect();
    let core = names
        .iter()
        .find(|(_, name)| **name == "bobine-core")
        .map(|(id, _)| *id)
        .unwrap();
    // What the core is built with, on every platform: its dependencies and theirs, not its tests'.
    let mut built = HashSet::new();
    let mut next = vec![core];
    while let Some(id) = next.pop() {
        if !built.insert(id) {
            continue;
        }
        for dep in nodes[id]["deps"].as_array().unwrap() {
            let kinds = dep["dep_kinds"].as_array().unwrap();
            if kinds
                .iter()
                .any(|kind| kind["kind"].as_str() != Some("dev"))
            {
                next.push(dep["pkg"].as_str().unwrap());
            }
        }
    }
    assert!(built.len() > 1, "no dependency of the core was found");
    let window: Vec<&str> = built
        .iter()
        .map(|id| names[id])
        .filter(|name| WINDOW.iter().any(|start| name.starts_with(start)))
        .collect();
    assert!(window.is_empty(), "the core depends on {window:?}");
}
