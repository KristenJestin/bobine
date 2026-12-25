#!/usr/bin/env bash
# Asks the accessibility bus (AT-SPI) what it sees of the window, in a headless sway: whether the
# window is listed, whether it stays, what its tree holds on the main screens, and whether a
# button can be pressed by its name (docs/screens.md). Never on a desktop, never on a real bus.
#
#   tools/a11y-probe.sh BINARY OUT_DIR
#
# BINARY is built with `--features harness`. Sway, jq, gdbus, dbus-run-session, at-spi2-core and
# agent-desktop (on PATH, or AGENT_DESKTOP=<path>) are expected, ffmpeg for the player's clip; a
# missing one is written down, not fatal. The probe never fails the job: it always exits 0 and
# writes what went wrong, and the verdict of each check, into a11y-summary.json. Each answer is
# OUT_DIR/a11y-<question>.json.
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

# The player plays a clip: a test pattern, silent, one frame a second, longer than the film's
# resume point (1 h 12 min) that its Resume button starts from.
media=()
if ffmpeg -loglevel error -f lavfi -i testsrc2=size=320x180:rate=1 -t 4500 -c:v libx264 \
  -pix_fmt yuv420p "$work/clip.mkv"; then
  media=(--media "$work/clip.mkv")
else
  note "no clip for the player (ffmpeg)"
fi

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

# start SCREEN QUIT: the harness on SCREEN, a debug build (it panics where a release build drops
# a node), until QUIT seconds. `shown` is when its page showed; its log is
# logs/a11y-bobine-SCREEN.log, or logs/a11y-bobine-NAME.log with a third argument NAME. A fourth
# argument is the harness's scenario, which acts on the window from there.
start() {
  local screen=$1 quit=$2
  log="$out/logs/a11y-bobine-${3:-$screen}.log"
  timeout $((quit + 60)) "$binary" --screen "$screen" ${4:+--scenario "$4"} --no-gpu \
    "${media[@]}" --quit-at "$quit" > "$log" 2>&1 &
  bobine=$!
  shown=
  for _ in $(seq 600); do
    if grep -q '^PAGE shown ' "$log"; then
      shown=$EPOCHREALTIME
      break
    fi
    kill -0 "$bobine" 2> /dev/null || break
    sleep 0.05
  done
  [ -n "$shown" ] || note "$screen: its page was not reached"
}

# finish SCREEN: waits for the harness to quit; its exit status and its panic, if any, are kept.
statuses='{}'
panics=()
finish() {
  wait "$bobine"
  local status=$?
  statuses=$(jq -c --arg s "$1" --argjson v "$status" '. + {($s): $v}' <<< "$statuses")
  local panic
  panic=$(grep -m1 -A1 'panicked at' "$log" | tr '\n' ' ')
  [ -z "$panic" ] || panics+=("$1: $panic")
}

