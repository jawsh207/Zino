#!/usr/bin/env bash
# Store screenshots of Zino, run on an emulator by .github/workflows/screenshots.yml:
#   bash scripts/screenshots.sh path/to/app.apk
# Signs in read-only with a public npub (the same one the smoke test uses), so nothing can be
# published, then walks through the feeds, a thread, search, settings and the wallet and
# saves each screen as a PNG in $RUNNER_TEMP/shots. What shows comes live from relays, so the
# pictures are looked over before any are used. Steps that don't work are skipped with a
# warning.
set -u
APK=$1
OUT=${RUNNER_TEMP:-/tmp}/shots
mkdir -p "$OUT"
DUMP=/sdcard/ui.xml
N=0

# Prints the centre of an on-screen element as "x y". Ways to name it:
#   find_node TEXT                    text or description is exactly TEXT (the first one)
#   find_node containing TEXT         text contains TEXT
#   find_node last TEXT               the last element that is exactly TEXT
#   find_node below ANCHOR TEXT       the first TEXT lower on screen than ANCHOR
#   find_node matching REGEX          text or description matches REGEX, ignoring case
# A screen that is still animating can make the dump fail, so it tries three times.
find_node() {
  local try
  for try in 1 2 3; do
    if adb shell uiautomator dump "$DUMP" > /dev/null 2>&1 && adb exec-out cat "$DUMP" > "$OUT/ui.xml" 2> /dev/null; then
      python3 - "$OUT/ui.xml" "$@" <<'PY' && return 0
import re, sys, xml.etree.ElementTree as ET
args = sys.argv[2:]
mode = args[0] if args[0] in ("containing", "last", "below", "matching") and len(args) > 1 else "exact"
if mode != "exact":
    args = args[1:]
try:
    nodes = list(ET.parse(sys.argv[1]).iter("node"))
except ET.ParseError:
    sys.exit(1)
def box(n):
    m = re.findall(r"\d+", n.get("bounds", ""))
    return tuple(map(int, m)) if len(m) == 4 else None
def named(n, t):
    return t in (n.get("text"), n.get("content-desc"))
hits = []
floor = -1
if mode == "below":
    anchor = next((box(n) for n in nodes if named(n, args[0]) and box(n)), None)
    if anchor is None:
        sys.exit(1)
    floor, args = anchor[3], args[1:]
for n in nodes:
    b = box(n)
    if not b or b[1] < floor:
        continue
    if mode == "matching":
        hit = any(re.search(args[0], v or "", re.I) for v in (n.get("text"), n.get("content-desc")))
    elif mode == "containing":
        hit = args[0] in (n.get("text") or "")
    else:
        hit = named(n, args[0])
    if hit:
        hits.append(b)
if not hits:
    sys.exit(1)
x1, y1, x2, y2 = hits[-1] if mode == "last" else hits[0]
print((x1 + x2) // 2, (y1 + y2) // 2)
PY
    fi
    sleep 1
  done
  return 1
}

# Scrolls down until find_node's arguments are on screen (up to eight swipes).
scroll_to() {
  local i
  for i in 1 2 3 4 5 6 7 8; do
    find_node "$@" > /dev/null && return 0
    adb shell input swipe 540 1700 540 900 400
    sleep 1
  done
  echo "::warning title=Screenshots::Couldn't find \"$*\" after scrolling."
  return 1
}

# Taps what find_node finds; says so either way.
tap() {
  local at
  if at=$(find_node "$@"); then
    adb shell input tap $at
    echo "Tapped: $*"
    return 0
  fi
  echo "::warning title=Screenshots::Couldn't find \"$*\" on screen; skipped that step."
  return 1
}

# Saves the screen as the next numbered picture, named after what it shows.
shot() {
  if [ -n "${PKG:-}" ] && ! adb shell dumpsys activity activities | grep -m1 topResumedActivity | grep -q "$PKG"; then
    echo "::warning title=Screenshots::Another app is on screen; skipped \"$1\"."
    adb shell am start -W -n "$LAUNCH" > /dev/null; sleep 3
    return 0
  fi
  demo_mode # again each time: once at the start doesn't always stick
  sleep 1
  N=$((N + 1))
  local file
  file=$(printf '%s/%02d-%s.png' "$OUT" "$N" "$1")
  adb exec-out screencap -p > "$file"
  echo "Saved $(basename "$file")"
}

# A tidy status bar, as in store pictures: full battery and signal, no notification icons. The
# clock is left real, so it agrees with any time the app shows.
demo_mode() {
  adb shell settings put global sysui_demo_allowed 1
  adb shell am broadcast -a com.android.systemui.demo -e command enter > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command network -e mobile show -e datatype none -e level 4 > /dev/null
  adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false > /dev/null
}

# Grants every runtime permission the app asks for, so no permission prompts get in the way.
grant_all() {
  for p in $(adb shell dumpsys package "$1" | sed -n '/requested permissions:/,/install permissions:/p' | grep -o 'android\.permission\.[A-Z_]*\|com\.android\.voicemail\.permission\.[A-Z_]*' | sort -u); do
    adb shell pm grant "$1" "$p" > /dev/null 2>&1 || true
  done
}

# Presses keys in order, each found by the label it shows (the last match, since a display above
# the keys can show the same text).
press() {
  local k
  for k in "$@"; do tap last "$k" > /dev/null || echo "::warning title=Screenshots::No key \"$k\"."; done
}

# Puts the keyboard away if one is showing (Back would otherwise leave the screen).
hide_keyboard() {
  if adb shell dumpsys input_method | grep -q "mInputShown=true"; then
    adb shell input keyevent KEYCODE_BACK
    sleep 1
  fi
}
PKG=app.struthio.nostr
NPUB=npub180cvv07tjdrrgpa0j7j7tmnyl2yr6yr7l8j4s3evf6u64th6gkwsyjh6w6

adb install "$APK" || { echo "::error::Couldn't install the APK."; exit 1; }
# Gesture navigation, as on a phone set up today.
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural
grant_all "$PKG"
read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /' | tr -d '\r')
LAUNCH=$(adb shell cmd package resolve-activity --brief "$PKG" | tail -1 | tr -d '\r')
adb shell am start -W -n "$LAUNCH" > /dev/null
sleep 8
shot welcome
tap "nsec, ncryptsec, or npub to browse read-only"
adb shell input text "$NPUB"
sleep 1
hide_keyboard
# The button wakes up once the key has been read; try until the welcome screen has gone.
for i in 1 2 3 4; do
  tap "Sign in" > /dev/null
  sleep 8
  find_node "Already have a key" > /dev/null || break
done
sleep 25
# Every picture after this one must be Zino's own screen.
on_zino() { adb shell dumpsys activity activities | grep -m1 topResumedActivity | grep -q "$PKG"; }
on_zino && ! find_node "Already have a key" > /dev/null || { echo "::error title=Screenshots::Zino didn't sign in."; exit 1; }
shot following

if tap Trending; then
  sleep 15
  shot trending
  # A thread: tap the text of the first post on screen.
  adb shell input tap $((W / 2)) $((H * 30 / 100))
  sleep 8
  shot thread
  adb shell input keyevent KEYCODE_BACK
  sleep 3
fi

# Back on Zino's screen if a Back went one too far.
ensure_zino() {
  on_zino || { adb shell am start -W -n "$LAUNCH" > /dev/null; sleep 4; }
}

ensure_zino
if tap "Search notes, people, #tags"; then
  sleep 3
  # The search screen has its own box; tap it so the text lands there.
  tap matching "search" > /dev/null
  sleep 1
  adb shell input text "%23photography"
  adb shell input keyevent KEYCODE_ENTER
  sleep 15
  hide_keyboard
  shot search
  adb shell input keyevent KEYCODE_BACK
  sleep 2
fi
ensure_zino
if tap Settings; then sleep 3; shot settings; adb shell input keyevent KEYCODE_BACK; sleep 2; fi
ensure_zino
if tap Wallet; then sleep 4; shot wallet; fi

adb shell cmd uimode night yes
sleep 3
ensure_zino
tap Home && sleep 3
tap Trending && sleep 10
shot trending-dark
adb shell cmd uimode night no

ls -la "$OUT"/*.png
