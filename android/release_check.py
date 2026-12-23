#!/usr/bin/env python3
"""Uses the release APK like a person would: sets a limit, turns the limiter on and off, installs
an update and restarts the phone.

    release_check.py <apk> <server address as seen from the device>

LimiterDeviceTest runs in the debug build. The release build is shrunk, which can break calls between
Kotlin and C++, so this checks that the APK people install works too. device_test.sh runs it, with
the test server already up.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree

PACKAGE = "com.mazmk.speedlimit"
LIMIT = 64_000
TUNNEL = "10.111.222.1"  # as in SpeedLimitVpnService
SECONDS = 10


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True, text=True).stdout


def shell(command, check=True):
    return adb("shell", command, check=check)


def find(text):
    """The middle of the first element that shows exactly this text, or None."""
    # Fails while the screen is changing, for example when the speeds update.
    shell("rm -f /sdcard/window.xml; uiautomator dump /sdcard/window.xml", check=False)
    xml = shell("cat /sdcard/window.xml", check=False)
    if not xml.startswith("<?xml"):
        return None
    for node in ElementTree.fromstring(xml).iter("node"):
        if node.get("text") == text:
            left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
            return (left + right) // 2, (top + bottom) // 2
    return None


def tap(text, swipe=None):
    for _ in range(15):
        if place := find(text):
            shell("input tap {} {}".format(*place))
            time.sleep(1)
            return
        if swipe:
            shell(f"input swipe {swipe} 500")
        time.sleep(1)
    raise AssertionError(f"'{text}' isn't on the screen")


def download_speed(server):
    out = shell(f"(echo D; sleep {SECONDS}) | timeout {SECONDS} nc {server} 8000 | wc -c")
    return int(out) // SECONDS


def wait_for(what, seconds, condition):
    end = time.time() + seconds
    while not condition():
        assert time.time() < end, f"{what} took longer than {seconds} s"
        time.sleep(2)


def expect_limited(when, server, attempts=1):
    """The limit is shared by all apps, so while others are busy the speed can be lower, never higher."""
    for _ in range(attempts):
        observed = download_speed(server)
        print(f"Release build, {when}: limit {LIMIT} B/s, observed {observed} B/s", flush=True)
        assert observed < LIMIT * 1.1, f"the limit doesn't hold {when}"
        if observed > LIMIT * 0.8:
            return
        time.sleep(10)
    raise AssertionError(f"too slow {when}")


def main(apk, server):
    adb("uninstall", PACKAGE, check=False)
    adb("install", apk)
    shell(f"appops set {PACKAGE} ACTIVATE_VPN allow")
    shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS", check=False)
    shell(f"am start -W -n {PACKAGE}/.MainActivity")

    tap("Settings")
    tap("Include local network", swipe="500 1600 500 1000")  # the test server counts as local
    tap("Dashboard")
    tap("Download limit", swipe="500 1600 500 1200")
    tap("64 KB/s")
    for _ in range(3):
        shell("input swipe 500 800 500 1800 200")
    tap("Limiter")
    time.sleep(3)
    expect_limited("limiter on", server)

    adb("install", "-r", apk)
    time.sleep(8)
    expect_limited("after an update", server)

    adb("reboot")
    time.sleep(10)
    adb("wait-for-device")
    wait_for("the restart", 180, lambda: shell("getprop sys.boot_completed", check=False)
             .strip() == "1")
    # Android tells apps about the restart only some time later.
    wait_for("the limiter", 120, lambda: TUNNEL in shell("ip addr", check=False))
    time.sleep(10)
    expect_limited("after a restart", server, attempts=10)  # the system's own apps catch up first

    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    shell(f"am start -W -n {PACKAGE}/.MainActivity")
    tap("Limiter")
    time.sleep(2)
    free = download_speed(server)
    print(f"Release build, after turning off: {free} B/s")
    assert free > 3_000_000, "normal speed isn't back"
    adb("uninstall", PACKAGE)


if __name__ == "__main__":
    if sys.argv[1] == "--tap":
        tap(sys.argv[2])
    else:
        main(*sys.argv[1:])
