#!/usr/bin/env bash
# Updates v0.23.0 to the new signed build, read-only. Publishes nothing.
set -u
mkdir -p smoke
PKG=app.struthio.nostr
OLD=$(ls old/*x86_64*.apk); NEW=$(ls new/*x86_64*.apk)
fail() { echo "::error::$1"; echo "RESULT FAIL: $1"; adb logcat -d | grep -A25 'FATAL EXCEPTION' | head -60; exit 1; }
dump() { adb exec-out uiautomator dump /dev/tty 2>/dev/null; }
tap() {
  dump > smoke/ui.xml
  python3 - "$1" <<'PY'
import re,subprocess,sys
xml=open('smoke/ui.xml',errors='ignore').read()
for node in re.findall(r'<node [^>]*>',xml):
    if f'text="{sys.argv[1]}"' in node or f'content-desc="{sys.argv[1]}"' in node:
        a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',node).groups())
        subprocess.run(['adb','shell','input','tap',str((a+c)//2),str((b+d)//2)]); print('tapped',sys.argv[1]); sys.exit(0)
print('not found:',sys.argv[1])
PY
  sleep 2
}
start() { adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null; }
ver() { adb shell dumpsys package "$PKG" | grep -m1 versionName | tr -d ' \r'; }
hide() { adb shell dumpsys input_method | grep -q "mInputShown=true" && adb shell input keyevent KEYCODE_BACK; sleep 1; }
adb install "$OLD" || fail "could not install v0.23.0"
echo "OLD $(ver)"
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb logcat -c; start; sleep 10
tap "nsec, ncryptsec, or npub to browse read-only"
adb shell input text npub180cvv07tjdrrgpa0j7j7tmnyl2yr6yr7l8j4s3evf6u64th6gkwsyjh6w6
sleep 1; hide; tap "Sign in"; sleep 30
dump | grep -q "Already have a key" && fail "did not sign in on v0.23.0"
tap "New note"; sleep 2
adb shell input text keptoverupdate; sleep 3; hide
adb shell input keyevent KEYCODE_BACK; sleep 3
adb shell input keyevent KEYCODE_HOME; sleep 3
adb install -r "$NEW" || fail "the new build would not install over v0.23.0"
echo "NEW $(ver)"
adb logcat -c; start; sleep 25
adb exec-out screencap -p > smoke/after.png
adb shell pidof "$PKG" >/dev/null || fail "not running after the update"
dump > smoke/after.xml
grep -q "Already have a key" smoke/after.xml && fail "signed out by the update"
grep -q 'Following' smoke/after.xml && echo "still signed in, home shows" || fail "home does not show"
tap "New note"; sleep 3
dump | grep -q keptoverupdate && echo "draft kept" || fail "the draft was lost"
hide; adb shell input keyevent KEYCODE_BACK; sleep 2
for t in Messages Wallet Notifications Home; do tap "$t"; sleep 3; done
adb shell am force-stop "$PKG"; start; sleep 12
adb shell pidof "$PKG" >/dev/null || fail "not running on the second start"
adb logcat -d | grep -q 'FATAL EXCEPTION' && fail "crashed"
echo "RESULT PASS"
