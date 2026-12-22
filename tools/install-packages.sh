#!/bin/sh
# Installs Ubuntu packages on a runner, for every job that needs some: the runners' package mirror
# sometimes stops answering without closing the connection, and apt-get then waits forever, until
# the job's own limit an hour later. Here apt-get gives up on a silent connection after 20 s and
# tries again, the whole install is stopped after 5 minutes and tried once more, and a second
# failure fails the job saying why. Each job keeps its own list of packages.
#
#   tools/install-packages.sh [apt-get install options] <package>...
set -u

# Seconds one try may take; the tests lower it.
limit=${BOBINE_APT_LIMIT:-300}
apt="apt-get -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20 -o Acquire::Retries=3"

# `timeout` runs inside `sudo`: sudo runs apt-get in a session of its own, where a signal sent
# to sudo's group never arrives, and it cannot pass on a kill. Run as root, timeout stops apt-get
# and its download methods, and kills them 10 s later if they are still there.
attempt() {
  sudo timeout -k 10 "$limit" sh -c "$apt update && $apt install -y \"\$@\"" sh "$@"
}

attempt "$@" && exit 0
# A killed apt-get can leave a package half configured, which the next install refuses.
echo "the package install failed or stalled: trying once more" >&2
sudo dpkg --configure -a
attempt "$@" && exit 0
echo "::error::the package mirror did not answer: the packages ($*) could not be installed, twice" >&2
exit 1
