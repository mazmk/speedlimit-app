#!/usr/bin/env python3
"""Uses the release APK like a person would: sets a limit, turns the limiter on and off.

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


def main(apk, server):
    adb("uninstall", PACKAGE, check=False)
    adb("install", apk)
    shell(f"appops set {PACKAGE} ACTIVATE_VPN allow")
    shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS", check=False)
    shell(f"am start -W -n {PACKAGE}/.MainActivity")

    tap("Include local network", swipe="500 1600 500 1000")  # the test server counts as local
    for _ in range(3):
        shell("input swipe 500 800 500 1800 200")
    tap("64 KB/s")  # the first one is for downloads
    tap("Limiter")
    time.sleep(3)
    limited = download_speed(server)
    tap("Limiter")
    time.sleep(2)
    free = download_speed(server)

    print(f"Release build: limit {LIMIT} B/s, observed {limited} B/s, after turning off {free} B/s")
    assert LIMIT * 0.8 < limited < LIMIT * 1.1, "the limit doesn't hold"
    assert free > 3_000_000, "normal speed isn't back"
    adb("uninstall", PACKAGE)


if __name__ == "__main__":
    main(*sys.argv[1:])
