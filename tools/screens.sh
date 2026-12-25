#!/usr/bin/env bash
# Photographs every screen of the window, and a few scenarios, in a headless sway: what CI's
# `screens` workflow uploads for reviewers to read (docs/screens.md). Never on a desktop.
#
#   tools/screens.sh BINARY OUT_DIR
#
# BINARY is built with `--features harness`: it shows invented films from its fake server and
# never touches an account, a keyring or a network. Sway, grim, jq, ImageMagick's `identify`,
# ffmpeg, gdb and a software Vulkan (Mesa's lavapipe) must be installed.
#
# Each run is one after the other, isolated from any real session (maintainer rule for every
# headless run). A run that does not show its window or its page, quits with an error (a page
# left, a menu a scenario opened that did not open), or a capture of a single colour (a window
# that drew nothing) fails the script, after every run was tried.
#
# To add a screen: a name of `--screen` in SCREENS. To add a scenario: a line in SCENARIOS,
#   <scenario> <screen> <quit-at> <capture times...>
# the times in seconds after the harness printed `PAGE shown`: its page is current and drawn, and
# the scenario's acts count from there too (src/harness.rs). Read its acts in `Acts::new` to
# place the captures.
set -uo pipefail

binary=$(realpath "$1")
out=$(realpath -m "$2")
mkdir -p "$out/logs"

# The window's own size (src/main.rs): the scenarios point at fixed places of a 1440 × 810 window.
size=1440x810
narrow=960x810

screens=(
  login home home-rows home-list-resume home-list-next home-list-latest home-list-empty
  library detail detail-rows detail-cast playing series series-page series-upcoming series-rows
  up-next
  collections collection-page my-list my-list-empty lists playlist film-list series-list
  discover request seasons seerr-collection similar settings-seerr settings-seerr-long
  stats stats-played downloads home-offline watchlist-home watchlist settings-watchlist
  settings-home home-edited
)
# Also photographed in a narrow window.
narrow_screens=(login home library detail detail-rows series-page series-upcoming settings-seerr downloads home-offline settings-home)
# Also photographed held on their shape, as while they wait for their content (`--shapes`), wide
# and narrow: `<screen>-shape.png`.
shape_screens=(home library detail series-page)

# The mark (#361, #371), each screen at set times after its page showed: <screen> <quit-at> <captures...>
marks=(
  "opening-one 4 1.5 3.5"
  "opening-two 6 5.5"
  "home-lost 6 0.6 4.6"
  "player-waiting 6 5"
  "player-lost 9.5 3.8 8.5"
  "up-next-half 5.5 4.7"
)

scenarios=(
  "account library 10.75 1.05 10.15"
  "menu detail 4.25 1.15 3.15"
  "search home 12.25 3.85 8.25 10.85"
  "help home 4.25 2.75"
  "ring home 4.25 3.25"
  "tools library 10.75 1.35 4.85 9.85"
  "home-lists home 9.75 2.45 8.75"
  "home-poster-hover home-rows 6.25 4.25"
  "grid-poster-hover library 3.75 2.25"
  "series-poster-hover series 3.75 2.25"
  "cast-hover detail-cast 3.75 2.25"
  "episode-hover series-page 3.75 2.25"
  "playlist-menu detail 3.75 2.35"
  "settings-screen home 7.25 2.85 4.15"
  "panel playing 4.75 2.45"
  "home-scroll home 4.25 1.35 1.85 2.35"
  "stats-scroll stats-played 2.25 1.75"
)

failures=()
fail() {
  echo "FAIL $*" | tee -a "$out/lines.txt" >&2
  failures+=("$*")
}

work=$(mktemp -d)
export XDG_RUNTIME_DIR="$work/runtime"
mkdir -m 700 "$XDG_RUNTIME_DIR"

# A clip for the player's screens: a test pattern with a tone, 30 seconds.
media="$work/clip.mkv"
ffmpeg -loglevel error -f lavfi -i testsrc2=size=1280x720:rate=24 -f lavfi -i sine=frequency=440 \
  -t 30 -c:v libx264 -pix_fmt yuv420p -c:a aac "$media"

cat > "$work/sway.conf" << EOF
output HEADLESS-1 resolution $size position 0 0
default_border none
default_floating_border none
xwayland disable
EOF

# No GPU on a runner: wlroots draws with pixman, the window with lavapipe (Vulkan) and the
# player with llvmpipe (OpenGL), both in software.
WLR_BACKENDS=headless WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1 \
  sway -c "$work/sway.conf" > "$out/logs/sway.log" 2>&1 &
sway_pid=$!
trap 'kill "$sway_pid" 2> /dev/null; rm -rf "$work"' EXIT

for _ in $(seq 100); do
  socket=$(find "$XDG_RUNTIME_DIR" -maxdepth 1 -name 'wayland-*' ! -name '*.lock' -printf '%f\n' | head -n1)
  ipc=$(find "$XDG_RUNTIME_DIR" -maxdepth 1 -name 'sway-ipc.*.sock' | head -n1)
  [ -n "$socket" ] && [ -n "$ipc" ] && break
  sleep 0.1
done
if [ -z "${socket:-}" ] || [ -z "${ipc:-}" ]; then
  echo "sway did not start:" >&2
  cat "$out/logs/sway.log" >&2
  exit 1
