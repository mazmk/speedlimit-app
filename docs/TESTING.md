# Testing

## What has been verified

- **Engine on Linux:** limits, blocking and recovery work with real TCP, UDP, DNS, IPv4 and IPv6
  traffic, with and without added delay and packet loss.
- **App on Android 10 and Android 16 emulators:** consent, the service, the tunnel, finding out which
  app owns a connection, limits, blocking and name lookups work.

**Not verified until someone runs it on a phone:** accuracy over real Wi-Fi and mobile networks,
moving between them, battery use, long sessions, manufacturers' background limits, restart after a
reboot, and the highest speed a phone reaches.

## Levels

| Level | Where | What it proves |
|---|---|---|
| Unit | `core`, `shaper_test`, `packet_test` | Units, rules, which apps enter the tunnel, routes, limiter maths, packet parsing |
| Storage | `StoresTest`, on a computer with Robolectric | Settings and history survive a restart, and settings from 0.1 are taken over |
| Interface | `AppTest`, on a computer with Robolectric | Every screen, with a stand-in for the engine's state. Pictures go to `android/app/build/screens` |
| Engine | `e2e_test.py`, on Linux | The shipped engine with real traffic through a real tunnel |
| Device | `LimiterDeviceTest` | Consent, service, tunnel, owner lookup, limits, blocking, history and the quick settings tile on Android |
| Release build | `release_check.py` | The shrunk APK holds a limit when set through the interface, after an update and after a restart |
| Phone | Manual, below | Everything that needs a real radio, battery and manufacturer software |

In the engine tests, speeds are measured by the programs at each end and never by the engine. The
first second is left out, because it contains the allowed burst.

## Results

### Engine on Linux

GitHub's Ubuntu runners, 23 December 2026, 8 seconds per run, KB/s. The largest error is 3.4%.

| Scenario | Limit | Ideal | 40 ms | 40 ms, 0.5% loss |
|---|---|---|---|---|
| Across a tunnel change | 500 | 499.3 | 500.5 | not run |
| App A, limited, busy network | 256 | 256.0 | 255.9 | 256.7 |
| App B, limited, busy network | 64 | 64.0 | 64.0 | 64.0 |
| App C, takes the rest | 704 | 712.0 | 714.1 | 706.9 |
| App limit above global | 200 | 200.2 | 200.2 | 200.0 |
| App limit only, download | 200 | 200.0 | 200.0 | 200.2 |
| App limit only, upload | 100 | 99.8 | 99.8 | 99.8 |
| Lowered during a download | 100 | 100.0 | 100.0 | not run |
| Raised during a download | 1000 | 1000.0 | 999.9 | not run |
| TCP download | 64 | 64.0 | 64.0 | 64.0 |
| TCP download | 128 | 128.0 | 128.0 | 128.0 |
| TCP download | 512 | 512.0 | 511.8 | not run |
| TCP download | 1000 | 1000.0 | 1000.4 | not run |
| TCP download | 5000 | 4999.8 | 4999.8 | not run |
| TCP download, 4 connections | 64 | 64.0 | 64.0 | 64.0 |
| TCP download, 4 connections | 128 | 128.0 | 127.8 | 128.0 |
| TCP download, 4 connections | 512 | 513.7 | 514.3 | not run |
| TCP download, 4 connections | 1000 | 999.8 | 1003.6 | not run |
| TCP download, 4 connections | 5000 | 5000.1 | 5000.8 | not run |
| TCP download, IPv6 | 512 | 511.6 | 512.0 | not run |
| TCP upload | 64 | 63.9 | 63.9 | 63.9 |
| TCP upload | 128 | 127.9 | 127.7 | 127.7 |
| TCP upload | 512 | 511.1 | 511.5 | not run |
| TCP upload | 1000 | 999.3 | 999.6 | not run |
| TCP upload | 5000 | 4999.3 | 4999.8 | not run |
| TCP upload, IPv6 | 256 | 255.9 | 255.9 | not run |
| UDP download | 128 | 128.0 | 128.0 | 128.0 |
| UDP download | 1000 | 1000.0 | 1000.0 | 966.1 |
| UDP download, IPv6 | 512 | 512.0 | 512.0 | not run |
| UDP upload | 128 | 128.0 | 128.2 | 127.6 |
| UDP upload | 1000 | 1000.8 | 1000.0 | 995.7 |

