#!/bin/bash
# CI's `android` job, from the repository's root on a GitHub runner (ubuntu, the Android SDK and
# NDK): the Rust core for the phone and the emulator, the unit tests (Robolectric, offline), the
# debug APK, copied to $APK_OUT/bobine-android.apk, and the release APK, unsigned, copied to
# $APK_OUT/unsigned/bobine-<version>-unsigned.apk for CI's `android-sign` job. BOBINE_VERSION is the
# version `tools/version.sh` computed (docs/releases.md, "The Android app"); without it the APK is
# `0.0.0-local`.
#   BOBINE_VERSION=<version> APK_OUT=<folder> apps/android/ci.sh
set -euo pipefail
started=$SECONDS
android=$(pwd)/apps/android
out=${APK_OUT:?the folder the APK goes to}
log=$(mktemp -d)
mkdir -p "$out"
step() { echo "== $(( SECONDS - started )) s: $*"; }

version=${BOBINE_VERSION:-}
gradle_version=()
if [ -n "$version" ]; then
  code=$("$android/version-code.sh" "$version")
  gradle_version=("-Pbobine.version=$version" "-Pbobine.versionCode=$code")
  echo "the APK is $version, versionCode $code"
fi

step "Rust's Android targets and cargo-ndk"
"$android/rust.sh"

# Robolectric loads an `android-all` jar per SDK; resolved as Gradle dependencies before any test
# (`app/build.gradle.kts`), the tests fetch nothing. This is the one step that needs Maven's
# network, so a hiccup of it is retried.
step "the Robolectric jars"
for attempt in 1 2 3; do
  "$android/gradle.sh" :app:fetchRobolectricJars >"$log/robolectric-jars.log" 2>&1 && break
  [ "$attempt" -lt 3 ] || { tail -40 "$log/robolectric-jars.log"; exit 1; }
  echo "attempt $attempt failed, again in 20 s"
  sleep 20
done

step "the core, the unit tests, the debug APK and the release APK"
# A download that failed is tried again; a build that failed on the code is not.
for attempt in 1 2 3; do
  status=0
  "$android/gradle.sh" "${gradle_version[@]}" :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease \
    >"$log/gradle.log" 2>&1 || status=$?
  if [ "$status" -ne 0 ] && [ "$attempt" -lt 3 ] && grep -qE 'Could not (resolve|GET|HEAD|download)' "$log/gradle.log"; then
    echo "attempt $attempt failed on a download, again in 20 s"
    sleep 20
    continue
  fi
  break
done
for result in "$android"/app/build/test-results/testDebugUnitTest/*.xml; do
  [ -f "$result" ] || continue
  grep -oE 'testcase name="[^"]*"|<failure message="[^"]{0,300}' "$result" || true
done
if [ "$status" -ne 0 ]; then
  grep -E '^e: |error:|FAILED|What went wrong' -A4 "$log/gradle.log" | head -80
  exit "$status"
fi

cp "$android/app/build/outputs/apk/debug/app-debug.apk" "$out/bobine-android.apk"
mkdir -p "$out/unsigned"
cp "$android/app/build/outputs/apk/release/app-release-unsigned.apk" "$out/unsigned/bobine-${version:-0.0.0-local}-unsigned.apk"

# The APK is a binary distribution: every library it carries has to be in the notices.
step "every bundled library is in the notices"
"$android/gradle.sh" :app:every_bundled_library_is_in_the_notices
step "done: $out/bobine-android.apk"
