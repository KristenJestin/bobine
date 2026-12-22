#!/usr/bin/env bash
# Tests the release scripts (docs/releases.md) on throwaway git repositories: the version a build
# gets (tools/version.sh), the release notes (tools/changelog.sh, with a `gh` standing for
# GitHub's API), the shape check's reminder of a `Note:` line (.github/scripts/pr-note.sh), and
# the root install.sh against releases served from files, and the Android app's versionCode
# (apps/android/version-code.sh). Nothing here reaches GitHub, builds or installs anything outside
# temporary folders.
#
#   tools/test-release.sh            every scenario
#   tools/test-release.sh <name>...  those scenarios only
# The scenarios are called by name, from the list at the end.
# shellcheck disable=SC2329
set -uo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# None of the machine's git settings, and a fixed author.
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=Test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=Test GIT_COMMITTER_EMAIL=test@example.invalid

failures=0
current=
fail() {
  echo "FAIL: $current: $*" >&2
  failures=$((failures + 1))
}
# expect <what> <wanted> <got>
expect() { [ "$2" = "$3" ] || fail "$1: wanted '$2', got '$3'"; }
# expect_in <what> <needle> <haystack>
expect_in() { [[ $3 == *"$2"* ]] || fail "$1: '$2' is not in: $3"; }
# expect_not_in <what> <needle> <haystack>
expect_not_in() { [[ $3 != *"$2"* ]] || fail "$1: '$2' should not be in: $3"; }

