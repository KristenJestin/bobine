# Releases

Bobine ships the way Flottille does (`KristenJestin/flottille`, its `docs/releases.md` holds the
reasoning of every rule): every branch that matters publishes its own build, with a version that
says where it comes from, computed from the commits and never typed.

| Branch | Channel | Version (example) | Published as |
|---|---|---|---|
| `main` | stable | `0.3.0` | a release, tagged `v0.3.0`, marked latest |
| `dev` | beta | `0.3.0-beta.12` | a pre-release per push, tagged `v0.3.0-beta.12` |
| `feat/<name>`, `fix/<name>` | alpha | `0.3.0-alpha.feat-46-packages.4` | a pre-release per push to its pull request, once that run's `verify` passed, all deleted with the branch |

Nothing is published anywhere but GitHub's releases of the repository. **Releases are
immutable**: a published version is never replaced, its tag never moved nor its files changed, so
each build is its own release, an alpha's too. `bobine --version` says the version, the channel
and the commit: `bobine 0.3.0-beta.12 (beta, 3f2a9c1d7b44)`. A build CI did not make is
`local`: `bobine 0.0.0-dev (local, 3f2a9c1d7b44)`.

## The version

Computed, never typed (`tools/version.sh stable|beta|alpha [--branch <name>] [--at <commit>]`,
for HEAD and its branch by default):

- **It counts from the last release**: the highest stable tag `vX.Y.Z`, compared as versions,
  wherever it is. The commits counted are those of the build's own history that the release does
  not hold (first parents only: a merge is one commit). Pre-release tags (`v0.3.0-beta.12`) do
  not count. Without a stable tag, from `0.0.0` and the first commit.
- **The next version** follows the Angular commits counted, the rule of
  [what a version promises](versions.md): in `0.x` a `feat` and a breaking change (a `!` after
  the type, or a `BREAKING CHANGE:` footer) move the minor, a `fix` or a `perf` the patch; from
  1.0 a breaking change moves the major. Nothing that bumps is the next patch.
- **`Release-As: X.Y.Z` moves the version by hand**: a footer of that form in the body of a
  squash since the last release sets the next stable version, and the betas and alphas that
  follow it. It applies when it is above the computed one (equal changes nothing), and it is
  forgotten once released. **Only the newest counts**: a later commit's `Release-As` replaces an
  earlier one. A value below the computed version, or not `X.Y.Z`, is refused:
  `tools/version.sh` exits 1 naming the commit, and so fails every build, `main`'s included. A
  squash in `dev` is never rewritten: the fix is the next pull request, whose squash carries a
  right `Release-As` (the computed version, to cancel the wrong one) and replaces it; a value too
  high is corrected the same way (`a_later_release_as_replaces_a_wrong_one`), even when betas
  were published under it. It is how 1.0 is made.
- **A beta never takes a tag already published for another commit.** A `Release-As` lowered below
  the betas published (`0.4.0-beta.3`, then `0.3.0`) is accepted, but once `0.3.0` is released the
  count restarts, and the betas of `0.4.0` would be named again. A tag is never reused (releases
  are immutable), so `publish` would skip them and they would be silently missing: `version.sh`
  exits 1 instead, naming the tag, and the build fails. The way out is the same as for a wrong
  value: a later commit's `Release-As` above the published one (`0.4.1`), which the next squash
  carries (`a_release_as_below_an_existing_prerelease_is_refused`). Only the tags that still
  exist are seen: the betas `beta-cleanup.yml` pruned are not, but once release immutability is
  on GitHub refuses their names too (see "GitHub settings"), which fails the `publish` rather than
  skipping it.
- **The beta and alpha numbers** count those commits: each squash into `dev` makes the next beta,
  and the first beta after a release is `-beta.1`. The stable version is the beta's without its
  pre-release (`0.3.0-beta.12` releases `0.3.0`).
