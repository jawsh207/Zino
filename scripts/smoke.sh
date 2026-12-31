#!/usr/bin/env bash
# Plays the video of one note in the app, read-only. Publishes nothing.
set -u
REAL=$(command -v adb)
adb() { timeout 60 "$REAL" "$@" </dev/null; }
mkdir -p smoke
PKG=app.struthio.nostr
NOTE=nostr:nevent1qqs954z5d379u7ytmgattcrvpqklrff7te09rplve2q0vt7ajgf5k2spp4mhxue69uhkummn9ekx7mqzyre8t2eh6e8khcphn2zuu4ekqc8pvjcndgyv0u083h4xxw46mp9lux9u5d0
dump() { adb exec-out uiautomator dump /dev/tty 2>/dev/null; }
tap() {
  dump > smoke/ui.xml
  python3 - "$1" <<'PY'
import re,subprocess,sys
xml=open('smoke/ui.xml',errors='ignore').read()
for node in re.findall(r'<node [^>]*>',xml):
    if f'text="{sys.argv[1]}"' in node or f'content-desc="{sys.argv[1]}"' in node:
        a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',node).groups())
        subprocess.run(['adb','shell','input','tap',str((a+c)//2),str((b+d)//2)]); print('STEP tapped',sys.argv[1]); sys.exit(0)
print('STEP not found:',sys.argv[1])
PY
}
texts() { dump | grep -oE '(text|content-desc)="[^"]+"' | grep -iE 'video|another app|retry|played|[0-9]:[0-9]' | tr '\n' ';' | sed "s/^/SCREEN $1: /"; echo; }
adb install app/build/outputs/apk/release/app-x86_64-release.apk
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null; sleep 10
tap "nsec, ncryptsec, or npub to browse read-only"; sleep 2
adb shell input text npub180cvv07tjdrrgpa0j7j7tmnyl2yr6yr7l8j4s3evf6u64th6gkwsyjh6w6; sleep 1
adb shell dumpsys input_method | grep -q "mInputShown=true" && adb shell input keyevent KEYCODE_BACK; sleep 1
tap "Sign in"; sleep 25
adb shell am start -a android.intent.action.VIEW -d "$NOTE" "$PKG" >/dev/null; sleep 15
texts opened; adb exec-out screencap -p > smoke/before.png
adb logcat -c; tap "Play video"
for s in 1 2 3 4 5 6; do adb exec-out screencap -p > smoke/play$s.png; texts "after $s"; done
adb logcat -d | grep -E 'MediaPlayer|GenericSource|FATAL|NuPlayer.*(start|EOS|error)' | grep -v 'MediaPlayer: 	at' | cut -c1-200 | head -20 | sed 's/^/LOGV /'
# with no connection it has to fail, say so, and offer another try that then works
echo "STEP offline part"
adb shell am force-stop $PKG; sleep 1
adb shell am start -a android.intent.action.VIEW -d "$NOTE" "$PKG" >/dev/null; sleep 14
adb shell svc wifi disable; adb shell svc data disable; sleep 4
tap "Play video"; for s in 1 2 3 4; do sleep 12; texts "offline $s"; done
adb shell svc wifi enable; adb shell svc data enable; sleep 12
adb logcat -c; tap "Retry"; for s in 1 2 3; do texts "retried $s"; done
adb logcat -d | grep -E "GenericSource|MediaPlayer: Error|FATAL" | cut -c1-200 | head | sed "s/^/LOGV retry /"
exit 0