# snapshot SCREEN: the whole tree of the window in a11y-snapshot-SCREEN.json, and its named
# nodes, flat, in a11y-names-SCREEN.json.
snapshot() {
  ask "snapshot-$1" snapshot --app bobine --max-depth 60
  jq '[.. | objects | select(.role? != null)
       | {role, name: (.name // null), value: (.value // null), ref: (.ref_id // null)}]' \
    "$out/a11y-snapshot-$1.json" > "$out/a11y-names-$1.json" 2> /dev/null ||
    echo '[]' > "$out/a11y-names-$1.json"
}

# check NAME SCREEN FILTER: the verdict of the check NAME, a jq FILTER over the screen's named
# nodes that gives the list of what is missing.
checks='[]'
check() {
  local missing
  missing=$(jq -c "$3" "$out/a11y-names-$2.json" 2> /dev/null) || missing='["the snapshot could not be read"]'
  echo "CHECK $1 ($2): missing $missing"
  checks=$(jq -c --arg n "$1" --arg s "$2" --argjson m "$missing" \
    '. + [{name: $n, screen: $s, ok: ($m == []), missing: $m}]' <<< "$checks")
}
# The names, among those asked, that no node of the screen carries.
lacks() { echo "[$1] - [.[].name]"; }
# verdict NAME SCREEN OK MISSING [HARNESS]: a check judged by something other than the tree; the
# harness line that tells is kept with it.
verdict() {
  checks=$(jq -c --arg n "$1" --arg s "$2" --argjson ok "$3" --arg m "$4" --arg h "${5:-}" \
    '. + [{name: $n, screen: $s, ok: $ok, harness: $h, missing: (if $ok then [] else [$m] end)}]' <<< "$checks")
}

# The registry's own children, without agent-desktop: the plain AT-SPI answer.
address=$(gdbus call --session --dest org.a11y.Bus --object-path /org/a11y/bus \
  --method org.a11y.Bus.GetAddress | sed -E "s/^\('(.*)',\)$/\1/")
registry_children() {
  echo "== registry children (+$(since)s)"
  gdbus call --address "$address" --dest org.a11y.atspi.Registry \
    --object-path /org/a11y/atspi/accessible/root --method org.a11y.atspi.Accessible.GetChildren
}

# atspi_find NAME_REGEX ROLE_REGEX: the first node, walking the window's tree with plain gdbus,
# whose name matches and whose AT-SPI role number matches (AccessKit answers GetRole, not
# GetRoleName: 40 password text, 43 push button, 62 toggle button); prints `bus path role`. What
# agent-desktop normalises (a password field shows as a text field) is read here as it is.
atspi_find() {
  local queue=() node name role bus path bus2 path2 seen=0
  while read -r bus path; do
    [ -n "$bus" ] && queue+=("$bus $path")
  done <<< "$(gdbus call --address "$address" --dest org.a11y.atspi.Registry \
    --object-path /org/a11y/atspi/accessible/root --method org.a11y.atspi.Accessible.GetChildren |
    grep -oE "\('[^']*', (objectpath )?'[^']*'\)" | sed 's/objectpath //' | tr -d "()' " | tr ',' ' ')"
  while [ "${#queue[@]}" -gt 0 ] && [ "$seen" -lt 3000 ]; do
    node=${queue[0]}
    queue=("${queue[@]:1}")
    seen=$((seen + 1))
    read -r bus path <<< "$node"
    name=$(gdbus call --address "$address" --dest "$bus" --object-path "$path" \
      --method org.freedesktop.DBus.Properties.Get org.a11y.atspi.Accessible Name 2> /dev/null |
      sed -E "s/^\(<'(.*)'>,\)$/\1/")
    role=$(gdbus call --address "$address" --dest "$bus" --object-path "$path" \
      --method org.a11y.atspi.Accessible.GetRole 2> /dev/null | sed -E 's/^\(uint32 ([0-9]+),\)$/\1/')
    echo "$bus $path [$role] $name" >> "$out/a11y-walk.txt"
    if [[ "$name" =~ ^($1)$ ]] && [[ "$role" =~ ^($2)$ ]]; then
      echo "$bus $path $role"
      return 0
    fi
    while read -r bus2 path2; do
      [ -n "$bus2" ] && queue+=("$bus2 $path2")
    done <<< "$(gdbus call --address "$address" --dest "$bus" --object-path "$path" \
      --method org.a11y.atspi.Accessible.GetChildren 2> /dev/null |
      grep -oE "\('[^']*', (objectpath )?'[^']*'\)" | sed 's/objectpath //' | tr -d "()' " | tr ',' ' ')"
  done
  return 1
}

# 1. The home screen for a minute: whether the window is listed, stays, and what it holds.
start home 60
# The compositor's own window list: the title an assistive tool joins its frame by.
swaymsg -t get_tree 2> /dev/null |
  jq '[.. | objects | select(.pid? != null) | {name, app_id, pid}]' > "$out/a11y-sway-windows.json" ||
  note "could not read sway's windows"
wait_until 2
registry_children > "$out/a11y-registry.txt" 2>&1
ask version version
ask status status
ask list-apps list-apps
ask list-windows list-windows --app bobine
snapshot home
check the_home_exposes_its_rows_and_cards home \
  "$(lacks '"Search", "Home", "Movies", "Downloads", "Account"') + (if any(.[]; .role == \"list\" and .name != null) then [] else [\"a named list\"] end) + (if any(.[]; (.role | test(\"link\")) and .name != null) then [] else [\"a named card\"] end)"
wait_until 5
ask list-apps-5s list-apps
wait_until 15
ask list-apps-15s list-apps
wait_until 45
ask list-apps-45s list-apps
registry_children >> "$out/a11y-registry.txt" 2>&1
finish home

# 2. The other main screens, one snapshot each, two seconds after their page showed.
password_role=
for screen in login detail playing downloads; do
  start "$screen" 12
  wait_until 2
  snapshot "$screen"
  if [ "$screen" = login ]; then
    echo "== login (+$(since)s)" >> "$out/a11y-walk.txt"
    password_role=$(atspi_find Password '[0-9]+' | cut -d' ' -f3-)
    echo "the field named Password: ${password_role:-not found}"
  fi
  finish "$screen"
