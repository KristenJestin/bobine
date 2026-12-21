#!/bin/sh
# Installs Bobine from a release, for the user, without root (docs/install.md, docs/releases.md):
#   curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/main/install.sh | sh
#   … | sh -s -- --channel beta
#   … | sh -s -- --channel alpha --branch feat/46-packages
#   … | sh -s -- --version 0.3.0-beta.12
# It downloads the release's archive and its SHA-256 sum, checks the sum before anything is
# installed, and runs the archive's own install.sh (`bobine` in ~/.local/bin, the desktop entry
# and the icons under ~/.local/share; PREFIX is passed on to it).
# `BOBINE_RELEASES` names another place of the releases' API (for tests).
# Everything is in `main`, called on the last line: a download cut short runs nothing.
#
# Taken from Flottille's install.sh; what it installs is the archive's install.sh's own work.
set -eu

fail() {
  echo "install.sh: $*" >&2
  exit 1
}

# The API's answer at $1 in the file $2: 0 when it is there, 1 when it is not (404), and a
# failure said as one otherwise, the network's or GitHub's.
read_api() {
  code=$(curl -sSL -o "$2" -w '%{http_code}' -- "$1") || fail "cannot read $1 (is the network up?)"
  case "$code" in
    200) return 0 ;;
    404) return 1 ;;
    *) fail "cannot read $1: GitHub answered $code" ;;
  esac
}

# The archives' addresses in an answer of the API, one per line.
archives() {
  tr ',' '\n' <"$1" | sed -n 's/.*"browser_download_url": *"\([^"]*-linux-x86_64\.tar\.gz\)".*/\1/p'
}

# The published releases' archives in a list of releases of the API, one line each: when its
# release was published, the version and the address. A `tag_name` and `published_at` come before
# a release's `assets` in GitHub's answer, so each address is read with the date of its own
# release: reset at each tag, and empty for a draft (`published_at` null), which is not offered.
# The dates are UTC, all of one shape, so they sort as text.
published() {
  tr ',' '\n' <"$1" | sed -n \
    -e 's/.*"tag_name": *"[^"]*".*/T/p' \
    -e 's/.*"published_at": *"\([^"]*\)".*/P \1/p' \
    -e 's/.*"published_at": *null.*/P/p' \
    -e 's|.*"browser_download_url": *"\([^"]*/bobine-\([^/]*\)-linux-x86_64\.tar\.gz\)".*|U \2 \1|p' |
    awk '$1 == "T" { at = "" } $1 == "P" { at = $2 } $1 == "U" && at != "" { print at, $2, $3 }'
}

# The archive of the beta published last in a list of releases of the API, ties going to the
# higher version.
latest_published() {
  published "$1" | awk '$3 ~ /\/download\/v[0-9.]*-beta\.[0-9]*\// { print }' |
    sort -k 1,1 -k 2,2V | tail -n 1 | cut -d ' ' -f 3
}