# A fresh repository on `main`, made the current folder, with a `gh` that answers from files.
repo() {
  dir=$(mktemp -d "$work/repo.XXXXXX")
  cd "$dir" || exit 1
  git init --quiet --initial-branch=main
  mkdir -p .fake/bin .fake/prs
  # `gh api repos/{owner}/{repo}/pulls/<n> --jq <expression>`: the author's association on a
  # line, then the description; a failure for a pull request marked unreadable.
  cat >.fake/bin/gh <<'EOF'
#!/bin/sh
[ "$1" = api ] && [ "$3" = --jq ] || exit 2
prs=$(dirname "$0")/../prs n=${2##*/}
[ ! -e "$prs/$n.unreadable" ] || exit 1
cat "$prs/$n.association" 2>/dev/null || echo OWNER
cat "$prs/$n" 2>/dev/null || true
EOF
  chmod 755 .fake/bin/gh
  printf '.fake/\n' >.git/info/exclude
}
# commit <subject> [<body>]
commit() {
  if [ $# -gt 1 ]; then
    git commit --quiet --allow-empty -m "$1" -m "$2"
  else
    git commit --quiet --allow-empty -m "$1"
  fi
}
# pr <number> <description> [<association>]
pr() {
  printf '%s\n' "$2" >".fake/prs/$1"
  if [ $# -gt 2 ]; then printf '%s\n' "$3" >".fake/prs/$1.association"; fi
}
version() { "$root/tools/version.sh" "$@"; }
changelog() { PATH="$PWD/.fake/bin:$PATH" "$root/tools/changelog.sh" "$@"; }
# above <a> <b>: a is a higher version than b.
above() { [ "$1" != "$2" ] && [ "$(printf '%s\n%s\n' "$1" "$2" | sort -V | tail -n 1)" = "$1" ]; }

# --- tools/version.sh ---------------------------------------------------------------------------

version_counts_feat_and_fix_since_the_last_tag() {
  repo
  commit "chore(repo): lay the base"
  commit "feat(gui): an old feature"
  git tag v0.2.0
  git switch --quiet -c dev
  commit "docs(repo): a word"
  expect "nothing that bumps is the next patch" 0.2.1-beta.1 "$(version beta)"
  commit "fix(player): a fix"
  expect "a fix moves the patch" 0.2.1-beta.2 "$(version beta)"
  # A pre-release tag is not a release to count from.
  git tag v0.2.1-beta.2
  commit "feat(library): a feature"
  expect "a feature moves the minor in 0.x" 0.3.0-beta.3 "$(version beta)"
  commit "fix(jellyfin): another fix"
  expect "the stable is the beta without its pre-release" 0.3.0 "$(version stable)"
  expect "the beta counts every commit since the tag" 0.3.0-beta.4 "$(version beta)"
  commit "refactor(provider)!: a breaking change"
  expect "a breaking change moves the minor before 1.0" 0.3.0-beta.5 "$(version beta)"
}

a_breaking_change_moves_the_major_from_1_0() {
  repo
  commit "chore(repo): lay the base"
  git tag v1.4.2
  commit "fix(player): a fix"
  expect "a fix moves the patch" 1.4.3 "$(version stable)"
  commit "feat(gui): a feature"
  expect "a feature moves the minor" 1.5.0 "$(version stable)"
  commit "fix(gui): it changes the files" "BREAKING CHANGE: the settings file is read differently"
  expect "a BREAKING CHANGE footer moves the major" 2.0.0 "$(version stable)"
}

without_a_release_the_versions_count_from_0_0_0() {
  repo
  commit "chore(repo): lay the base"
  commit "fix(gui): a fix"
  expect "from 0.0.0 and the first commit" 0.0.1-beta.2 "$(version beta)"
}

a_rerun_on_main_after_the_release_publishes_nothing() {
  repo
  commit "feat(gui): a feature"
  git tag v0.3.0
  local status=0
  out=$(version stable 2>&1) || status=$?
  expect "nothing since the release exits 3" 3 "$status"
  expect_in "it says why" "nothing to release since v0.3.0" "$out"
}

release_as_raises_the_minor() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  git switch --quiet -c dev
  commit "fix(player): a fix" "Release-As: 0.5.0"
  expect "Release-As sets the next version" 0.5.0-beta.1 "$(version beta)"
  commit "feat(gui): a feature"
  expect "the betas after it keep it" 0.5.0-beta.2 "$(version beta)"
  commit "fix(gui): one more" "Release-As: 0.6.0"
  expect "a later one replaces it" 0.6.0 "$(version stable)"
  git tag v0.6.0
  commit "fix(gui): after the release"
  expect "it is forgotten once released" 0.6.1-beta.1 "$(version beta)"
}

release_as_below_the_computed_version_fails() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  commit "feat(gui): a feature" "Release-As: 0.2.5"
  local sha status=0
  sha=$(git rev-parse HEAD)
  out=$(version beta 2>&1) || status=$?
  expect "a value below the computed one exits 1" 1 "$status"
  expect_in "it names the commit" "$sha" "$out"
  expect_in "it says the computed version" "below the computed 0.3.0" "$out"
  repo
  commit "fix(gui): a fix" "Release-As: 1.0"
  status=0
  out=$(version beta 2>&1) || status=$?
  expect "a value that is not X.Y.Z exits 1" 1 "$status"
  expect_in "it says what is wrong" "which is not X.Y.Z" "$out"
}

# A squash in dev cannot be rewritten: a wrong Release-As (not X.Y.Z, below the computed version,
# or too high) is corrected by a later commit's, which replaces it (docs/releases.md).
a_later_release_as_replaces_a_wrong_one() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  git switch --quiet -c dev
  commit "feat(gui): a feature" "Release-As: 1.0"
  local status=0
  version beta >/dev/null 2>&1 || status=$?
  expect "the wrong one fails the build" 1 "$status"
  commit "chore(repo): correct the version" "Release-As: 0.4.0"
  expect "not X.Y.Z, replaced" 0.4.0-beta.2 "$(version beta)"
  commit "fix(gui): a fix" "Release-As: 0.1.0"
  status=0
  version beta >/dev/null 2>&1 || status=$?
  expect "below the computed one fails the build" 1 "$status"
  commit "chore(repo): correct the version again" "Release-As: 0.3.0"
  expect "below, replaced" 0.3.0-beta.4 "$(version beta)"
  commit "fix(gui): a typo" "Release-As: 3.0.0"
  expect "too high is taken" 3.0.0-beta.5 "$(version beta)"
  commit "chore(repo): undo the typo" "Release-As: 0.3.0"
  expect "too high, replaced" 0.3.0-beta.6 "$(version beta)"
}

# A Release-As that went below the version of betas already published, then a release at the
# lower version: the count restarts, and the betas would be named again. A tag is never reused
# (releases are immutable), so `publish` would skip them with a notice and they would be silently
# missing: the build is refused instead, with the way out (docs/releases.md). The wrong value
# itself stays correctable, whatever was published under it.
a_release_as_below_an_existing_prerelease_is_refused() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  git switch --quiet -c dev
  commit "feat(gui): a feature" "Release-As: 0.4.0"
  expect "the first beta" 0.4.0-beta.1 "$(version beta)"
  git tag v0.4.0-beta.1
  commit "fix(gui): a fix"
  git tag v0.4.0-beta.2
  commit "fix(gui): another fix"
  expect "the third beta" 0.4.0-beta.3 "$(version beta)"
  git tag v0.4.0-beta.3
  commit "chore(repo): lower the version" "Release-As: 0.3.0"
  expect "the lowering itself is accepted: no tag is named twice" 0.3.0-beta.4 "$(version beta)"
  git tag v0.3.0-beta.4
  expect "a run again of the same commit is not a collision" 0.3.0-beta.4 "$(version beta)"
  git tag v0.3.0
  commit "feat(gui): after the release"
  local status=0 out
  out=$(version beta 2>&1) || status=$?
  expect "the beta that would reuse a published tag exits 1" 1 "$status"
  expect_in "it names the tag" "v0.4.0-beta.1" "$out"
  expect_in "it gives the way out" "Release-As" "$out"
  expect "it prints no version" "" "$(version beta 2>/dev/null)"
  commit "chore(repo): move above it" "Release-As: 0.4.1"
  expect "a later Release-As above it moves on" 0.4.1-beta.2 "$(version beta)"
}