done
check the_film_page_exposes_its_actions detail \
  "$(lacks '"Back", "Watched", "Favorite", "Add to playlist"') + (if any(.[]; .name != null and (.name == \"Play\" or (.name | startswith(\"Resume\")))) then [] else [\"Play\"] end)"
check the_player_exposes_its_controls playing \
  "$(lacks '"Back", "Seek", "Back 10 seconds", "Forward 10 seconds", "Audio and subtitles", "Settings", "Fullscreen"') + (if any(.[]; .name == \"Play\" or .name == \"Pause\") then [] else [\"Play or Pause\"] end)"
check the_downloads_expose_their_lines downloads \
  "(if any(.[]; (.role | test(\"list.?item|option\"; \"i\")) and .name != null) then [] else [\"a named line\"] end) + (if any(.[]; .name == \"Pause\" or .name == \"Resume\" or .name == \"Play\") then [] else [\"a line's button\"] end)"
# agent-desktop shows a password field as a text field: its AT-SPI role is read with gdbus.
check the_password_field_has_no_value login \
  "(if \"$password_role\" == \"40\" then [] else [\"a password field (AT-SPI role $password_role, not 40)\"] end) + [.[] | select(.name == \"Password\" and .value != null and .value != \"\") | \"no value on the password\"]"
# The series page: its episodes are a named list of named items, each with its watched button.
start series-page 12
wait_until 2
snapshot series-page
finish series-page
check the_series_page_exposes_its_episodes_as_a_list series-page \
  "$(lacks '"Watched"') + (if any(.[]; .role == \"list\" and .name == \"Episodes\") then [] else [\"a list named Episodes\"] end) + (if any(.[]; (.role | test(\"list.?item|option\"; \"i\")) and .name != null) then [] else [\"a named episode\"] end)"

# The Stats page, with the server's plugin and from the played items alone: its title, its facts,
# its lists and its charts, each named with the figure it shows.
for screen in stats stats-played; do
  start "$screen" 12
  wait_until 2
  snapshot "$screen"
  finish "$screen"
