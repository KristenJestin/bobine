#!/bin/bash
# CI's `android` job, from the repository's root on a GitHub runner (ubuntu, the Android SDK): the
# unit tests (Robolectric, offline), then the debug APK, copied to $APK_OUT/bobine-android.apk.
#   apps/android/ci.sh
set -euo pipefail
started=$SECONDS
android=$(pwd)/apps/android
out=${APK_OUT:?the folder the APK goes to}
log=$(mktemp -d)
mkdir -p "$out"
step() { echo "== $(( SECONDS - started )) s: $*"; }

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

step "the unit tests and the debug APK"
status=0
"$android/gradle.sh" :app:testDebugUnitTest :app:assembleDebug >"$log/gradle.log" 2>&1 || status=$?
for result in "$android"/app/build/test-results/testDebugUnitTest/*.xml; do
  [ -f "$result" ] || continue
  grep -oE 'testcase name="[^"]*"|<failure message="[^"]{0,300}' "$result" || true
done
if [ "$status" -ne 0 ]; then
  grep -E '^e: |error:|FAILED|What went wrong' -A4 "$log/gradle.log" | head -80
  exit "$status"
fi

cp "$android/app/build/outputs/apk/debug/app-debug.apk" "$out/bobine-android.apk"

# The APK is a binary distribution: every library it carries has to be in the notices.
step "every bundled library is in the notices"
"$android/gradle.sh" :app:every_bundled_library_is_in_the_notices
step "done: $out/bobine-android.apk"
