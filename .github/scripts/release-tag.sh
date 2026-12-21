#!/usr/bin/env bash
# The last word of `publish` (ci.yml) before it writes a release: the channel, the version and the
# tag `build` computed with the branch's code must have the one shape the event itself gives
# (docs/releases.md):
#   a push to main, or the run `Release` starts on main   stable  X.Y.Z
#   a push to dev                                         beta    X.Y.Z-beta.N
#   a pull request from feat/<name> or fix/<name>         alpha   X.Y.Z-alpha.<feat|fix>-<name>.N
# and the tag is `v<version>`. Anything else exits 1 and nothing is published: a broken
# `tools/version.sh` on a branch must not publish `v0.3.0` from a pull request, which would then
# be the last release the versions count from, and which the tags' ruleset keeps for good.
# Read from the environment: EVENT_NAME, BRANCH (the pull request's head branch, or the branch
# pushed), CHANNEL, VERSION and TAG.
set -euo pipefail

refuse() {
  echo "::error::$1: nothing is published (docs/releases.md)."
  exit 1
}

number='(0|[1-9][0-9]*)'
core="$number\.$number\.$number"
case "$EVENT_NAME:$BRANCH" in
  push:main | workflow_dispatch:main) expected=stable shape="^$core\$" ;;
  push:dev) expected=beta shape="^$core-beta\.[1-9][0-9]*\$" ;;
  pull_request:*)
    # The only names that publish an alpha (ci.yml, `changes`): the slug, the name with its one
    # `/` made a dash, belongs to that branch alone.
    [[ $BRANCH =~ ^(feat|fix)/[A-Za-z0-9-]+$ ]] || refuse "this branch publishes no alpha"
    expected=alpha shape="^$core-alpha\.${BRANCH/\//-}\.[1-9][0-9]*\$"
    ;;
  *) refuse "this run publishes nothing" ;;
esac
# What `build` gave is never printed: a line of it could be read as a command of the runner.
[ "$CHANNEL" = "$expected" ] || refuse "the channel computed is not $expected, this run's"
# `$` is the end of the whole string: a version of two lines fails.
[[ $VERSION =~ $shape ]] || refuse "the version computed is not one of the $expected channel for this run"
[ "$TAG" = "v$VERSION" ] || refuse "the tag computed is not v and the version"