fi
export WAYLAND_DISPLAY="$socket" SWAYSOCK="$ipc"
unset DISPLAY

lavapipe=$(find /usr/share/vulkan/icd.d -name 'lvp_icd*.json' 2> /dev/null | head -n1)
if [ -n "$lavapipe" ]; then
  export VK_DRIVER_FILES="$lavapipe" VK_ICD_FILENAMES="$lavapipe"
fi
export LIBGL_ALWAYS_SOFTWARE=1

# Seconds since the epoch, with microseconds.
now() { echo "$EPOCHREALTIME"; }

# run NAME QUIT_AT "CAPTURES" ARGS...: one run of the harness, captured at each time (seconds after
# its `PAGE shown` line). One capture is NAME.png; several are NAME-<time>s.png.
run() {
  local name=$1 quit=$2 captures=$3
  shift 3
  local log="$out/logs/$name.log"
  echo "== $name: $*" >> "$out/lines.txt"
  env -u DBUS_SESSION_BUS_ADDRESS \
    XDG_CONFIG_HOME="$(mktemp -d -p "$work")" \
    XDG_DATA_HOME="$(mktemp -d -p "$work")" \
    XDG_CACHE_HOME="$(mktemp -d -p "$work")" \
    timeout $((${quit%.*} + 90)) "$binary" "$@" --no-gpu --media "$media" --quit-at "$quit" > "$log" 2>&1 &
  local pid=$!
  local shown=
  for _ in $(seq 300); do
    if swaymsg -t get_tree 2> /dev/null | jq -e '[.. | objects | select(.pid? != null)] | length > 0' > /dev/null; then
      shown=$(now)
      break
    fi
    kill -0 "$pid" 2> /dev/null || break
    sleep 0.1
  done
  if [ -z "$shown" ]; then
    kill "$pid" 2> /dev/null
    wait "$pid"
    fail "$name: no window appeared (logs/$name.log)"
    return
  fi
  # The page asked, current and drawn: the harness gives itself 30 s for it.
  shown=
  for _ in $(seq 700); do
    if grep -q '^PAGE shown ' "$log"; then
      shown=$(now)
      break
    fi
    kill -0 "$pid" 2> /dev/null || break
    sleep 0.05
  done
  if [ -z "$shown" ]; then
    kill "$pid" 2> /dev/null
    wait "$pid"
    grep -E '^[A-Z]+ ' "$log" >> "$out/lines.txt"
    fail "$name: its page was not reached (logs/$name.log)"
    return
  fi
  local count=0 at file
  for at in $captures; do
    count=$((count + 1))
  done
  for at in $captures; do
    local delay
    delay=$(awk -v s="$shown" -v a="$at" -v n="$(now)" 'BEGIN { d = s + a - n; print (d > 0 ? d : 0) }')
    sleep "$delay"
    if [ "$count" -eq 1 ]; then file="$name.png"; else file="$name-${at}s.png"; fi
    if ! kill -0 "$pid" 2> /dev/null; then
      fail "$name: quit before the capture at ${at}s (logs/$name.log)"
      break
    fi
    if ! grim "$out/$file" 2>> "$log"; then
      fail "$name: grim failed at ${at}s"
    elif [ "$(identify -format '%k' "$out/$file")" -le 1 ]; then
      fail "$name: $file is all one colour"
    fi
  done
  wait "$pid"
  local status=$?
  grep -E '^[A-Z]+ ' "$log" >> "$out/lines.txt"
  # A crash leaves a core where CI points them (screens.yml): its backtrace goes in the log.
  local core
  for core in /tmp/bobine-core.*; do
    [ -e "$core" ] || continue
    gdb -q -batch -ex 'thread apply all bt' "$binary" "$core" >> "$log" 2>&1
    rm -f "$core"
  done
  [ "$status" -eq 0 ] || fail "$name: exit status $status (logs/$name.log)"
}

ulimit -c unlimited 2> /dev/null
started=$(now)
for screen in "${screens[@]}"; do
  case "$screen" in
    playing | up-next) run "$screen" 5 4 --screen "$screen" ;;
    *) run "$screen" 3 2 --screen "$screen" ;;
  esac
done

for screen in "${shape_screens[@]}"; do
  run "$screen-shape" 3 2 --screen "$screen" --shapes
done

for line in "${scenarios[@]}"; do
  read -r scenario screen quit captures <<< "$line"
  run "$scenario" "$quit" "$captures" --screen "$screen" --scenario "$scenario"
done

for line in "${marks[@]}"; do
  read -r screen quit captures <<< "$line"
  run "$screen" "$quit" "$captures" --screen "$screen"
done

swaymsg output HEADLESS-1 resolution "$narrow" > /dev/null
for screen in "${narrow_screens[@]}"; do
  run "$screen-narrow" 3 2 --screen "$screen"
done
for screen in "${shape_screens[@]}"; do
  run "$screen-shape-narrow" 3 2 --screen "$screen" --shapes
done

took=$(awk -v s="$started" -v n="$(now)" 'BEGIN { printf "%d", n - s }')
echo "$(find "$out" -maxdepth 1 -name '*.png' | wc -l) captures in ${took}s" | tee -a "$out/lines.txt"
if [ "${#failures[@]}" -gt 0 ]; then
  printf 'failed: %s\n' "${failures[@]}" >&2
  exit 1
fi