- **An alpha names its branch**: each byte of the name but ASCII letters, digits and dashes is a
  dash, `feat/46-packages` giving `alpha.feat-46-packages.<n>`. CI, its cleanup and `install.sh`
  follow that one rule. CI publishes alphas only for a branch named `feat/` or `fix/` then ASCII
  letters, digits and dashes (`feat/46-packages`, the name `AGENTS.md` asks for): its only `/`
  becomes the dash, so two branches never share an alpha and the alpha names its branch back
  (`feat/a.b` and `feat/a-b` would both be `feat-a-b`; the first gets no alpha, and its run says
  so).

`Cargo.toml` stays at 0.0.0; CI gives the computed version and its channel to the build
(`BOBINE_BUILD_VERSION`, `BOBINE_BUILD_CHANNEL`, read by `crates/bobine-core/build.rs`).

**From the former numbering.** Until this pipeline a beta was numbered by the run of its workflow
(`0.2.1-beta.25`, then `.27` and `.28`, published by the former workflow while this one was
reviewed). The first beta computed from the commits counts every first-parent commit of `dev`
since `v0.2.0` and is a `0.3.0` (a `feat` since `v0.2.0`), so above every `0.2.1-beta.*` whatever
its number: on `dev` as it was before this pipeline's squash, `0.3.0-beta.6`, so its squash
publishes `0.3.0-beta.7`, and one more for each squash merged before it. `tools/test-release.sh`
holds the order on a copy of the history's shape (`the_next_beta_is_above_the_last_published_one`).

## Releasing

Branches reach `dev` by squash. A release does not: **`main` moves forward to a commit of `dev`**
(a fast-forward), and is then that very commit. After a release, `main` is `dev` (or an ancestor
of it).

1. **The pull request `dev → main` is opened for the record**, titled `chore(repo): release X.Y.Z`,
   its description holding the release's notes (`tools/changelog.sh --at origin/dev`). Nobody
   presses its merge button.
2. **The `Release` workflow closes it**: `gh workflow run release.yml --ref dev` (or "Run
   workflow" on its page, from `dev`), with the commit of `dev` to release as its input, a full
   SHA or `dev` for its head (the default). It runs from `dev` only, checks the commit is on
   `dev`, then moves `main` through GitHub's API, not forced: GitHub refuses anything but a
   fast-forward, so nothing can be overwritten. Its job holds the token that writes `main` and
   runs no code of any branch: no checkout, no git, only `gh`. Once `main` is the pull request's
   head, GitHub shows it merged.
3. **Then the stable build**: a ref moved with the workflow's own token starts no `push` run, so
   the workflow starts `ci.yml` on `main` (`workflow_dispatch`), which builds and publishes the
   release `vX.Y.Z` on that commit, marked latest. Run again when `main` is already the commit, it
   moves nothing and starts the build again, which publishes nothing already published.
4. **`main` is not verified twice**: the job `verified-on-dev` asks GitHub's API for a successful
   push run of `ci.yml` on that very commit on `dev`. Found, `verify` is skipped on `main`; not
   found, `verify` runs on `main` itself. `publish` never runs on a commit no `verify` passed on.

A push to `main` that is not a commit of `dev` publishes nothing and fails its run, saying why.

### Before the first release

The releases before this pipeline (`v0.1.0`, `v0.2.0`) are merge commits of `main` that `dev` does
not hold, so `main` cannot move forward to `dev` yet. Once, before the first `Release` run, the
maintainer records them in `dev`'s history: a branch from `dev` that merges `main`
(`git switch -c chore/record-releases origin/dev`, `git merge --no-ff origin/main -m
"chore(repo): record the 0.2.0 release in dev's history"`, which changes no file: `v0.2.0` holds
nothing `dev` does not), and its pull request merged **with a merge commit**, never a squash
(allowed for that one merge). It counts as one beta; the versions do not move
(`the_next_beta_is_above_the_last_published_one` runs it).

## Release notes

Each release's body is built by `tools/changelog.sh` from the pull requests it holds:

- **The note** is a line of a pull request's description, at the start of its line: `Note: <one
  sentence, capitalised, what the viewer can do now>` (`Note: Skip the intro of an episode.`). A
  fix says what no longer goes wrong. A pull request the viewer cannot see (ci, refactor, test,
  docs, chore) has none. The pull request template has the line, and the `shape` check warns
  (never fails) when a `feat` or `fix` touching the product (`src/` but the fakes, `assets/`,
  `apps/`) has none (`.github/scripts/pr-note.sh`).
- **The body** groups the notes of the merged `feat`, `fix` and `perf` pull requests, read through
  the API by the number their squash kept, by area from the scope: `### Playback` (`player`,
  `video`), `### Library` (`provider`, `jellyfin`, `library`, `search`), `### Window` (`gui`),
  `### Android` (`android`), `### Other`, each line `- <the note> (#123)`, oldest first, then
  `### Fixed` for every `fix`, then `### All changes`, the raw list of subjects grouped by type.
