#!/usr/bin/env python3
"""Uses the release APK like a person would: sets a limit, turns the limiter on and off, installs
an update and restarts the phone.

    release_check.py <apk> <server address as seen from the device>

LimiterDeviceTest runs in the debug build. The release build is shrunk, which can break calls between
Kotlin and C++, so this checks that the APK people install works too. device_test.sh runs it, with
the test server already up.
"""
import concurrent.futures
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree

PACKAGE = "com.mazmk.speedbreaker"
LIMIT = 64_000
TUNNEL = "10.111.222.1"  # as in SpeedBreakerVpnService
SECONDS = 10


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True, text=True).stdout


def shell(command, check=True):
    return adb("shell", command, check=check)


def screen():
    """Every element on the screen that has text, in order, or nothing if it can't be read."""
    # Fails while the screen is changing, for example when the speeds update.
    shell("rm -f /sdcard/window.xml; uiautomator dump /sdcard/window.xml", check=False)
    xml = shell("cat /sdcard/window.xml", check=False)
    if not xml.startswith("<?xml"):
        return []
    return [node for node in ElementTree.fromstring(xml).iter("node") if node.get("text")]


def find(text):
    """The middle of the first element that shows exactly this text, or None."""
    for node in screen():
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


def expect_limited(when, server):
    observed = download_speed(server)
    print(f"Release build, {when}: limit {LIMIT} B/s, observed {observed} B/s", flush=True)
    assert LIMIT * 0.8 < observed < LIMIT * 1.1, f"the limit doesn't hold {when}"


def speeds_by_app():
    """Download speeds from "Right now" on the Activity screen, by app name."""
    texts = [node.get("text") for node in screen()]
    if "Right now" not in texts or "Data used" not in texts:
        return {}
    texts = texts[texts.index("Right now") + 1:texts.index("Data used")]
    units = {"B": 1, "KB": 1e3, "MB": 1e6}
    speeds = {}
    for name, text in zip(texts, texts[1:]):
        plain = text.replace("\u00a0", " ").replace("\u2060", "")
        if match := re.match(r"↓ ([\d.]+) (B|KB|MB)/s", plain):
            speeds[name] = float(match[1]) * units[match[2]]
    return speeds


def expect_shared_limit(when, server):
    """For when the system's own apps are busy too. They share the limit, so only the sum tells."""
    shell("input keyevent WAKEUP; wm dismiss-keyguard")
    shell(f"am start -W -n {PACKAGE}/.MainActivity")
    tap("Activity")
    with concurrent.futures.ThreadPoolExecutor() as pool:
        download = pool.submit(lambda: [download_speed(server) for _ in range(4)])
        time.sleep(3)
        samples = []
        while not download.done():
            if speeds := speeds_by_app():
                samples.append(speeds)
                print(f"  {speeds}", flush=True)
        observed = max(download.result())
    total = sum(sum(sample.values()) for sample in samples[:-1]) / max(1, len(samples) - 1)
    print(f"Release build, {when}: limit {LIMIT} B/s, observed {observed} B/s, all apps {total:.0f} B/s",
          flush=True)
    assert 0 < observed < LIMIT * 1.1, f"the limit doesn't hold {when}"
    assert LIMIT * 0.8 < total < LIMIT * 1.2, f"all apps together don't get the limit {when}"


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
    expect_shared_limit("after a restart", server)

    tap("Dashboard")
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
