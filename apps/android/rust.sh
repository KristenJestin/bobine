#!/bin/bash
# What the Gradle build needs to build the Rust core (`crates/bobine-mobile`) for the APK, on a
# GitHub runner: Rust's two Android targets (the app's `abiFilters`) and cargo-ndk, pinned. The
# NDK is the runner's (ANDROID_NDK_LATEST_HOME); `core/build.gradle.kts` builds at API 29, the
# app's minSdk. Run by `ci.sh` and `emulator.sh`.
set -euo pipefail
cargo_ndk=4.1.2
rustup target add aarch64-linux-android x86_64-linux-android
if [ "$(cargo ndk --version 2>/dev/null | awk '{print $2}')" != "$cargo_ndk" ]; then
  cargo install cargo-ndk --version "$cargo_ndk" --locked
fi
