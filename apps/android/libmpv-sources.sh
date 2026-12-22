#!/bin/bash
# The corresponding source of the libmpv the APK carries (THIRD-PARTY-NOTICES.md, GPLv3 §6): the
# AAR `dev.jdtech.mpv:libmpv` of `app/build.gradle.kts` is built by libmpv-android's scripts, which
# take each component from its upstream at the version `buildscripts/include/depinfo.sh` pins.
# This takes the same sources the same way, at the same tags, and packs each as an archive into
# <folder>, with SOURCES.md (what each archive is: upstream, tag, commit) and SHA256SUMS. The
# workflow `libmpv-sources.yml` publishes them as the release `sources-libmpv-<version>`
# (docs/releases.md).
#   apps/android/libmpv-sources.sh <folder>
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:?the folder the archives go to}
fail() { echo "libmpv-sources.sh: $*" >&2; exit 1; }

version=$(sed -n 's/.*"dev\.jdtech\.mpv:libmpv:\([^"]*\)".*/\1/p' "$here/app/build.gradle.kts")
[ -n "$version" ] || fail "no dev.jdtech.mpv:libmpv in app/build.gradle.kts"
# The commit of libmpv-android's tag the AAR was built from, as the notices name it. A tag can
# move; a commit cannot: a bump of the AAR changes this line and the notices together.
case "$version" in
  1.0.0) commit=fcf6745703dc1265bca88f12fee8fc355ddf251e ;;
  *) fail "libmpv $version: name its libmpv-android commit here and in THIRD-PARTY-NOTICES.md" ;;
esac

mkdir -p "$out"
[ -z "$(ls -A "$out")" ] || fail "$out is not empty"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/src"
{
  echo "# Sources of libmpv $version for Android"
  echo
  echo "The corresponding source of the libraries Bobine's Android app carries from the AAR"
  echo "\`dev.jdtech.mpv:libmpv:$version\` (THIRD-PARTY-NOTICES.md): libmpv-android at commit"
  echo "\`$commit\` (its build scripts and JNI glue), and every component at the tag its"
  echo "\`buildscripts/include/depinfo.sh\` pins, taken the way its \`download-deps.sh\` takes it."
  echo "A git archive holds the tag's tree with its submodules, without \`.git\`."
  echo
  echo "| Archive | Upstream | Tag or file | Commit |"
  echo "|---|---|---|---|"
} >"$out/SOURCES.md"

# A git tag of an upstream, cloned the way download-deps.sh does, packed without its history.
# Usage: from_git <name> <version> <url> <tag> [--recurse-submodules]
from_git() {
  local name=$1 at=$2 url=$3 tag=$4 dir="$work/src/$1-$2"
  git clone --quiet --depth 1 --branch "$tag" ${5:+"$5"} "$url" "$dir"
  local head
  head=$(git -C "$dir" rev-parse HEAD)
  tar --exclude-vcs -czf "$out/$name-$at.tar.gz" -C "$work/src" "$name-$at"
  echo "| \`$name-$at.tar.gz\` | $url | \`$tag\` | \`$head\` |" >>"$out/SOURCES.md"
  rm -rf "$dir"
}

# A release archive of an upstream, kept as it was downloaded.
# Usage: from_url <name> <version> <url>
from_url() {
  curl -fsSL -o "$out/$1-$2.tar.gz" "$3"
  echo "| \`$1-$2.tar.gz\` | $3 | the file | |" >>"$out/SOURCES.md"
}

android=https://github.com/jarnedemeulemeester/libmpv-android.git
git clone --quiet --depth 1 --branch "v$version" "$android" "$work/libmpv-android"
head=$(git -C "$work/libmpv-android" rev-parse HEAD)
[ "$head" = "$commit" ] || fail "libmpv-android's tag v$version is $head now, not $commit"
depinfo="$work/libmpv-android/buildscripts/include/depinfo.sh"
v() {
  local value
  value=$(sed -n "s/^v_$1=//p" "$depinfo")
  [ -n "$value" ] || fail "no v_$1 in depinfo.sh"
  printf '%s' "$value"
}

from_git libmpv-android "$version" "$android" "v$version"
from_git mbedtls "$(v mbedtls)" https://github.com/Mbed-TLS/mbedtls.git "v$(v mbedtls)" --recurse-submodules
from_git dav1d "$(v dav1d)" https://code.videolan.org/videolan/dav1d.git "$(v dav1d)"
from_git ffmpeg "$(v ffmpeg)" https://github.com/FFmpeg/FFmpeg.git "n$(v ffmpeg)"
freetype=$(v freetype)
from_git freetype "${freetype//-/.}" https://gitlab.freedesktop.org/freetype/freetype.git "VER-$freetype"
from_git fribidi "$(v fribidi)" https://github.com/fribidi/fribidi.git "v$(v fribidi)"
from_git harfbuzz "$(v harfbuzz)" https://github.com/harfbuzz/harfbuzz.git "$(v harfbuzz)"
unibreak=$(v libunibreak)
from_url libunibreak "${unibreak//_/.}" \
  "https://github.com/adah1972/libunibreak/releases/download/libunibreak_$unibreak/libunibreak-${unibreak//_/.}.tar.gz"
from_git libxml2 "$(v libxml2)" https://gitlab.gnome.org/GNOME/libxml2.git "v$(v libxml2)"
from_git fontconfig "$(v fontconfig)" https://gitlab.freedesktop.org/fontconfig/fontconfig.git "$(v fontconfig)"
from_git libass "$(v libass)" https://github.com/libass/libass.git "$(v libass)"
from_url lua "$(v lua)" "https://www.lua.org/ftp/lua-$(v lua).tar.gz"
from_git libplacebo "$(v libplacebo)" https://code.videolan.org/videolan/libplacebo.git "v$(v libplacebo)" --recurse-submodules
from_git mpv "$(v mpv)" https://github.com/mpv-player/mpv.git "v$(v mpv)"

(cd "$out" && sha256sum -- *.tar.gz >SHA256SUMS)
ls -l "$out"
[ -z "${GITHUB_OUTPUT:-}" ] || echo "version=$version" >>"$GITHUB_OUTPUT"
