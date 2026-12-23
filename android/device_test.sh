#!/usr/bin/env bash
# Runs LimiterDeviceTest on the connected device or emulator, against a server on this computer.
#
#   device_test.sh [server address as seen from the device]     (default: the emulator's host)
#
# Expects the two APKs in apk/, or builds them.
set -euo pipefail
cd "$(dirname "$0")"
server=${1:-10.0.2.2}
out=build/device
mkdir -p "$out"

if [ ! -d apk ]; then
  ./gradlew assembleDebug assembleDebugAndroidTest
  apks=app/build/outputs/apk
else
  apks=apk
fi

python3 networking/src/main/cpp/host/e2e_test.py --server >"$out/server.log" 2>&1 &
trap 'kill $!' EXIT

app=com.mazmk.speedlimit.debug
adb install -r "$(find "$apks" -name app-debug.apk)"
adb install -r "$(find "$apks" -name app-debug-androidTest.apk)"
adb logcat -c
# TEMPORARY diagnosis of name lookups in the tunnel
adb root || true; sleep 3; adb wait-for-device
(adb shell "tcpdump -n -l -i any 'port 53 or port 853 or (port 8000 and (tcp[tcpflags] & (tcp-syn|tcp-rst|tcp-fin) != 0))'" >"$out/tcpdump.txt" 2>&1 &)
sleep 1
adb shell am instrument -w -e server "$server" \
  $app.test/androidx.test.runner.AndroidJUnitRunner | tee "$out/result.txt" || true
adb logcat -d >"$out/logcat.txt" || true
grep -E 'SpeedLimitTest|SpeedLimit ' "$out/logcat.txt" | head -400 || true
echo TCPDUMP; head -c 60000 "$out/tcpdump.txt" || true

# A look at the app itself, with the limiter off and an app list behind it.
adb shell am start -W -n $app/com.mazmk.speedlimit.MainActivity >/dev/null || true
sleep 3
adb exec-out screencap -p >"$out/screen.png" || true
adb shell input swipe 500 1800 500 400 300 || true
sleep 2
adb exec-out screencap -p >"$out/screen-apps.png" || true

# "am instrument" exits with 0 even when tests fail.
grep -q '^OK (' "$out/result.txt"
