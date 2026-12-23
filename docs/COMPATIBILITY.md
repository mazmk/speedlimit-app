# SpeedLimit: compatibility

Research date: 23 December 2026. For personal use on the owner's own devices. Reasoning and sources for platform limits are in [FEASIBILITY.md](FEASIBILITY.md).

## 1. Recommended versions

| | Minimum | Target / SDK | Approximate reach |
|---|---|---|---|
| Android | **Android 10 (API 29)** | target 36, compile 37 | 93.9% of devices |
| iOS | **iOS 17** | SDK matching the phone's iOS version | At least 98% in the sample below |

Reach matters less for a personal app. What counts is the owner's own phones, which should be checked against these minimums before Phase 3.

Android reach is [Google's distribution data as republished by Composables](https://composables.com/android-distribution-chart), dated 1 October 2026. iOS reach is from [TelemetryDeck](https://telemetrydeck.com/survey/apple/iOS/majorSystemVersions/) at the end of November 2026: iOS 27 at 60.7%, iOS 26 at 32.2% and iOS 18 at 5.4%. That sample leans towards American and European users of small developers' apps, so treat it as indicative.

## 2. Why Android 10

`getConnectionOwnerUid()` arrives in API 29. It's the supported way to know which app owns a connection, and per-app control is the core of the product. `setMetered()`, `isAlwaysOn()` and `isLockdownEnabled()` arrive in the same release.

| Alternative minimum | Extra reach | Cost |
|---|---|---|
| Android 7 (API 24), the AndroidX default minimum | 5.5 points | A second attribution system based on `/proc/net`, on the oldest and slowest phones |
| **Android 10 (API 29)** | baseline | One supported attribution path |
| Android 11 (API 30) | loses 5.7 points | Gains per-app DNS attribution |

Compile SDK 37 is needed because Compose 1.12 requires it. Target 36 postpones the Android 17 local network permission.

## 3. Android by version

| Version | API | What changes for SpeedLimit |
|---|---|---|
| 10 | 29 | Everything works. DNS isn't attributable to an app, so a blocked app can still resolve names but can't connect |
| 11 | 30 | DNS lookups carry the requesting app's UID. Package visibility rules begin, so `QUERY_ALL_PACKAGES` is declared |
| 12, 12L | 31, 32 | Limits on starting foreground services from the background. Start from the UI, a tile or Always-on VPN |
| 13 | 33 | `excludeRoute()` is available. Notification permission must be requested |
| 14 | 34 | Foreground service type required: `systemExempted` |
| 15 | 35 | Boot restrictions on some service types. `systemExempted` isn't listed among them |
| 16 | 36 | Our target version |
| 17 | 37 | System VPN exclusion screen, which we don't open. `ACCESS_LOCAL_NETWORK` applies once we target 37 |

### Fallbacks

| Missing capability | Fallback |
|---|---|
| `excludeRoute()` below API 33 | Add the routes that cover everything except the local ranges |
| DNS attribution on Android 10 | DNS counts towards the global limit only. The blocking screen explains it |
| Notification permission refused | The service still runs. The app warns that its notification controls are hidden |
| Always-on VPN not enabled | After a reboot, the app turns the limiter back on if it was on before. This can be turned off in the settings |
| Work profile apps | A separate profile has its own VPN, so they aren't covered. State this in the app |

## 4. Why iOS 17

| Constraint | Minimum it sets |
|---|---|
| Packet tunnel and content filter in development builds | iOS 9 |
| Source app identifier in the content filter | iOS 11 |
| SwiftData and the Observation framework | **iOS 17** |

App Store minimums don't apply. If the owner's iPhone runs an older version, the minimum can drop by replacing SwiftData and Observation.

## 5. iOS by version

| Version | What changes for SpeedLimit |
|---|---|
| 17, 18 | Design as described in FEASIBILITY.md, section 4 |
| 26 | Tunnel memory limit reported as unchanged at 50 MiB |
| 27 | Open developer reports of Connectivity Assist and Wi-Fi Calling traffic bypassing tunnels. Must be tested |

### iOS by type of build

| Build | Global limits | App blocking | Per-app limits |
|---|---|---|---|
| **Development, paid account** (our build) | Yes | Yes | Likely, unproven |
| TestFlight, Ad Hoc or App Store | Yes | No, unless supervised | No, unless managed by MDM |
| Free Apple account | No | No | No |

## 6. Features by situation

| Situation | Android | iOS |
|---|---|---|
| Another VPN is active | Starting ours stops the other one. Warn first | Same |
| Another VPN starts while we run | We're stopped. Show "Off, another VPN took over" | Same. App blocking may continue, since it uses the filter **[To verify]** |
| "Block connections without VPN" is on | All apps must be in the tunnel | Not applicable |
| Hotspot clients | Not limited | Not limited |
| Signing expires | Not applicable | The app stops opening after a year. Reinstall from Xcode |
| Tablet or foldable | Same features, adaptive layout | Same features, adaptive layout |
| Emulator or simulator | Useful for basic tests | Real device required for the tunnel and filter |

## 7. How the app presents gaps

- A feature the OS can't provide is described as unavailable, with a one-sentence reason. It never appears as a working-looking switch.
- Status comes from the running engine, never from the saved setting.

## 8. Test devices

| Platform | Test on |
|---|---|
| Android | The owner's own phone, plus emulators for Android 10 and the latest version |
| iOS | The owner's own iPhone |

Each needs Wi-Fi and a mobile data plan. IPv6-only mobile networks should be included if one is available.
