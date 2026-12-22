#!/usr/bin/env bash
# Asks the accessibility bus (AT-SPI) what it sees of the window, in a headless sway: whether the
# window is listed, whether it stays, and what its tree holds (docs/screens.md). Never on a
# desktop, never on a real bus.
#
#   tools/a11y-probe.sh BINARY OUT_DIR
#
# BINARY is built with `--features harness`. Sway, jq, gdbus, dbus-run-session, at-spi2-core and
# agent-desktop (on PATH, or AGENT_DESKTOP=<path>) are expected; a missing one is written down,
# not fatal. The probe never fails the job: it always exits 0 and writes what went wrong into
# a11y-summary.json. Each answer is OUT_DIR/a11y-<question>.json.
set -uo pipefail

if [ "${1:-}" != --inside ]; then
  binary=$(realpath "$1")
  out=$(realpath -m "$2")
  mkdir -p "$out/logs"
  # One private session bus for the whole probe: the real one, if any, is never reached.
  env -u DBUS_SESSION_BUS_ADDRESS -u AT_SPI_BUS_ADDRESS \
    dbus-run-session -- "$0" --inside "$binary" "$out" > "$out/logs/a11y-probe.log" 2>&1
  echo "a11y probe: exit status $? (logs/a11y-probe.log)"
  exit 0
fi

binary=$2
out=$3
work=$(mktemp -d)
export XDG_RUNTIME_DIR="$work/runtime" XDG_CONFIG_HOME="$work/config" XDG_DATA_HOME="$work/data"
export XDG_CACHE_HOME="$work/cache" AGENT_DESKTOP_HOME="$work/agent-desktop"
export GSETTINGS_BACKEND=memory
mkdir -m 700 "$XDG_RUNTIME_DIR" "$XDG_CONFIG_HOME" "$XDG_DATA_HOME" "$XDG_CACHE_HOME"
pids=()
trap 'kill "${pids[@]}" 2> /dev/null; rm -rf "$work"' EXIT

notes=()
note() {
  echo "NOTE $*"
  notes+=("$*")
}

# The bus launcher with the bus up at once, and the registry; their folder differs between
# distributions.
libexec() { find /usr/libexec /usr/lib -name "$1" -type f -perm -u+x 2> /dev/null | head -n1; }
launcher=$(libexec at-spi-bus-launcher)
registry=$(libexec at-spi2-registryd)
if [ -n "$launcher" ]; then
  "$launcher" --launch-immediately &
  pids+=($!)
else
  note "at-spi-bus-launcher not found"
fi
for _ in $(seq 50); do
  gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
    --method org.a11y.Bus.GetAddress > /dev/null 2>&1 && break
  sleep 0.1
done
if [ -n "$registry" ]; then
  "$registry" &
  pids+=($!)
else
  note "at-spi2-registryd not found"
fi
# On before the window starts, so its adapter is active from its first frame.
gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
  --method org.freedesktop.DBus.Properties.Set org.a11y.Status IsEnabled "<true>" ||
  note "could not set org.a11y.Status.IsEnabled"
enabled=$(gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
  --method org.freedesktop.DBus.Properties.Get org.a11y.Status IsEnabled 2>&1)
echo "IsEnabled before the window: $enabled"

cat > "$work/sway.conf" << EOF
output HEADLESS-1 resolution 1440x810 position 0 0
default_border none
default_floating_border none
xwayland disable
EOF
WLR_BACKENDS=headless WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1 \
  sway -c "$work/sway.conf" > "$out/logs/a11y-sway.log" 2>&1 &
pids+=($!)
for _ in $(seq 100); do
  socket=$(find "$XDG_RUNTIME_DIR" -maxdepth 1 -name 'wayland-*' ! -name '*.lock' -printf '%f\n' | head -n1)
  ipc=$(find "$XDG_RUNTIME_DIR" -maxdepth 1 -name 'sway-ipc.*.sock' | head -n1)
  [ -n "$socket" ] && [ -n "$ipc" ] && break
  sleep 0.1