| Other measurement | Ideal | 40 ms | 40 ms, 0.5% loss |
|---|---|---|---|
| DNS while saturated, added ms | 0.1 | 0.1 | 0.1 |
| Unlimited download, Mbit/s | 4636.6 | 813.1 | 181.6 |
| The same download without speed-breaker, Mbit/s | 43805.8 | 819.8 | 66.8 |
| Unlimited upload, Mbit/s | 3353.9 | 757.4 | 7.4 |
| The same upload without speed-breaker, Mbit/s | 14729.1 | 13.1 | 7.0 |

"40 ms" is the round-trip time, and loss applies in each direction. The lossy run leaves out scenarios
that need more speed than one TCP connection reaches there. The unlimited figures describe the
runner's processor and swing widely with delay or loss, so they say nothing about phones.

Other scenarios check blocking for TCP, UDP and DNS, ending a blocked app's open connections, data
integrity, 300 simultaneous connections, truthful connection errors, ping, a network change and a
tunnel change. They also run with address and undefined-behaviour checks turned on.

### Android emulators

Measured on GitHub's emulators on 23 December 2026, in four CI runs (commits f6e829f, a45afa0, fb72769
and 6773024). Speeds are in bytes per second, as the lowest and highest of the four runs.

| Check | Configured | Android 10 (API 29) | Android 16 (API 36) |
|---|---|---|---|
| Download, all apps | 512000 | 495706 to 512344 | 511360 to 512981 |
| Download after changing the limit while running | 128000 | 127838 to 128269 | 128068 to 128239 |
| Upload, shell only | 256000 | 255710 to 256478 | 229881 to 256253 |
| Download, one limited app | 256000 | 257720 to 257920 | 241800 to 256520 |
| Download, blocked app | 0 | 0 | 0 |
| UDP reply reaches a blocked app | no | no | no |
| DNS resolves through the tunnel | yes | yes | yes |

No result was more than 0.8% above its limit. The lowest was 10% below, an upload on Android 16. That
row counts only the test's own upload, and other apps may have used part of the limit. An emulator
uses a virtual network, so this says nothing about Wi-Fi, mobile data, battery use or Samsung's
background limits.

The release APK was then used through its interface with a limit of 64000 B/s for all apps (commit
d72b471):

| Moment | Android 10 | Android 16 |
|---|---|---|
| After turning the limiter on, one app | 64260 | 61188 |
| After installing an update | 64120 | 61188 |
| After restarting the phone, all apps together | 63957 | 63660 |

After the restart on Android 16, five apps of the system shared the limit with the test, which got 13300
B/s. The restart was checked with the limiter's own count for that reason.

**One unexplained failure.** In the a45afa0 run on Android 16, a download that started one second after
stopping the limiter got no data for its three seconds. The test ended there, so it isn't known when
the connection came back or why it failed. It didn't happen again in 80 further stops, 40 on each
version, with connections opened 0 to 1.6 seconds after stopping. The device test now stops the limiter
five times in every run, and logs the connection's error and Android's routes if it happens again.

## Running them

```sh
cd android
./gradlew :core:test testDebugUnitTest

cd networking/src/main/cpp            # Linux only, needs root for the tunnel
cmake -S . -B /tmp/host -G Ninja && ninja -C /tmp/host && ctest --test-dir /tmp/host
sudo python3 host/e2e_test.py /tmp/host --seconds 8 --report /tmp/report.md
sudo python3 host/e2e_test.py /tmp/host --delay 40 --loss 0.5
```

## Testing on a phone

### Quick check, five minutes

1. Install the APK, turn on **Limiter**, and set the download limit to 1 MB/s.
2. Run a speed test in the browser. It should show about 8 Mbit/s for download, and normal upload.
3. Set an upload limit of 256 KB/s and repeat. Upload should show about 2 Mbit/s.
4. Set both to Unlimited. Set one app to **Blocked**, open it, and check that it can't load anything
   while other apps can.
5. Set that app to **Limited** and check that its own limit applies.
6. With a limit active, turn Wi-Fi off so the phone moves to mobile data. Pages should load again
   within a few seconds.
7. Press **Stop** in the notification. The speed test should be back to normal. If pages don't load
   within a few seconds, please note how long it takes and whether turning Wi-Fi off and on helps.

### Measured check, with a computer

This gives numbers for the report. Turn on USB debugging, connect the phone, and have the phone and
the computer on the same Wi-Fi. Then, with the computer's own Wi-Fi address:

```sh
cd android
./device_test.sh 192.168.1.20
```

It installs a separate debug version, and runs the same test as the emulators. Results are in
`build/device`.

Please note the phone model, Android version and network type next to any result.