done
# named WANTED: the [role, name] pairs (regular expressions) that no node of the screen carries.
named() {
  echo ". as \$all | [$1 | .[] as [\$r, \$n] | select(any(\$all[]; (.role | test(\$r; \"i\")) and ((.name // \"\") | test(\$n))) | not) | \"\(\$r) \(\$n)\"]"
}
stats_named='["heading", "^Stats$"], ["^list$", "^Hours watched$"], ["^list$", " in review$"], ["^list$", "^Most watched movies$"], ["^list$", "^Genres$"], ["list.?item|option", "^This week, [0-9]"], ["list.?item|option", "^Top title, "], ["link", ", [0-9]"]'
check the_stats_page_exposes_its_facts_and_charts stats \
  "$(named "[$stats_named, [\"^list$\", \"^By day of the week$\"], [\"list.?item|option\", \"^Mon, \"], [\"^list$\", \"^By hour$\"], [\"list.?item|option\", \"^00:00, \"]]")"
check the_stats_from_played_items_expose_their_facts stats-played \
  "$(named "[$stats_named, [\"list.?item|option\", \"^Drame, [0-9]\"]]")"

# The search palette, open and typed into: a dialog with its field and its results as a list.
start home 8 palette search
wait_until 3.9
snapshot palette
finish palette
check the_search_palette_exposes_its_field_and_results palette \
  "(if any(.[]; .name == \"Search\" and (.role | test(\"dialog\"; \"i\"))) then [] else [\"a dialog named Search\"] end) + (if any(.[]; .name == \"Search movies, series, people\" and (.role | test(\"text|entry|search\"; \"i\"))) then [] else [\"its field\"] end) + (if any(.[]; .role == \"list\" and .name == \"Results\") then [] else [\"a list named Results\"] end) + (if any(.[]; .name == \"Le Dernier Hiver\" and (.role | test(\"list.?item|option\"; \"i\"))) then [] else [\"a result\"] end)"

# A click at the corner of a poster, with the bus on: the card's buttons are in the tree, unseen,
# and the pointer goes through them to the card, which opens the film (the harness's scenario
# clicks there as the compositor would; its next line says which page it is on).
start library 10 card-corner card-corner
wait_until 2
snapshot card-corner
finish card-corner
check the_cards_corner_buttons_stay_in_the_tree card-corner \
  "$(lacks '"Favorite", "Watched", "Add to playlist"')"
after=$(grep -m1 '^[A-Z]* after the click:' "$log")
[[ "$after" == "PAGE after the click:"* ]] && opened=true || opened=false
verdict a_click_at_a_cards_corner_opens_the_film card-corner "$opened" "the film's page after the click" "$after"

# No node of any screen holds what only requests may: a token, a stream address.
# (A field's placeholder may be an example address: addresses as such are not looked for.)
leaks=$(cat "$out"/a11y-names-*.json | grep -c -i -E 'token|api_key|apikey|/Videos/|/Audio/|static=true')
checks=$(jq -c --argjson n "$leaks" \
  '. + [{name: "no_secret_in_the_tree", screen: "all", ok: ($n == 0), missing: (if $n == 0 then [] else ["\($n) lines hold a token or an address"] end)}]' <<< "$checks")

# 3. "Play" pressed by its name on the film page moves the harness to the player. The harness's
# film was started: the page's play button reads "Resume from …", first in the tree, before the
# cards' own Play.
press_play() {
  local ref
  ref=$(jq -r '.data as $d | [.. | objects
      | select(.name? != null and (.name == "Play" or (.name | startswith("Resume from")))
          and (.role? | test("button")))
      | .ref_id? // .ref? // empty | strings][0] // empty
      | if test(":") then . else "@\($d.snapshot_id):\(ltrimstr("@"))" end' \
    "$out/a11y-snapshot-press.json" 2> /dev/null)
  if [ -z "$ref" ]; then
    note "play_can_be_pressed_by_name: no Play button with a ref"
    return
  fi
  ask click click "$ref"
}
# The same, through AT-SPI's own Action.DoAction on that node, found with gdbus: what an agent
# can do where agent-desktop's click cannot.
do_action_play() {
  local found
  echo "== press (+$(since)s)" >> "$out/a11y-walk.txt"
  found=$(atspi_find "Play|Resume from[^']*" '43|62') || return 1
  read -r bus path _ <<< "$found"
  echo "== DoAction on $found"
  gdbus call --address "$address" --dest "$bus" --object-path "$path" \
    --method org.a11y.atspi.Action.DoAction 0
}
in_player() { jq -e 'any(.[]; .name == "Seek")' "$out/a11y-names-$1.json" > /dev/null 2>&1; }
start detail 30 press
wait_until 2
ask snapshot-press snapshot --app bobine --max-depth 60
press_play
wait_until 6
snapshot after-click
by=
if in_player after-click; then
  by=agent-desktop
else
  note "play_can_be_pressed_by_name: agent-desktop's click did not reach the player"
  if do_action_play > "$out/a11y-do-action.txt" 2>&1; then
    wait_until 10
    snapshot after-do-action
    in_player after-do-action && by=do-action
  else
    note "play_can_be_pressed_by_name: no Play node found through gdbus"
  fi
fi
wait "$bobine"
statuses=$(jq -c --argjson v "$?" '. + {"detail-press": $v}' <<< "$statuses")
left=$(grep -m1 '^PAGE left detail' "$log")
# What the fake server heard: a play started is the player reached.
plays=$(grep -m1 '^PLAYS ' "$log")
[[ "$plays" == *started:* ]] || by=
pressed=$([ -n "$by" ] && [[ "$left" == *Player* ]] && echo true || echo false)
checks=$(jq -c --argjson ok "$pressed" --arg by "$by" --arg left "$left" --arg plays "$plays" \
  '. + [{name: "play_can_be_pressed_by_name", screen: "detail", ok: $ok, by: $by, harness: $left, plays: $plays,
         missing: (if $ok then [] else ["the player after Play"] end)}]' <<< "$checks")

jq -n \
  --arg enabled "$enabled" \
  --arg atspi "$(dpkg-query -W -f '${Version}' at-spi2-core 2> /dev/null)" \
  --arg launcher "$launcher" --arg registry "$registry" --arg agent "$agent" \
  --argjson statuses "$statuses" --argjson checks "$checks" \
  --argjson panics "$(printf '%s\n' "${panics[@]}" | jq -R . | jq -s 'map(select(. != ""))')" \
  --args '{
    is_enabled_before_window: $enabled, at_spi2_core: $atspi, bus_launcher: $launcher,
    registryd: $registry, agent_desktop: $agent, all_found: all($checks[]; .ok),
    checks: $checks, exit_statuses: $statuses, panicked: ($panics != []), panics: $panics,
    notes: $ARGS.positional
  }' "${notes[@]}" > "$out/a11y-summary.json"