alpha_names_its_branch() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  git switch --quiet -c dev
  commit "fix(gui): on dev"
  git switch --quiet -c feat/46-packages_and.more
  commit "feat(player): on the branch"
  commit "test(player): more"
  expect "each byte but letters, digits and dashes is a dash" \
    0.3.0-alpha.feat-46-packages-and-more.3 "$(version alpha)"
  expect "the branch can be named" \
    0.3.0-alpha.fix-9-x.3 "$(version alpha --branch fix/9-x)"
  expect "a commit can be named" \
    0.3.0-alpha.feat-46-packages-and-more.2 "$(version alpha --at HEAD^)"
}

# Bobine's own history when the release scripts changed: v0.2.0 is a merge commit on main that
# dev does not hold, and dev published v0.2.1-beta.25 numbered by the workflow's run. The first
# beta computed from the commits must be above it, and stay so once main is recorded in dev.
the_next_beta_is_above_the_last_published_one() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.0.0
  git switch --quiet -c dev
  commit "feat(gui): the window"
  git switch --quiet main
  git merge --quiet --no-ff -m "Merge pull request #105 from KristenJestin/dev" dev
  git tag v0.1.0
  git switch --quiet dev
  commit "feat(player): the player"
  git switch --quiet main
  git merge --quiet --no-ff -m "Merge pull request #143 from KristenJestin/dev" dev
  git tag v0.2.0
  git switch --quiet dev
  commit "docs(repo): license the project (#144)"
  git tag v0.2.1-beta.24
  commit "fix(repo): run the install test's stand-in as a shell copy (#157)"
  git tag v0.2.1-beta.25
  commit "feat(android): prove libmpv playback and subtitles on a phone (#150)"
  commit "ci(repo): ship versions the way Flottille does (#155)"
  local next
  next=$(version beta)
  expect "the first computed beta" 0.3.0-beta.4 "$next"
  above "$next" 0.2.1-beta.25 || fail "$next is not above 0.2.1-beta.25"
  # Once, before the first fast-forward release: main's history recorded in dev by a merge.
  git merge --quiet --no-ff -m "chore(repo): record the 0.2.0 release in dev's history" main
  commit "fix(gui): after the record"
  next=$(version beta)
  expect "the record counts as one commit of dev" 0.3.0-beta.6 "$next"
  above "$next" 0.2.1-beta.25 || fail "$next is not above 0.2.1-beta.25"
  git merge-base --is-ancestor main dev || fail "main is not an ancestor of dev after the record"
  # The fast-forward release, then the next beta counts from it.
  git switch --quiet main
  git merge --quiet --ff-only dev
  expect "main releases the beta's version" 0.3.0 "$(version stable)"
  git tag v0.3.0
  git switch --quiet dev
  commit "fix(player): after the release"
  expect "the first beta after a release" 0.3.1-beta.1 "$(version beta)"
}

an_unknown_channel_is_refused() {
  repo
  commit "chore(repo): lay the base"
  local status=0
  version nightly >/dev/null 2>&1 || status=$?
  expect "exit 2" 2 "$status"
}

# --- tools/changelog.sh -------------------------------------------------------------------------

