#!/bin/sh
# Installs Ubuntu packages on a runner, for every job that needs some: the runners' package mirror
# sometimes stops answering, or answers at a few hundred kB/s, and apt-get then waits until the
# job's own limit an hour later. Here apt-get gives up on a silent connection after 20 s and tries
# again; the install is stopped after 3 minutes (it takes 25 to 115 s otherwise) and tried once
# more, for 10 minutes, without the slow mirror; a second failure fails the job saying why. Each
# job keeps its own list of packages.
#
#   tools/install-packages.sh [apt-get install options] <package>...
set -u

# Seconds each try may take, and the runner's list of mirrors; the tests change both.
first=${BOBINE_APT_LIMIT:-180}
second=${BOBINE_APT_LIMIT:-600}
mirrors=${BOBINE_APT_MIRRORS:-/etc/apt/apt-mirrors.txt}
apt="apt-get -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20 -o Acquire::Retries=3"

# attempt <seconds> <arguments>...: `timeout` runs inside `sudo`: sudo runs apt-get in a session
# of its own, where a signal sent to sudo's group never arrives, and it cannot pass on a kill. Run
# as root, timeout stops apt-get and its download methods, and kills them 10 s later if they are
# still there.
attempt() {
  limit=$1
  shift
  sudo timeout -k 10 "$limit" sh -c "$apt update && $apt install -y \"\$@\"" sh "$@"
}

attempt "$first" "$@" && exit 0
echo "the package install failed or was too slow: trying once more, without Azure's mirror" >&2
# A slow mirror stays slow: the runner's list names Azure's first, then Ubuntu's own, and apt
# moves to the next one only on an error. Azure's is taken out when another remains. What was
# already fetched stays in apt's cache, and the second try goes on from it.
if [ -f "$mirrors" ] && grep -qv 'azure\.' "$mirrors"; then
  sudo sed -i '/azure\./d' "$mirrors"
fi
# A killed apt-get can leave a package half configured, which the next install refuses.
sudo dpkg --configure -a
attempt "$second" "$@" && exit 0
echo "::error::the package mirror did not answer or was too slow: the packages ($*) could not be installed, twice" >&2
exit 1