done
export WAYLAND_DISPLAY="${socket:-}" SWAYSOCK="${ipc:-}"
unset DISPLAY
lavapipe=$(find /usr/share/vulkan/icd.d -name 'lvp_icd*.json' 2> /dev/null | head -n1)
if [ -n "$lavapipe" ]; then
  export VK_DRIVER_FILES="$lavapipe" VK_ICD_FILENAMES="$lavapipe"
fi
export LIBGL_ALWAYS_SOFTWARE=1

# A minute on the home screen, a debug build: it panics where a release build drops a node.
quit=60
timeout $((quit + 60)) "$binary" --screen home --no-gpu --quit-at "$quit" \
  > "$out/logs/a11y-bobine.log" 2>&1 &
bobine=$!
shown=
for _ in $(seq 300); do
  if swaymsg -t get_tree 2> /dev/null | jq -e '[.. | objects | select(.pid? != null)] | length > 0' > /dev/null; then
    shown=$EPOCHREALTIME
    break
  fi
  kill -0 "$bobine" 2> /dev/null || break
  sleep 0.1
done
[ -n "$shown" ] || note "no window appeared"
# The compositor's own window list: the title an assistive tool joins its frame by.
swaymsg -t get_tree 2> /dev/null |
  jq '[.. | objects | select(.pid? != null) | {name, app_id, pid}]' > "$out/a11y-sway-windows.json" ||
  note "could not read sway's windows"

agent=${AGENT_DESKTOP:-$(command -v agent-desktop)}
# ask NAME ARGS...: one question to agent-desktop, its answer in a11y-NAME.json.
ask() {
  local name=$1
  shift
  local file="$out/a11y-$name.json"
  if [ -z "$agent" ]; then
    jq -n --arg e "agent-desktop not installed" '{ok: false, error: $e}' > "$file"
    return
  fi
  echo "== agent-desktop $* (+$(since)s)"
  timeout 30 "$agent" "$@" > "$file" 2>> "$out/logs/a11y-agent-desktop.log"
  echo "status $?"
}
since() { awk -v s="${shown:-$EPOCHREALTIME}" -v n="$EPOCHREALTIME" 'BEGIN { printf "%.1f", n - s }'; }
wait_until() { sleep "$(awk -v s="${shown:-$EPOCHREALTIME}" -v a="$1" -v n="$EPOCHREALTIME" 'BEGIN { d = s + a - n; print (d > 0 ? d : 0) }')"; }

# The registry's own children, without agent-desktop: the plain AT-SPI answer.
registry_children() {
  local address
  address=$(gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
    --method org.a11y.Bus.GetAddress | sed -E "s/^\('(.*)',\)$/\1/")
  echo "== registry children (+$(since)s)"
  gdbus call --address "$address" --dest org.a11y.atspi.Registry \
    --object-path /org/a11y/atspi/accessible/root --method org.a11y.atspi.Accessible.GetChildren
}

wait_until 2
registry_children > "$out/a11y-registry.txt" 2>&1
ask version version
ask status status
ask list-apps list-apps
ask list-windows list-windows --app bobine
ask snapshot snapshot --app bobine
wait_until 5
ask list-apps-5s list-apps
wait_until 15
ask list-apps-15s list-apps
wait_until 45
ask list-apps-45s list-apps
registry_children >> "$out/a11y-registry.txt" 2>&1

wait "$bobine"
status=$?
panic=$(grep -m1 -A1 'panicked at' "$out/logs/a11y-bobine.log" | tr '\n' ' ')
jq -n \
  --arg enabled "$enabled" \
  --arg atspi "$(dpkg-query -W -f '${Version}' at-spi2-core 2> /dev/null)" \
  --arg launcher "$launcher" --arg registry "$registry" --arg agent "$agent" \
  --argjson shown "$([ -n "$shown" ] && echo true || echo false)" \
  --argjson status "$status" --arg panic "$panic" \
  --args '{
    is_enabled_before_window: $enabled, at_spi2_core: $atspi, bus_launcher: $launcher,
    registryd: $registry, agent_desktop: $agent, window_shown: $shown,
    bobine_exit_status: $status, panicked: ($panic != ""), panic: $panic, notes: $ARGS.positional
  }' "${notes[@]}" > "$out/a11y-summary.json"
