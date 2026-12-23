#!/usr/bin/env bash
# Runs LimiterDeviceTest on the connected device or emulator, against a server on this computer.
#
#   device_test.sh [server address as seen from the device]     (default: the emulator's host)
#
# Expects the debug and test APKs in apk/, or builds them. Checks a signed release APK there too.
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

app=com.mazmk.speedbreaker.debug
# A freshly booted emulator can restart its system services once more.
until adb shell pm path android 2>/dev/null | grep -q '^package:' && sleep 5 &&
  adb install -r "$(find "$apks" -name app-debug.apk)"; do
  sleep 5
done
adb install -r "$(find "$apks" -name app-debug-androidTest.apk)"
adb logcat -c
adb shell am instrument -w -e server "$server" \
  $app.test/androidx.test.runner.AndroidJUnitRunner | tee "$out/result.txt" || true
adb logcat -d >"$out/logcat.txt" || true
grep -E 'SpeedBreakerTest' "$out/logcat.txt" || true

# A look at the app itself, with the limiter off.
adb shell am start -W -n $app/com.mazmk.speedbreaker.MainActivity >/dev/null || true
sleep 3
adb exec-out screencap -p >"$out/screen.png" || true
for tab in Apps Activity Settings; do
  python3 release_check.py --tap "$tab" || true
  sleep 2
  adb exec-out screencap -p >"$out/screen-$tab.png" || true
done

# "am instrument" exits with 0 even when tests fail.
if ! grep -q '^OK (' "$out/result.txt"; then
  echo "What Android and speed-breaker logged about the network:"
  grep -E ' (SpeedBreaker[A-Za-z]*|Vpn|VpnService|ConnectivityService|netd|Netd|AndroidRuntime) *:' \
    "$out/logcat.txt" | tail -n 300 || true
  exit 1
fi

release=$(find "$apks" -name app-release.apk)
if [ -n "$release" ] && ! python3 release_check.py "$release" "$server"; then
  adb exec-out screencap -p >"$out/release.png" || true
  adb logcat -d | grep -E ' (SpeedBreaker|AndroidRuntime|DEBUG) *:|com\.mazmk\.speedbreaker' | tail -n 100 || true
  exit 1
fi
