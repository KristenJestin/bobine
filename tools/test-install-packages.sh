#!/bin/sh
# Tests tools/install-packages.sh with a fake `apt-get`, `dpkg` and `sudo` on the PATH: a mirror
# that stalls is given up and tried again, a slow one is left for another, and one that never
# answers fails the job and says so. Nothing here touches the real package manager nor the
# runner's list of mirrors, and nothing waits minutes: the install's limits are lowered to a few
# seconds.
#
#   tools/test-install-packages.sh
# The scenarios are called by name through $current, and the helpers from them.
# shellcheck disable=SC2329
set -u

root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

failures=0
fail() { echo "FAIL: $current: $*" >&2; failures=$((failures + 1)); }

# fakes <stalls>: a fresh folder of fakes, made $dir. `apt-get` logs its arguments, and its first
# <stalls> calls hang on a child, as apt's download methods do on a silent mirror, and so does
# every call while the list of mirrors $dir/mirrors names the Azure one, a slow mirror; it writes
# its own pid and the child's, so a test can see both were stopped. `sudo` runs the command in a
# new session, as the real one does with use_pty, so a signal sent to `sudo`'s group does not
# reach it. There is no list of mirrors unless the test writes one.
fakes() {
  dir=$(mktemp -d "$work/case.XXXXXX")
  mkdir "$dir/bin"
  echo "$1" >"$dir/stalls"
  cat >"$dir/bin/apt-get" <<EOF
#!/bin/sh
echo "apt-get \$*" >>"$dir/log"
stalls=\$(cat "$dir/stalls")
if [ "\$stalls" -gt 0 ] || grep -q azure "$dir/mirrors" 2>/dev/null; then
  echo \$((stalls - 1)) >"$dir/stalls"
  echo \$\$ >>"$dir/children"
  sleep 600 >/dev/null 2>&1 &
  echo \$! >>"$dir/children"
  wait
fi
exit 0
EOF
  cat >"$dir/bin/dpkg" <<EOF
#!/bin/sh
echo "dpkg \$*" >>"$dir/log"
EOF
  cat >"$dir/bin/sudo" <<'EOF'
#!/bin/sh
exec setsid -w "$@"
EOF
  chmod 755 "$dir/bin/apt-get" "$dir/bin/dpkg" "$dir/bin/sudo"
  : >"$dir/log"
  : >"$dir/children"
}

# install: runs the script with the fakes first on the PATH and a limit of 2 seconds; sets $status
# and $output (stdout and stderr together). Through a file, not a pipe: an apt-get left running
# would hold a pipe open, and the test would wait for it.
install() {
  PATH="$dir/bin:$PATH" BOBINE_APT_LIMIT=2 BOBINE_APT_MIRRORS="$dir/mirrors" \
    "$root/tools/install-packages.sh" \
    --no-install-recommends ffmpeg sway >"$dir/output" 2>&1
  status=$?
  output=$(cat "$dir/output")
}

# Neither a stalled apt-get nor its child is left running.
no_child_left() {
  while read -r pid; do
    if kill -0 "$pid" 2>/dev/null; then
      fail "the stalled apt-get's process $pid is still running"
      kill "$pid"
    fi
  done <"$dir/children"
}

a_silent_mirror_is_given_up_and_tried_again() {
  fakes 1
  install
  [ "$status" = 0 ] || fail "exited $status: $output"
  log=$(cat "$dir/log")
  [ "$(grep -c '^apt-get .*update' "$dir/log")" = 2 ] || fail "apt-get update is not run twice: $log"
  grep -q '^apt-get .*install -y --no-install-recommends ffmpeg sway$' "$dir/log" ||
    fail "the packages are not installed: $log"
  # apt gives up on a silent connection by itself, and tries again a few times.
  for option in Acquire::http::Timeout=20 Acquire::https::Timeout=20 Acquire::Retries=3; do
    grep -q "^apt-get .*-o $option" "$dir/log" || fail "apt-get is not given $option: $log"
  done
  # A killed apt-get may leave a package half configured: dpkg finishes it before the second try.
  [ "$(sed -n 2p "$dir/log")" = "dpkg --configure -a" ] ||
    fail "dpkg --configure -a does not come right after the stalled try: $log"
  no_child_left
}

a_mirror_that_never_answers_fails_and_says_so() {
  fakes 9
  # Azure's mirror alone: it stays, a list of no mirror would install nothing.
  printf '%s\tpriority:1\n' http://azure.archive.ubuntu.com/ubuntu/ >"$dir/mirrors"
  started=$(date +%s)
  install
  took=$(($(date +%s) - started))
  [ "$status" != 0 ] || fail "exited 0 with a mirror that never answers"
  case "$output" in
    *"the package mirror did not answer or was too slow"*) ;;
    *) fail "does not say the package mirror did not answer or was too slow: $output" ;;
  esac
  grep -q azure "$dir/mirrors" || fail "the only mirror was taken out of the list"
  [ "$(grep -c '^apt-get ' "$dir/log")" = 2 ] || fail "not tried exactly twice: $(cat "$dir/log")"
  # Two tries of 2 seconds, and the few seconds of grace a stubborn apt-get gets before a kill.
  [ "$took" -le 30 ] || fail "took ${took}s"
  no_child_left
}

# The runner's list (/etc/apt/apt-mirrors.txt): Azure's mirror first, then Ubuntu's own.
a_slow_mirror_is_left_for_another_one() {
  fakes 0
  printf '%s\tpriority:%s\n' http://azure.archive.ubuntu.com/ubuntu/ 1 \
    https://archive.ubuntu.com/ubuntu/ 2 https://security.ubuntu.com/ubuntu/ 3 >"$dir/mirrors"
  install
  [ "$status" = 0 ] || fail "exited $status: $output"
  mirrors=$(cat "$dir/mirrors")
  case "$mirrors" in
    *azure*) fail "the slow mirror is still in the list: $mirrors" ;;
  esac
  [ "$(grep -c 'ubuntu.com' "$dir/mirrors")" = 2 ] || fail "the other mirrors are not kept: $mirrors"
  grep -q '^apt-get .*install -y --no-install-recommends ffmpeg sway$' "$dir/log" ||
    fail "the packages are not installed: $(cat "$dir/log")"
  no_child_left
}

for current in a_silent_mirror_is_given_up_and_tried_again a_slow_mirror_is_left_for_another_one \
  a_mirror_that_never_answers_fails_and_says_so; do
  before=$failures
  "$current"
  if [ "$failures" = "$before" ]; then echo "ok: $current"; else echo "FAILED: $current" >&2; fi
done

if command -v shellcheck >/dev/null 2>&1; then
  current=shellcheck
  shellcheck "$root/tools/test-install-packages.sh" "$root/tools/install-packages.sh" \
    "$root/tools/install-build-libraries.sh" || fail "shellcheck is not clean"
else
  echo "skip: shellcheck is not installed"
fi

[ "$failures" = 0 ] && {
  echo "All scenarios passed."
  exit 0
}
echo "$failures check(s) failed." >&2
exit 1
