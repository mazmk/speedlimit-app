# speed-breaker

Limits how much internet bandwidth a phone and its individual apps can use, and blocks apps from the
internet. All traffic is processed on the phone. There is no VPN server, account, analytics or
backend.

**Status: prototypes for Android and iPhone. Neither has run on a real phone yet.** The Android app
is tested on Linux and on Android emulators, see [the test report](docs/TESTING.md). For the iPhone
app, see [its own page](docs/IOS_PROTOTYPE.md).

| | Android 10 and later | iOS 17 and later, signed with a paid Apple Developer account |
|---|---|---|
| Limits for the whole device | Yes | Expected, untested |
| Limits per app | Yes | Unproven |
| Block single apps | Yes | Expected with a development certificate, untested |

Signed with a free Apple account, the iPhone app opens but can't limit or block anything.

## Install on Android

1. Open [Releases](../../releases) on the phone and download the `.apk`.
2. Allow your browser to install apps when Android asks.
3. Open speed-breaker, turn on **Limiter** and accept Android's VPN request.

To get normal internet back, turn **Limiter** off, press **Stop** in the notification, use the quick
settings tile, or disconnect speed-breaker in Android's VPN settings.

## What the Android app does

- **Dashboard:** the switch, live speeds with a graph, limits for all apps, and the network in use.
- **Apps:** search and sort every app that can use the internet, and set each one to normal, limited
  (with its own download and upload limit) or blocked.
- **Activity:** which apps use the internet right now, and how much each used today, in 7 days and in
  30 days.
- **Settings:** bytes or bits, theme, start after a restart, export, import and reset.

## Install on iPhone

Download `speed-breaker-ios-unsigned.ipa` from [Releases](../../releases) and install it with a
sideloading tool. Read [the install notes](ios/ios-install-notes.md) first, because the Apple account
that signs it decides what the app can do.

## Good to know on Android

- Only one VPN can run at a time, so speed-breaker can't run beside another VPN app.
- Devices connected to the phone's hotspot aren't limited.
- Traffic to devices in your home isn't limited or blocked unless you turn on **Include local
  network**.
- Limits count the data itself, without protocol overhead. The network carries a few percent more.

## Repository

| Path | Contents |
|---|---|
| `android/app` | Compose user interface |
| `android/core` | Units, configuration and rules (plain Kotlin) |
| `android/data` | Settings, app rules and usage history (Room) |
| `android/networking` | VPN service and the C++ packet engine |
| `ios` | iPhone app and its extensions, see [its README](ios/README.md) |
| `docs` | [Feasibility](docs/FEASIBILITY.md), [architecture](docs/ARCHITECTURE.md), [compatibility](docs/COMPATIBILITY.md), [networking](docs/NETWORKING.md), [testing](docs/TESTING.md), [releases](docs/RELEASES.md) |

Build the Android app with JDK 21, the Android SDK, NDK 28.2 and CMake 3.31:

```sh
cd android
./gradlew assembleDebug :core:test testDebugUnitTest
```

All rights reserved, see [LICENSE](LICENSE). Third-party parts are listed in
[THIRD_PARTY.md](THIRD_PARTY.md).