- Only a note written by a pull request whose author is the repository's OWNER, a MEMBER or a
  COLLABORATOR is read (a description can be edited after the merge; a release's body cannot). A
  pull request that cannot be read fails the build, rather than publish a release without its
  notes.

## What CI checks and publishes

`.github/workflows/ci.yml`:

- **A pull request** runs `commit-messages`, `install-script` (the archive's `install.sh` and
  `tools/test-release.sh`), `verify` (formatting, clippy, the tests) and, when it changes
  `apps/android/`, the Rust crates (`crates/`, `Cargo.toml`, `Cargo.lock`), the notices or
  `ci.yml`, `android`. A push to a feature branch runs **nothing**: its pull request's run is its
  run.
- **A push to `dev` or `main`** runs the whole suite, `android` included, then `android-sign`
  ("The Android app" below).
- **A pull request writes no cache**: it reads those the pushes write (`save-if` on the Rust
  cache, Gradle's saved by a push to `dev` only).

Beside the checks, two jobs publish, on a push to `dev`, on `main` when the `Release` workflow
starts it, and on a pull request from a branch of this repository named `feat/…` or `fix/…` (its
alpha, built from the head commit, not from GitHub's merge commit):

- **`build`** runs the branch's code with a token that can only read. On Ubuntu 24.04 it computes
  the version, builds with `cargo build --release --locked`, packs the archive with its sum
  (`tools/package.sh`) and writes the notes: the version, the channel, the commit, how to install
  it with the `install.sh` of that very commit, then the changelog.
- **`publish`**, once `verify` passed on that commit (on `main`, here or on `dev`), runs none of
  the build's code: only `gh`, naming the files it uploads, after
  `.github/scripts/release-tag.sh`, run without the token. That script is not the branch's: a pull
  request is checked out as its merge commit, which holds the branch's version of it, so the
  checker is taken from the commit the pull request is based on (`pull_request.base.sha`),
  already merged; a push or a run started by hand is on a merged commit (a pull request that
  changes the script is judged by the old one, `the_pull_request_checker_comes_from_the_base`).
  That script does not trust the version
  `build` computed with the branch's `tools/version.sh` beyond the one shape the event gives: on a
  pull request from `feat/<name>`, `X.Y.Z-alpha.feat-<name>.N`; on a push to `dev`,
  `X.Y.Z-beta.N`; on `main`, `X.Y.Z`; the tag `v` and that version. Anything else fails the run
  and publishes nothing, so a broken branch cannot publish a release tag that the versions would
  then count from (`publish_takes_only_the_shape_its_event_gives`). Right before writing, it
  reads the branch's tip again: a branch moved on, or deleted, publishes nothing. Then: on `main`, the
  release `vX.Y.Z` marked latest; on `dev`, the pre-release `vX.Y.Z-beta.N`; for a feature
  branch's pull request, the pre-release `vX.Y.Z-alpha.<branch>.N`, never latest. A version
  already published is left as it is; a release left as a draft is made again. The files go with
  the release in the one `gh release create`.

**Cleanups**, workflows of their own (a failure there never fails a push run of `dev`):

- `alpha-cleanup.yml` deletes every alpha of a branch, with their tags, when the branch is
  deleted (a merged pull request deletes its branch). Every six hours and by hand it also
  sweeps: each alpha's slug names its branch back (`feat-46-packages` is `feat/46-packages`), and
  the alphas of a branch GitHub no longer knows go, left by a deletion that failed or stopped at
  its cap. **A branch must answer 404 twice**, ten seconds apart, before its alphas go: one 404
  deletes nothing (`sweep_keeps_alphas_when_the_branch_answers_once`), and any other answer of
  the API fails the run and deletes nothing more. Each run deletes at most thirty, two seconds
  apart. The deletion and the sweep are in one concurrency group, so two never delete the same
  release; only one run waits behind the one running, and a deletion replaced in that queue is
  the next sweep's. The group is not `publish`'s: `publish` reads its branch's tip right before it
  writes, and an alpha it publishes just after a deletion is the sweep's to delete.
- `beta-cleanup.yml` keeps the **last ten betas of each version** and deletes the older with their
  tags, every six hours and by hand, at most thirty per run, two seconds apart. A release and an
  alpha are never named by it. Pruning moves no number: versions count commits, not tags.

## Installing

```
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/main/install.sh | sh
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh -s -- --channel beta
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh -s -- --channel alpha --branch feat/46-packages
curl -fsSL https://raw.githubusercontent.com/KristenJestin/bobine/dev/install.sh | sh -s -- --version 0.3.0-beta.12
```

`main` has an `install.sh` once the first release made this way is out; until then take `dev`'s,
or the one each release's notes name, of its own commit. It reads the channel's release from
GitHub's API (stable: the latest release; beta: the `-beta.` pre-release published last, or the
latest release when its version is above it; alpha: the highest version among the branch's
alphas, the slug whole), downloads the archive and its sum, checks the sum (a wrong one installs
nothing), and runs the archive's own `install.sh` (docs/install.md). `BOBINE_RELEASES` names
another place of the releases' API, for the tests.

## The Android app

**Its version is the repository's.** The `android` job computes it as `build` does
(`tools/version.sh`, the channel of the branch: an alpha on a pull request, a beta on `dev`, the
release on `main`) and gives it to Gradle as the APK's `versionName` (`-Pbobine.version`). Its
`versionCode` derives from it and always rises (`apps/android/version-code.sh`, taken from
Flottille): `(X*10000 + Y*100 + Z) * 10000 + slot`, the slot ordering the builds of one `X.Y.Z`:
an alpha `0..2999`, a beta `3000..5999`, a release candidate `6000..8999`, the release `9999`, the
`N` of the version held at 2999. So a phone always installs the next build over the last: an
alpha under its beta, a beta under its release, the next version above them all. A minor or a
patch of 100 or more, or a major of 21, is refused and fails the build
(`the_android_version_code_rises_with_every_build`). A build by hand is `0.0.0-local`, code 1.

**The build holds no key.** The `android` job runs the branch's code: it builds the debug APK,
signed with a key the runner makes for the run, kept 14 days as the run's artifact
`bobine-android.apk` (to try a pull request on a phone, then uninstall it), and the release APK,
**unsigned**. No Gradle file reads a key or a password.

**The release key signs in `android-sign`**, a job of its own, on a push to `dev` or `main` and on
`main`'s release build (the `Release` workflow starts `ci.yml` on `main` by `workflow_dispatch`:
without it a release would carry no APK, so that run is included, as in Flottille), never on a
pull request's run. It runs in the environment **`android-sign`**, runs no third-party action and
no script of the repository: it downloads the unsigned APK of `android` (`android-unsigned`),
signs it with the runner's own `apksigner` in one step, the only one that sees the secrets
(`--ks-pass env:…`, `--key-pass env:…`), and uploads `android-signed`. `publish` attaches that APK
(`bobine-<version>.apk`) to the beta or the release, in the one `gh release create`, with a line
of the notes that says so and links the release of its libmpv's sources (below). Without the
secrets the job signs nothing and says so in a notice, and the beta or the release carries no
APK, its notes saying why: a debug-signed APK is never attached, it would block every later
update on the phone. An alpha carries none.

**The app reads that name** (#242, `apps/android/app/.../Update.kt`): a beta's or a release's build
finds its next version in the releases' list and installs its `bobine-<version>.apk`, once checked
as signed by the same key; an asset renamed, or missing, is a version no phone is offered. A
release's build is offered the releases, a beta's the betas too, never a version below its own;
the Settings' **Get the betas** changes it (#387): on for a beta never touched, which keeps that
answer on the phone, so the release that replaces it still gets the next betas. An alpha's or a
local build looks for nothing and shows no switch.

**One key, for good.** Android installs an update only when it is signed with the same key as the
installed app: a new key means uninstalling first, which erases what the app keeps (its
downloaded films, #149). The key made once below is kept and never replaced: `android-sign` compares
the signed APK's certificate with the fingerprint written in `ci.yml` (`CERTIFICATE_SHA256`, public)
and fails when it is another's, so nothing is published.

**What the maintainer sets once** (repository settings, never in the repository; until then
`android-sign` signs nothing and says so):

1. **The key**, on his own machine, once, kept with his other secrets (a password manager and a
   backup: lost, no update can ever be signed again):

   ```
   keytool -genkeypair -v -keystore bobine-release.jks -alias bobine -keyalg RSA -keysize 4096 \
     -validity 10000 -dname "CN=Bobine"
   base64 -w0 bobine-release.jks > bobine-release.jks.base64
   ```

   `keytool` comes with any JDK (Android Studio's: `/opt/android-studio/jbr/bin/keytool`). It
   asks for the keystore's password and the key's (the same one is fine).
2. *Settings → Environments → New environment*: **`android-sign`**. Create it before the first
   push to `dev` that follows this merge: a job that names an environment that does not exist
   creates it, with no protection.
3. In it, *Deployment branches and tags → Selected branches and tags*, and add `dev` and `main`:
   no pull request's branch, no feature branch and no tag then reaches its secrets.
4. In it, *Environment secrets* (**not** the repository's secrets, which any branch's workflow can
   read): `ANDROID_KEYSTORE_BASE64` (the content of `bobine-release.jks.base64`),
   `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` (`bobine`) and `ANDROID_KEY_PASSWORD`. Then
   delete `bobine-release.jks.base64`.
5. Optional: *Required reviewers* on the environment, to approve each signing.

The same four secrets must not exist as repository secrets. Once they are set, the next push to
`dev` publishes a beta with its APK. **A phone that holds an APK signed with another key** (the
prototype of #145, a pull request's debug APK) uninstalls it once before installing the beta's.

## The Android app's sources

The APK carries libmpv, FFmpeg and their libraries, built by libmpv-android, some under the GPL or
the LGPL (THIRD-PARTY-NOTICES.md). Every APK this repository hands out (a CI artefact today, a
beta or a release that carries one) is a binary distribution, and GPLv3 §6 wants its
corresponding source offered durably, by whoever distributes it. Pointing to build scripts that
download from third-party hosts is not durable: a host can go, a tag can move. So the exact
sources live here, in **a release of this repository per libmpv version**, tagged
`sources-libmpv-<version>` (`sources-libmpv-1.0.0`): one archive per component (libmpv-android at
its commit, then mpv, FFmpeg, libass… at the tags its `depinfo.sh` pins, submodules included),
`SOURCES.md` (each archive's upstream, tag and commit) and `SHA256SUMS`. The notices name that
release, and each beta or release that carries an APK links to it in its notes.

- **It is made by hand, once per libmpv version**: `gh workflow run libmpv-sources.yml --ref dev`.
  `apps/android/libmpv-sources.sh` reads the AAR's version in `app/build.gradle.kts`, checks
  libmpv-android's tag `v<version>` is still the commit the notices name, and packs the sources;
  the `publish` job, run from `dev` only, creates the release, never marked latest, so
  `install.sh` and the versions never see it (they read `v*` tags and Linux archives only). A
  version already published is left as it is.
- **A bump of the AAR** changes, in one pull request, its line in `build.gradle.kts`, its commit
  in `libmpv-sources.sh` (which refuses a version it does not know), and the notices; the
  workflow is run on `dev` once it is merged, before any APK of that version is published.
- A pull request that changes the script or the workflow packs the sources without publishing,
  to prove they can still be taken.

## GitHub settings

The workflows cannot set these; the maintainer does, in the repository's settings. On the day
this pipeline was merged, none was set: no ruleset, no branch protection, merge commits off
(squash only), release immutability off.

**Any time, the sooner the better** (*Settings → Rules → Rulesets → New branch ruleset*,
bypass: the repository's admin only):

1. **`dev`**: target `dev`; *Restrict deletions*, *Block force pushes*, *Require a pull request
   before merging* (merge method: squash), *Require status checks to pass* with `verify`,
   `commit-messages`, `install-script` and `shape`.

**Before the first `Release` run, in this order**:

2. **The record of the former releases** ("Before the first release" above): *Settings →
   General → Pull Requests → Allow merge commits* on, the record's pull request merged with
   *Create a merge commit*, then *Allow merge commits* off again.
3. **`main`**: a branch ruleset targeting `main` with *Restrict deletions* and *Block force pushes*
   only. **Not** *Require a pull request*: `main` moves forward by `Release` alone, with the
   workflow's token, which a personal repository cannot add to a bypass list.
4. **The release tags**: a tag ruleset targeting `refs/tags/v*` and excluding
   `refs/tags/v*-alpha.*` and `refs/tags/v*-beta.*`, with *Restrict updates* and *Restrict
   deletions*. **Not** *Restrict creations*: CI creates every release's tag. The exclusions are
   the tags the cleanups delete.
5. **Releases**: *Settings → General → Releases → Enable release immutability*.

None of them is needed for the betas and alphas to publish; 3 and 4 keep a release from being
moved or deleted, and `release.yml` refuses to move `main` until 2 is done.

**Release immutability and the cleanups.** Answered from GitHub's documentation on immutable
releases, not tried: no setting was changed to try it. With 5 on, `alpha-cleanup.yml` and
`beta-cleanup.yml` can still delete what they delete:

- An immutable release **can be deleted**. Its tag cannot be deleted or moved *while the release
  exists*, and can be once it is gone. `gh release delete --cleanup-tag` deletes the release and
  then its tag, which fits; that order is gh's, not in GitHub's documentation, and is the one
  thing to watch on the first deletion (last item). The tag ruleset (4) leaves the alpha and beta tags out, so it does
  not stand in the way either.
- What changes is that **the name of a tag that belonged to an immutable release can never be
  used again**, even by a new repository. A deleted alpha or beta keeps its number for good:
  versions count commits, so a build never needs it again, except in two cases that fail the
  `publish` loudly (`gh release create` is refused) instead of publishing: a branch deleted and
  created again under the same name, whose alpha reaches a number it had, and a beta named
  again after a `Release-As` went below it ("The version").
- To check once immutability is on: delete the alphas of a branch you do not need and read the
  `forget` run's log; a refused tag shows there, and the next sweep tries again (it fails the run
  rather than leaving the alphas silently).

## What only a real push proves

`tools/test-release.sh` runs the version and changelog scripts on throwaway repositories
(Bobine's own history with its merge releases included), the note's reminder, and `install.sh`
against a local server standing for GitHub. What it cannot run is the workflows on GitHub: the
first merge into `dev` proves the beta (`build`, `publish` with the job's token, the notes read
through the API); the first pull request of a `feat/…` or `fix/…` branch proves the alpha, and
deleting its branch the cleanup; the first `Release` run proves the move of `main` with the
workflow's token, the pull request shown merged, `ci.yml` started on `main`, `verified-on-dev`
finding dev's run, and the release marked latest.