# The version of the release an archive's address is of, without its pre-release: `0.4.4` for
# `…/bobine-0.4.4-beta.36-linux-x86_64.tar.gz`.
core_of() {
  name=${1##*/}
  name=${name#bobine-}
  printf '%s' "${name%%-*}"
}

# The beta channel's archive: the latest beta ($1), or the latest stable release ($2) when its
# version is not below it (`0.4.4` is above `0.4.4-beta.36`, so a release is above its own
# betas). Either may be empty.
highest_of() {
  if [ -z "$1" ]; then
    printf '%s' "$2"
    return
  fi
  if [ -z "$2" ]; then
    printf '%s' "$1"
    return
  fi
  top=$(printf '%s\n%s\n' "$(core_of "$1")" "$(core_of "$2")" | sort -V | tail -n 1)
  if [ "$(core_of "$2")" = "$top" ]; then printf '%s' "$2"; else printf '%s' "$1"; fi
}

# The archive of the highest version among the alphas of the branch whose slug is $2, in a list
# of releases: `*-alpha.<slug>.<n>`, the slug whole (`feat-a` is not `feat-a-b`).
highest_alpha() {
  published "$1" | awk -v slug="$2" '{
      v = $2; sub(/^[0-9]+\.[0-9]+\.[0-9]+-alpha\./, "", v)
      if (v != $2 && v ~ /\.[0-9]+$/) { sub(/\.[0-9]+$/, "", v); if (v == slug) print }
    }' | sort -k 2,2V | tail -n 1 | cut -d ' ' -f 3
}

# The versions of the archives in the answer $1, up to five of those nearest the version $2.
close_versions() {
  archives "$1" | sed -n 's|.*/bobine-\([^/]*\)-linux-x86_64\.tar\.gz$|\1|p' |
    {
      cat
      echo "$2"
    } | sort -uV |
    awk -v want="$2" '{ v[NR] = $0; if ($0 == want) at = NR }
      END { from = at - 2; if (from < 1) from = 1
            for (i = from; i < from + 6 && i <= NR; i++) if (i != at) print v[i] }' | head -n 5
}

main() {
  api=${BOBINE_RELEASES:-https://api.github.com/repos/KristenJestin/bobine}
  channel=stable
  branch=
  version=
  chose=
  while [ $# -gt 0 ]; do
    case "$1" in
      --channel | --branch | --version)
        if [ $# -lt 2 ] || [ -z "$2" ]; then
          echo "install.sh: $1 needs a value" >&2
          exit 2
        fi
        case "$1" in
          --channel) channel=$2 chose=1 ;;
          --branch) branch=$2 chose=1 ;;
          --version) version=$2 ;;
        esac
        shift 2
        ;;
      *)
        echo "install.sh: unknown argument $1" >&2
        exit 2
        ;;
    esac
  done

  if [ -n "$version" ] && [ -n "$chose" ]; then
    echo "install.sh: --version names a release of any channel: it goes without --channel and --branch" >&2
    exit 2
  fi
  # Written into an address below: a semantic version, nothing else.
  case "$version" in
    '') ;;
    *[!0-9A-Za-z.-]* | .* | -* | *.. | *-) fail "$version is not a version (X.Y.Z, or X.Y.Z-pre)" ;;
    [0-9]*.[0-9]*.[0-9]*) ;;
    *) fail "$version is not a version (X.Y.Z, or X.Y.Z-pre)" ;;
  esac

  for program in curl tar sha256sum sort uname; do
    command -v "$program" >/dev/null 2>&1 || fail "$program is needed"
  done
  [ "$(uname -s)-$(uname -m)" = Linux-x86_64 ] || fail "there are packages for Linux x86_64 only"

  work=$(mktemp -d)
  trap 'rm -rf "$work"' EXIT
  answer="$work/answer.json"
  if [ -n "$version" ]; then
    name="bobine-$version-linux-x86_64.tar.gz"
    url=
    if read_api "$api/releases/tags/v$version" "$answer"; then
      for found in $(archives "$answer"); do
        case "$found" in */"$name") url=$found ;; esac
      done
    fi
    if [ -z "$url" ]; then
      echo "install.sh: no release $version for Linux x86_64." >&2
      list="$work/list.json"
      if read_api "$api/releases?per_page=100" "$list"; then
        close=$(close_versions "$list" "$version" | tr '\n' ' ')
        [ -z "$close" ] || echo "install.sh: close versions: $close" >&2
      fi
      exit 1
    fi
  else
    case "$channel" in
      stable)
        read_api "$api/releases/latest" "$answer" || fail "there is no stable release yet"
        url=$(archives "$answer" | head -n 1)
        ;;
      beta)
        read_api "$api/releases?per_page=100" "$answer" || fail "cannot read the releases at $api"
        url=$(latest_published "$answer")
        # The betas fill the page of the list, so the stable is asked for apart.
        stable=
        if read_api "$api/releases/latest" "$work/stable.json"; then
          stable=$(archives "$work/stable.json" | head -n 1)
        fi
        url=$(highest_of "$url" "$stable")
        ;;
      alpha)
        [ -n "$branch" ] || fail "the alpha channel needs --branch <name>"
        # Each byte but ASCII letters, digits and dashes is a dash, as CI names the alpha.
        slug=$(printf '%s' "$branch" | LC_ALL=C tr -c 'A-Za-z0-9-' '-')
        # A branch whose alphas are all deleted has none, as one that never had any.
        read_api "$api/releases?per_page=100" "$answer" || : >"$answer"
        url=$(highest_alpha "$answer" "$slug")
        [ -n "$url" ] || fail "there is no alpha release for $branch"
        ;;
      *) fail "the channel is stable, beta or alpha" ;;
    esac
  fi
  [ -n "$url" ] || fail "there is no $channel release for Linux x86_64"
  name=${url##*/}

  curl -fsSL -o "$work/$name" -- "$url" || fail "cannot download $url"
  curl -fsSL -o "$work/$name.sha256" -- "$url.sha256" || fail "cannot download $url.sha256"
  (cd "$work" && sha256sum --check --status "$name.sha256") ||
    fail "the SHA-256 sum of $name is not the one published: nothing was installed"
  tar -xzf "$work/$name" -C "$work"
  folder=${name%.tar.gz}
  [ -x "$work/$folder/install.sh" ] || fail "$name holds no install.sh: nothing was installed"
  "$work/$folder/install.sh"
}

main "$@"