changelog_groups_notes_by_area() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  commit "fix(player): the sound comes back after a pause (#10)"
  pr 10 $'Something.\n\nNote: The sound comes back after a pause.\n\nCloses #9'
  commit "feat(gui): a dark theme (#11)"
  pr 11 $'Note: Choose a dark theme in Settings.'
  commit "feat(player): skip the intro (#12)"
  pr 12 $'Note: Skip the intro of an episode.\r\n'
  commit "feat(search): search everything (#13)"
  pr 13 'Note: Find a film by its actors.'
  commit "feat(android): the phone (#14)"
  pr 14 'Note: Watch on a phone.'
  commit "feat(repo): something else (#15)"
  pr 15 'Note: Something else.'
  commit "ci(ci): faster (#16)"
  commit "feat(gui): without a note (#17)"
  pr 17 'No note here.'
  local out
  out=$(changelog --at HEAD) || fail "changelog.sh failed"
  local wanted
  wanted=$(
    cat <<'EOF'
### Playback

- Skip the intro of an episode. (#12)

### Library

- Find a film by its actors. (#13)

### Window

- Choose a dark theme in Settings. (#11)

### Android

- Watch on a phone. (#14)

### Other

- Something else. (#15)

### Fixed

- The sound comes back after a pause. (#10)

### All changes

#### Features

- **gui**: a dark theme (#11)
- **player**: skip the intro (#12)
- **search**: search everything (#13)
- **android**: the phone (#14)
- **repo**: something else (#15)
- **gui**: without a note (#17)

#### Fixes

- **player**: the sound comes back after a pause (#10)

#### Other changes

- **ci**: faster (#16)
EOF
  )
  expect "the notes by area, the fixes last, then every subject" "$wanted" "$out"
}

changelog_fails_when_a_note_cannot_be_read() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  commit "feat(gui): a feature (#21)"
  touch .fake/prs/21.unreadable
  local status=0 out
  out=$(changelog --at HEAD 2>&1) || status=$?
  [ "$status" != 0 ] || fail "it succeeded without the note of #21"
  expect_in "it names the pull request" "#21 could not be read" "$out"
}

a_note_from_an_outside_author_is_not_used() {
  repo
  commit "chore(repo): lay the base"
  git tag v0.2.0
  commit "feat(gui): a feature (#22)"
  pr 22 'Note: Something written by someone else.' CONTRIBUTOR
  local out
  out=$(changelog --at HEAD)
  expect_not_in "the note" "Something written" "$out"
  expect_in "the subject stays in the raw list" "- **gui**: a feature (#22)" "$out"
}

the_changelog_of_a_beta_counts_from_the_last_release() {
  repo
  commit "feat(gui): released already (#1)"
  pr 1 'Note: Released already.'
  git tag v0.2.0
  commit "fix(gui): new (#2)"
  pr 2 'Note: New.'
  local out
  out=$(changelog --at HEAD)
  expect_not_in "what the release held" "Released already" "$out"
  expect_in "what came after it" "- New. (#2)" "$out"
}

# --- .github/scripts/pr-note.sh -----------------------------------------------------------------

note_check() { # <title> <changed> <body>
  TITLE=$1 CHANGED=$2 BODY=$3 bash "$root/.github/scripts/pr-note.sh"
}

the_shape_check_warns_on_a_feature_without_a_note() {
  local out
  out=$(note_check "feat(gui): a thing" "src/shell.rs" "Closes #1")
  expect_in "a feature of the product without a note" "::warning" "$out"
  out=$(note_check "fix(player): a thing" "apps/android/app/x.kt" "Closes #1")
  expect_in "a fix of the app without a note" "::warning" "$out"
  out=$(note_check "feat(gui): a thing" "src/shell.rs" $'Note: Do a thing.\r\nCloses #1')
  expect "a note" "" "$out"
  out=$(note_check "ci(ci): a thing" "src/shell.rs" "")
  expect "not a feature nor a fix" "" "$out"
  out=$(note_check "fix(gui): a test" $'tests/version.rs\nsrc/fake.rs' "")
  expect "the tests and the fakes are not the product" "" "$out"
  out=$(note_check $'feat(gui): x\n::error::injected' "src/a.rs" "")
  expect_not_in "the title is never echoed" "injected" "$out"
}

# --- .github/scripts/release-tag.sh -------------------------------------------------------------

# release_check <event> <branch> <channel> <version> [<tag>]: the status of the check `publish`
# runs before writing anything.
release_check() {
  EVENT_NAME=$1 BRANCH=$2 CHANNEL=$3 VERSION=$4 TAG=${5:-v$4} \
    bash "$root/.github/scripts/release-tag.sh" >/dev/null 2>&1
}
# accepted <what> <args>... / refused <what> <args>...
accepted() {
  local what=$1
  shift
  release_check "$@" || fail "$what was refused: $*"
}
refused() {
  local what=$1
  shift
  ! release_check "$@" || fail "$what was published: $*"
}

publish_takes_only_the_shape_its_event_gives() {
  accepted "a beta on a push to dev" push dev beta 0.3.0-beta.7
  accepted "a release on a push to main" push main stable 0.3.0
  accepted "a release when Release starts the run on main" workflow_dispatch main stable 1.0.0
  accepted "an alpha of its branch" pull_request feat/46-packages alpha 0.3.0-alpha.feat-46-packages.2
  accepted "an alpha of a fix" pull_request fix/9-X alpha 0.2.1-alpha.fix-9-X.12
  # A broken version.sh on a branch: what it computes is not what the event publishes.
  refused "a stable from a pull request" pull_request feat/46-packages alpha 0.3.0
  refused "a stable called alpha" pull_request feat/46-packages stable 0.3.0
  refused "a beta from a pull request" pull_request feat/46-packages alpha 0.3.0-beta.7
  refused "another branch's alpha" pull_request feat/46-packages alpha 0.3.0-alpha.feat-47-x.2
  refused "an alpha whose slug is longer" pull_request feat/46 alpha 0.3.0-alpha.feat-46-packages.2
  refused "an alpha of a branch with a dot" pull_request feat/a.b alpha 0.3.0-alpha.feat-a-b.1
  refused "an alpha of a branch that is not feat or fix" pull_request ci/155-x alpha 0.3.0-alpha.ci-155-x.1
  refused "a stable from dev" push dev stable 0.3.0
  refused "a stable called beta on dev" push dev beta 0.3.0
  refused "an alpha on dev" push dev beta 0.3.0-alpha.dev.3
  refused "a beta zero" push dev beta 0.3.0-beta.0
  refused "a beta on main" push main stable 0.3.0-beta.7
  refused "a stable called beta on main" push main beta 0.3.0
  refused "a run started by hand elsewhere" workflow_dispatch dev beta 0.3.0-beta.7
  refused "a push to another branch" push feat/46-packages alpha 0.3.0-alpha.feat-46-packages.2
  refused "a leading zero" push main stable 0.03.0
  refused "something after it" push main stable "0.3.0 extra"
  refused "a line after it" push main stable $'0.3.0\n0.2.0'
  refused "a tag that is not the version" push main stable 0.3.0 v0.2.0
  refused "a tag without its v" push main stable 0.3.0 0.3.0
  refused "an empty version" push dev beta ""
}

# job_of <workflow> <job>: the lines of one job of a workflow, from its name to the next job's.
job_of() {
  awk -v job="  $2:" '
    $0 == job { on = 1; next }
    on && /^  [A-Za-z0-9_-]+:/ { exit }
    on { print }
  ' "$1"
}

# `publish` holds the write token. On a pull request the code of the branch is not trusted, and
# the merge commit GitHub checks out holds it: the checker is taken from the commit the pull
# request is based on, which is already merged, and run in a step that is given no token.
the_pull_request_checker_comes_from_the_base() {
  local publish checkout
  publish=$(job_of "$root/.github/workflows/ci.yml" publish)
  [ -n "$publish" ] || fail "no publish job in ci.yml"
  # The step that checks `release-tag.sh` out: from its `uses` to the next step.
  checkout=$(awk '
    /^      - / { if (on) exit; on = 0 }
    /uses: actions\/checkout/ { on = 1 }
    on { print }
  ' <<<"$publish")
  expect_in "the checker is the one checked out" "release-tag.sh" "$checkout"
  # shellcheck disable=SC2016
  expect_in "it is taken from the pull request's base" 'ref: ${{ github.event.pull_request.base.sha ||' "$checkout"
  # A push or a run started by hand has no base: the commit the run is on, already merged.
  expect_in "a push has its own commit" 'github.sha }}' "$checkout"
  # The step that runs it is given no token.
  local checker
  checker=$(awk '
    /^      - / { if (on) exit; on = 0 }
    /name: The version has the shape/ { on = 1 }
    on { print }
  ' <<<"$publish")
  expect_in "the step is the checker's" "release-tag.sh" "$checker"
  expect_not_in "the checker's step has no token" "TOKEN" "$checker"
}

# --- .github/workflows/alpha-cleanup.yml -------------------------------------------------------

# step_script <workflow> <job> <step>: the `run:` of a step, as the runner would write it to a file.
step_script() {
  job_of "$1" "$2" | awk -v step="- name: $3" '
    index($0, step) { on = 1; next }
    on == 1 && /run: \|$/ { on = 2; next }
    on == 2 && /^          / { sub(/^          /, ""); print; next }
    on == 2 && /^ *$/ { print ""; next }
    on == 2 { exit }
  '
}

# The sweep's script run against a fake `gh`, which leaves what it deleted in $sweep_deleted. The
# answers about a branch are a file, one answer a line, one line used per ask (the last one stays):
# `404`, `200` or `502`.
sweep_dir=
sweep_deleted=
sweep_setup() { # <release>...
  sweep_dir=$(mktemp -d "$work/sweep.XXXXXX")
  mkdir -p "$sweep_dir/bin" "$sweep_dir/tmp"
  printf '%s\n' "$@" >"$sweep_dir/releases"
  cat >"$sweep_dir/bin/gh" <<'FAKE'
#!/bin/sh
here=$(dirname "$0")/..
case "$1 $2" in
  "release list") cat "$here/releases" ;;
  "release delete") echo "$3" >>"$here/deleted" ;;
  "api repos/"*)
    file=$here/answers.$(echo "${2#*/branches/}" | tr / _)
    [ -f "$file" ] || { echo "gh: no answer (HTTP 502)" >&2; exit 1; }
    answer=$(head -n 1 "$file")
    [ "$(wc -l <"$file")" -le 1 ] || sed -i 1d "$file"
    case $answer in
      200) exit 0 ;;
      404) echo "gh: Not Found (HTTP 404)" >&2; exit 1 ;;
      *) echo "gh: Bad Gateway (HTTP 502)" >&2; exit 1 ;;
    esac
    ;;
  *) exit 2 ;;
esac
FAKE
  chmod 755 "$sweep_dir/bin/gh"
}
answers() { # <branch> <answer>...
  local branch=$1
  shift
  printf '%s\n' "$@" >"$sweep_dir/answers.${branch//\//_}"
}
sweep() {
  step_script "$root/.github/workflows/alpha-cleanup.yml" sweep \
    "Delete the alphas of branches that no longer exist" >"$sweep_dir/script"
  [ -s "$sweep_dir/script" ] || fail "the sweep's script was not found in alpha-cleanup.yml"
  local status=0
  PATH="$sweep_dir/bin:$PATH" GITHUB_REPOSITORY=owner/repo RUNNER_TEMP="$sweep_dir/tmp" \
    PAUSE=0 RECHECK_PAUSE=0 MAX_DELETIONS=30 bash -e "$sweep_dir/script" >"$sweep_dir/out" 2>&1 || status=$?
  sweep_deleted=$(cat "$sweep_dir/deleted" 2>/dev/null || true)
  return "$status"
}

# GitHub answers 404 for a branch that exists now and then: its alphas are not deleted on one.
sweep_keeps_alphas_when_the_branch_answers_once() {
  sweep_setup v0.3.0-alpha.feat-a.1 v0.3.0-alpha.feat-a.2 v0.3.0-alpha.fix-b.1 \
    v0.3.0-alpha.feat-c.1 v0.3.0-beta.4 v0.3.0
  answers feat/a 404 200
  answers fix/b 404 404
  answers feat/c 200
  sweep || fail "the sweep failed: $(cat "$sweep_dir/out")"
  expect "only the branch that answered 404 twice loses its alphas" v0.3.0-alpha.fix-b.1 "$sweep_deleted"
}

sweep_deletes_nothing_when_the_second_answer_is_an_error() {
  sweep_setup v0.3.0-alpha.feat-a.1 v0.3.0-alpha.fix-b.1
  answers feat/a 404 502
  answers fix/b 404 404
  local status=0
  sweep || status=$?
  [ "$status" != 0 ] || fail "the sweep succeeded on an error of the API"
  expect "nothing is deleted after an error" "" "$sweep_deleted"
}

# `forget` and `sweep` in one group: two at once would delete the same release twice.
forget_and_sweep_share_one_concurrency_group() {
  local forget in_sweep
  forget=$(job_of "$root/.github/workflows/alpha-cleanup.yml" forget | sed -n 's/^ *group: //p')
  in_sweep=$(job_of "$root/.github/workflows/alpha-cleanup.yml" sweep | sed -n 's/^ *group: //p')
  [ -n "$forget" ] || fail "forget has no concurrency group"
  expect "the same group" "$forget" "$in_sweep"
}

# --- install.sh (the root one, which downloads a release) ---------------------------------------

# A release of a fake `bobine` that says its version, served by a local HTTP server standing for
# GitHub: the API's answers under <releases>/api/ and the files under <releases>/download/<tag>/.
# The list of releases is the folder `api/releases/` (its index.html), whatever the query.
publish() { # <version> <published_at> [prerelease]
  local version=$1 tag=v$1 name=bobine-$1-linux-x86_64
  local stage=$work/stage.$version
  mkdir -p "$stage" "$releases/download/$tag" "$releases/api/releases/tags"
  printf '#!/bin/sh\necho "bobine %s (test)"\n' "$version" >"$stage/bin"
  chmod 755 "$stage/bin"
  "$root/tools/package.sh" "$version" "$stage/bin" "$releases/download/$tag" >/dev/null
  local asset="$served/download/$tag/$name.tar.gz"
  local entry="{\"tag_name\": \"$tag\", \"prerelease\": ${3:-false}, \"published_at\": \"$2\", \"assets\": [{\"browser_download_url\": \"$asset\"}, {\"browser_download_url\": \"$asset.sha256\"}]}"
  printf '%s\n' "$entry" >"$releases/api/releases/tags/$tag"
  printf '%s\n' "$entry" >>"$releases/entries"
  if [ "${3:-false}" = false ]; then printf '%s\n' "$entry" >"$releases/api/releases/latest"; fi
  # Newest first, as GitHub gives it.
  {
    printf '['
    tac "$releases/entries" | paste -sd ','
    printf ']\n'
  } >"$releases/api/releases/index.html"
}
fresh_releases() {
  releases=$(mktemp -d "$work/srv/releases.XXXXXX")
  served="http://127.0.0.1:$port/${releases##*/}"
  : >"$releases/entries"
}
install_release() { # <home> <args>...
  local home=$1
  shift
  mkdir -p "$home"
  env -u PREFIX HOME="$home" BOBINE_RELEASES="$served/api" sh "$root/install.sh" "$@"
}

install_sh_installs_each_channel_and_an_exact_version() {
  fresh_releases
  publish 0.2.0 2026-10-18T17:59:24Z
  publish 0.3.0-beta.4 2026-12-22T10:00:00Z true
  publish 0.3.0-alpha.feat-46-packages.2 2026-12-22T11:00:00Z true
  publish 0.3.0-alpha.feat-46-packages.10 2026-12-22T12:00:00Z true
  publish 0.3.0-alpha.feat-46-packages-b.11 2026-12-22T13:00:00Z true
  local out
  out=$(install_release "$work/h1" 2>&1) || fail "stable: $out"
  expect_in "stable takes the latest release" "bobine 0.2.0 (test)" "$out"
  out=$(install_release "$work/h2" --channel beta 2>&1) || fail "beta: $out"
  expect_in "beta takes the latest beta" "bobine 0.3.0-beta.4 (test)" "$out"
  out=$(install_release "$work/h3" --channel alpha --branch feat/46-packages 2>&1) || fail "alpha: $out"
  expect_in "alpha takes the branch's highest" "bobine 0.3.0-alpha.feat-46-packages.10 (test)" "$out"
  out=$(install_release "$work/h4" --version 0.3.0-alpha.feat-46-packages.2 2>&1) || fail "version: $out"
  expect_in "--version takes that one" "bobine 0.3.0-alpha.feat-46-packages.2 (test)" "$out"
  [ -x "$work/h4/.local/bin/bobine" ] || fail "nothing in ~/.local/bin"
  [ -f "$work/h4/.local/share/applications/bobine.desktop" ] || fail "no desktop entry"
}

install_sh_beta_takes_a_newer_stable() {
  fresh_releases
  publish 0.3.0-beta.9 2026-12-20T10:00:00Z true
  publish 0.3.0 2026-12-21T10:00:00Z
  local out
  out=$(install_release "$work/h5" --channel beta 2>&1) || fail "beta: $out"
  expect_in "a release above its betas" "bobine 0.3.0 (test)" "$out"
}

install_sh_refuses_a_wrong_sum_and_a_missing_version() {
  fresh_releases
  publish 0.3.0-beta.4 2026-12-22T10:00:00Z true
  echo "0000  bobine-0.3.0-beta.4-linux-x86_64.tar.gz" \
    >"$releases/download/v0.3.0-beta.4/bobine-0.3.0-beta.4-linux-x86_64.tar.gz.sha256"
  local status=0 out
  out=$(install_release "$work/h6" --version 0.3.0-beta.4 2>&1) || status=$?
  [ "$status" != 0 ] || fail "a wrong sum installed"
  expect_in "it says the sum" "SHA-256" "$out"
  [ ! -e "$work/h6/.local/bin/bobine" ] || fail "a wrong sum left a binary"
  status=0
  out=$(install_release "$work/h7" --version 0.3.0-beta.5 2>&1) || status=$?
  [ "$status" != 0 ] || fail "a missing version installed"
  expect_in "it names the nearest" "0.3.0-beta.4" "$out"
  status=0
  out=$(install_release "$work/h8" --channel alpha --branch feat/none 2>&1) || status=$?
  [ "$status" != 0 ] || fail "a branch without alphas installed"
  expect_in "it says so" "no alpha release for feat/none" "$out"
}

# The Android app's versionCode (apps/android/version-code.sh): every build of a version installs
# over the one before it, an alpha under its beta, a beta under its release, and the next version
# above them all; what does not fit a code is refused.
the_android_version_code_rises_with_every_build() {
  local code=$root/apps/android/version-code.sh
  expect "a beta" 4013012 "$("$code" 0.4.1-beta.12)"
  expect "a release" 4019999 "$("$code" 0.4.1)"
  expect "an alpha names its branch" 4010003 "$("$code" 0.4.1-alpha.feat-147-android-sign-in.3)"
  local previous=0 version now
  for version in 0.4.1-alpha.feat-x.9 0.4.1-beta.1 0.4.1-beta.2 0.4.1-rc.1 0.4.1 0.5.0-alpha.fix-y.1 0.5.0-beta.1 1.0.0; do
    now=$("$code" "$version") || fail "$version has no code"
    [ "$now" -gt "$previous" ] || fail "$version ($now) does not install over the build before it ($previous)"
    previous=$now
  done
  local refused
  for refused in 0.100.0 21.0.0 0.4.1-local 0.4; do
    if "$code" "$refused" >/dev/null 2>&1; then fail "$refused was given a code"; fi
  done
}

scenarios=(
  version_counts_feat_and_fix_since_the_last_tag
  a_breaking_change_moves_the_major_from_1_0
  without_a_release_the_versions_count_from_0_0_0
  a_rerun_on_main_after_the_release_publishes_nothing
  release_as_raises_the_minor
  release_as_below_the_computed_version_fails
  a_later_release_as_replaces_a_wrong_one
  a_release_as_below_an_existing_prerelease_is_refused
  alpha_names_its_branch
  the_next_beta_is_above_the_last_published_one
  an_unknown_channel_is_refused
  changelog_groups_notes_by_area
  changelog_fails_when_a_note_cannot_be_read
  a_note_from_an_outside_author_is_not_used
  the_changelog_of_a_beta_counts_from_the_last_release
  the_shape_check_warns_on_a_feature_without_a_note
  publish_takes_only_the_shape_its_event_gives
  the_pull_request_checker_comes_from_the_base
  sweep_keeps_alphas_when_the_branch_answers_once
  sweep_deletes_nothing_when_the_second_answer_is_an_error
  forget_and_sweep_share_one_concurrency_group
  install_sh_installs_each_channel_and_an_exact_version
  install_sh_beta_takes_a_newer_stable
  install_sh_refuses_a_wrong_sum_and_a_missing_version
  the_android_version_code_rises_with_every_build
)
if [ $# -gt 0 ]; then scenarios=("$@"); fi

# The server of the install.sh scenarios, on a port the system chooses.
mkdir -p "$work/srv"
python3 -u -m http.server --bind 127.0.0.1 --directory "$work/srv" 0 >"$work/server.log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null; rm -rf "$work"' EXIT
port=
for _ in $(seq 50); do
  port=$(sed -n 's/.* port \([0-9]*\) .*/\1/p' "$work/server.log" | head -n 1)
  [ -z "$port" ] || break
  sleep 0.1
done
[ -n "$port" ] || {
  echo "the test server did not start: $(cat "$work/server.log")" >&2
  exit 1
}
for current in "${scenarios[@]}"; do
  before=$failures
  # A scenario runs in a subshell, so its `cd` stays there: its failures come back as its status.
  # shellcheck disable=SC2030,SC2031
  (
    failures=0
    cd "$work" && "$current"
    exit "$failures"
  )
  status=$?
  # shellcheck disable=SC2031
  if [ "$status" -ne 0 ]; then failures=$((failures + status)); fi
  if [ "$failures" -eq "$before" ]; then echo "ok: $current"; else echo "FAILED: $current" >&2; fi
done

if command -v shellcheck >/dev/null 2>&1; then
  current=shellcheck
  shellcheck "$root/tools/version.sh" "$root/tools/changelog.sh" "$root/tools/test-release.sh" \
    "$root/.github/scripts/pr-note.sh" "$root/.github/scripts/release-tag.sh" "$root/install.sh" || fail "shellcheck is not clean"
else
  echo "skip: shellcheck is not installed"
fi

[ "$failures" = 0 ] && {
  echo "All scenarios passed."
  exit 0
}
echo "$failures check(s) failed." >&2
exit 1
