#!/bin/bash
# Gradle for the Android app, without a wrapper: the distribution is downloaded once into a cache
# folder (what a wrapper does) and run with a JDK 17 or 21 (JAVA_HOME_17_X64 on a GitHub runner,
# Android Studio's own on a desktop).
# Usage: apps/android/gradle.sh <tasks…>
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
version=8.13
# The sum Gradle publishes for gradle-$version-bin.zip: a download that does not match is refused.
sha256=20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78
cache=${XDG_CACHE_HOME:-$HOME/.cache}/bobine-android
gradle=$cache/gradle-$version/bin/gradle
if [ ! -x "$gradle" ]; then
  mkdir -p "$cache"
  curl -fsSL -o "$cache/gradle.zip" "https://services.gradle.org/distributions/gradle-$version-bin.zip"
  if ! echo "$sha256  $cache/gradle.zip" | sha256sum -c --status -; then
    rm -f "$cache/gradle.zip"
    echo "gradle-$version-bin.zip does not match its pinned sha256: refused." >&2
    exit 1
  fi
  (cd "$cache" && unzip -q -o gradle.zip && rm gradle.zip)
fi
for candidate in "${JAVA_HOME_17_X64:-}" "${JAVA_HOME_21_X64:-}" /opt/android-studio/jbr \
  "$HOME/android-studio/jbr" "${JAVA_HOME:-}"; do
  if [ -n "$candidate" ] && [ -x "$candidate/bin/java" ]; then
    export JAVA_HOME=$candidate
    break
  fi
done
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$HOME/Android/Sdk" ]; then
  export ANDROID_HOME=$HOME/Android/Sdk
fi
cd "$here"
exec "$gradle" --no-daemon --console=plain "$@"
