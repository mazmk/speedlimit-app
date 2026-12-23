# SpeedLimit

Limits how much internet bandwidth a phone and its individual apps can use, and blocks apps from the
internet. All traffic is processed on the phone. There is no VPN server, account, analytics or
backend.

**Status: Android prototype.** It is tested on Linux and on Android emulators, and **not yet on a
real phone**. See [the test report](docs/TESTING.md).

| | Android 10 and later | iOS |
|---|---|---|
| Limits for the whole device | Yes | Separate work in progress |
| Limits per app | Yes | Not possible on an ordinary iPhone |
| Block single apps | Yes | Not possible on an ordinary iPhone |
| Live speeds | Whole device and per app | Separate work in progress |

## Install on Android

1. Open [Releases](../../releases) on the phone and download the `.apk`.
2. Allow your browser to install apps when Android asks.
3. Open SpeedLimit, turn on **Limiter** and accept Android's VPN request.

To get normal internet back, turn **Limiter** off, press **Stop** in the notification, or disconnect
SpeedLimit in Android's VPN settings.

## Good to know

- Only one VPN can run at a time, so SpeedLimit can't run beside another VPN app.
- Devices connected to the phone's hotspot aren't limited.
- Traffic to devices in your home isn't limited or blocked unless you turn on **Include local
  network**.
- Limits count the data itself, without protocol overhead. The network carries a few percent more.

## Repository

| Path | Contents |
|---|---|
| `android/app` | Compose user interface |
| `android/core` | Units, configuration and rules (plain Kotlin) |
| `android/data` | Saved settings |
| `android/networking` | VPN service and the C++ packet engine |
| `docs` | [Feasibility](docs/FEASIBILITY.md), [architecture](docs/ARCHITECTURE.md), [compatibility](docs/COMPATIBILITY.md), [networking](docs/NETWORKING.md), [testing](docs/TESTING.md), [releases](docs/RELEASES.md) |

Build with JDK 21, the Android SDK, NDK 28.2 and CMake 3.31:

```sh
cd android
./gradlew assembleDebug :core:test
```

All rights reserved, see [LICENSE](LICENSE). Third-party parts are listed in
[THIRD_PARTY.md](THIRD_PARTY.md).
