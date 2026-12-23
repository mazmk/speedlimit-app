# speed-breaker: feasibility report

Research date: 23 December 2026. Covers Phase 1 of the project brief. Updated the same day, after release 0.2.0.

**Scope: personal use.** The app is installed on the owner's own phones from files in GitHub Releases. It won't be published on the App Store or Google Play, so store rules don't limit the design. The brief's bans on private APIs, root and jailbreaking still apply, and nothing below breaks them.

Each claim is marked by how it is known:

- **[Documented]**: stated by Apple, Google or platform source code. Links are in [Sources](#sources).
- **[Inferred]**: follows from documented behaviour, but nobody states it directly.
- **[To verify]**: must be measured on a real device before we rely on it.

**What has been checked since:** on Android 10 and 16 emulators, limits, blocking, owner lookup and DNS work ([TESTING.md](TESTING.md)). Nothing has been confirmed on a real phone, and nothing on iOS.

**Decision on iOS:** the owner chose not to pay for an Apple Developer account. The iPhone app therefore can't limit or block anything. The iOS findings below describe what a paid account would make possible.

## 1. Conclusions

1. **Android can deliver every feature** with no root and no special setup.
2. **With a paid Apple account, iOS looks able to deliver every core feature on the owner's own iPhone.** Apple lifts key restrictions for development-signed builds, which is how a personal app is installed anyway.
3. **On iOS, global limits and app blocking rest on documented behaviour. Per-app speed limits don't yet.** Each step they need is documented separately, but no source shows them working together. A prototype is built, but it can't be tested without a paid account.
4. **iOS needs a paid Apple Developer Program membership.** An individual membership is enough. A free account can't use Network Extensions on iOS.
5. **The iPhone doesn't need to be erased, supervised or managed** for the recommended design.
6. **Neither platform can limit hotspot clients or run beside another VPN app.**

## 2. Capability matrix

For the owner's own devices. **The iOS column assumes a development-signed build from a paid Apple account. With a free account, every iOS limit, block and speed reading is No.**

| Feature | Android 10 and later | iOS 17 and later | iOS evidence |
|---|---|---|---|
| Global download limit | **Yes** | **Yes** | Public API, and shipping apps do it |
| Global upload limit | **Yes** | **Yes** | Same |
| Block individual apps | **Yes** | **Yes** | Apple confirms filters run unrestricted in development builds |
| Per-app download limit | **Yes** | **Likely, unproven** | Documented parts, untested together (4.4) |
| Per-app upload limit | **Yes** | **Likely, unproven** | Same |
| Live global speed | **Yes** | **Yes** | Engine counters |
| Live per-app speed | **Yes** | **Likely, unproven** | Depends on the same mechanism as per-app limits |
| Full list of installed apps | **Yes** | **No** | No public API. Alternative in 4.6 |
| Start after reboot | **Yes**, with Always-on VPN | **Yes**, with VPN On Demand **[To verify]** | |
| Limit hotspot clients | **No** **[To verify per device]** | **No** | Apple: Personal Hotspot has no API |
| Run beside another VPN app | **No** | **No** | |

## 3. Android

### 3.1 How it works

`VpnService` creates a virtual network interface. Apps' outgoing IP packets arrive on a file descriptor, and packets written back are delivered to the apps **[Documented]**. No remote server is required by the API.

An app cannot simply re-send raw IP packets without root. speed-breaker must therefore **end each TCP and UDP flow locally** in a user-space network stack, then open a normal socket to the real destination. Each of those sockets is passed to `protect()`, so its traffic doesn't loop back into the tunnel.

This suits rate limiting well. To slow a download, the engine stops reading from the real socket. The kernel's receive window fills and the server slows down, with no dropped TCP packets and no growing queue.

### 3.2 Identifying the app behind a connection

Destination IP is not a usable identifier, because many apps share the same servers. The supported route is `ConnectivityManager.getConnectionOwnerUid()`, added in Android 10 (API 29). It takes the protocol plus the local and remote address, and returns the owning UID **[Documented]**.

| Property | Consequence |
|---|---|
| Only the active `VpnService` app may call it, and only for apps its VPN applies to | Available to us while the tunnel runs |
| TCP and UDP only | ICMP (ping) can't be attributed, blocked or limited per app |
| Each call is a kernel lookup through the system service | Look up once per new flow and cache it, never per packet |
| It returns a UID, not a package | Apps sharing a UID must be controlled as one group |
| It can miss when a socket has already closed | Unattributed traffic goes in its own visible group |
| **DNS on Android 11 and later:** the platform resolver tags lookups with the requesting app's UID | DNS is normally attributable. Lookups using the enforced-DNS setting still show the DNS system user |
| **DNS on Android 10:** lookups are tagged with the shared DNS system user | A blocked app can still resolve names on Android 10, but can't connect |

The DNS rows come from reading the resolver source for Android 10, 11 and 17, so vendor builds are **[To verify]**.

Before Android 10 the usual method was reading `/proc/net`. Android 10 closed that to apps **[Documented]**, which is a main reason for our minimum version.

**Work done on an app's behalf** belongs to the service that does it. Examples are system download services and push messages delivered through Google Play services. A blocked app may therefore still show a push notification **[Inferred, To verify]**. The blocking screen must say so.

### 3.3 Allowed and disallowed lists do not block anything

| List | What happens to an app that isn't in the tunnel |
|---|---|
| `addAllowedApplication()` | Unlisted apps use the network "as if the VPN wasn't running" |
| `addDisallowedApplication()` | Listed apps use the network "as if the VPN wasn't running" |

Both quotes are from the API documentation. **Excluding an app gives it full, unlimited internet.** A blocked app must stay inside the tunnel, where the engine refuses its flows.

- The two lists can't be combined, and are fixed when the tunnel is created. Changing them means creating a new tunnel.
- If the user turns on "Block connections without VPN", apps outside the tunnel lose connectivity entirely **[Documented]**.
- We must never call `allowBypass()`. Without it, apps can't side-step the tunnel **[Documented]**.
- When a non-bypassable VPN starts to cover an app, Android closes that app's live TCP connections **[Documented in source]**. Existing downloads can't escape a new limit, but they are interrupted once.

### 3.4 Feature by feature

All rows work on ordinary consumer devices with no MDM, and need only the user's VPN consent.

| Feature | APIs | Min. API | Reliability | Main limitation |
|---|---|---|---|---|
| Global download limit | `VpnService`, `protect()`, engine | 14 technically, 29 for us | High for TCP. Medium for UDP, which must be dropped when over the limit | Hotspot clients and system traffic outside the VPN aren't covered |
| Global upload limit | Same | Same | High for TCP, medium for UDP | Large socket buffers can hide short bursts |
| Per-app limits | Above plus `getConnectionOwnerUid()` | 29 | High, except shared UIDs and delegated work | UID granularity |
| Per-app blocking | Same | 29 | High for TCP and UDP | ICMP and delegated work, see 3.2 |
| Live global monitoring | Engine counters. `TrafficStats` totals when the tunnel is off | 29 | High | Tunnel counters and system totals differ slightly by headers |
| Live per-app monitoring | Engine counters per UID | 29 | High for attributed flows | Only while the app is in the tunnel |

### 3.5 Service, permissions and background execution

| Topic | Finding |
|---|---|
| Consent | `VpnService.prepare()` shows a system dialog. Only one app can hold the right. If another VPN takes over, we get `onRevoke()` |
| Foreground service | Required from Android 8. From Android 14 a type is needed, and `systemExempted` explicitly lists VPN apps |
| Start at boot | `systemExempted` isn't among the types Android 15 bars from `BOOT_COMPLETED`. Always-on VPN (Android 7+) is the more reliable route, but only the user can enable it |
| Battery optimization | No exemption should be needed for a foreground VPN service. Some vendors kill services anyway **[To verify]** |
| Metering | Apps targeting Android 10+ have their VPN treated as **metered by default**. We must call `setMetered(false)` to inherit the real network's state, or apps will change behaviour |
| IPv6 | If the tunnel sets up only IPv4, Android blocks IPv6. Both families must be handled |
| Network changes | Real sockets die when Wi-Fi changes to mobile. The engine closes affected flows, and apps reconnect as they normally do |
| Crash | Android restores normal networking when the file descriptor closes, including when the VPN app "is crashed or killed by the system" **[Documented]** |
| Local network, Android 17 | Apps **targeting** API 37 need `ACCESS_LOCAL_NETWORK` to reach LAN addresses. Our engine opens sockets for other apps, so without it their LAN traffic would fail **[Inferred]**. Targeting API 36 avoids this for now |
| VPN exclusions, Android 17 | A new system screen lets users exclude apps from a VPN. It appears only if our app opens it. We should not, because it would let restrictions be bypassed |

### 3.6 Installing without Google Play

| Topic | Effect |
|---|---|
| Installation | Build a signed APK and install it with ADB or by opening the file. Keep the signing key, because updates must use the same one |
| Google Play policy | Doesn't apply. No declaration form, video or target API deadline |
| Listing apps | `QUERY_ALL_PACKAGES` can be used, so every app can be listed, including those without a launcher icon |
| Battery | The app can ask the user directly for a battery optimization exemption |
| Developer verification | Google began requiring verified developers for app installs in some countries in September 2026, and plans to expand globally in 2027. Google says unregistered apps can still be installed with ADB or its "advanced flow" |

### 3.7 Battery and performance

Every tunnelled byte crosses user space twice, so there is a real cost. NetGuard, a mature local-VPN firewall, calls it "hardly noticeable on modern devices" and possibly "unacceptable" on older ones. We have no figures of our own. Two points matter:

- Android attributes tunnelled traffic and its battery use to **our** app, which looks alarming in battery settings. Onboarding should explain it.
- When there's no global limit, only restricted apps need to enter the tunnel. This removes most of the cost, and [ARCHITECTURE.md](ARCHITECTURE.md) uses it.

### 3.8 The built-in Android limiter

Android 13 and later have a "network download rate limit" in developer options. It applies per network to downloads, has no per-app control, and is stored in a global system setting. It isn't a substitute for this product.

## 4. iOS

### 4.1 Why personal use changes the answer

The App Store version of this app could only have offered global limits. Two Apple rules relax for builds signed with a **development** profile:

| Mechanism | App Store build | Development build |
|---|---|---|
| **Content filter**, which sees each connection and the app behind it | Supervised devices, child accounts or MDM only | "These deployment restrictions are disabled for development-signed builds" (Apple) |
| **Per-app VPN**, which routes chosen apps to our extension | MDM only | Can be mapped with the `NETestAppMapping` key, plus a configuration profile installed by hand |

Developers report the same for filters: configuration works from Xcode and fails with "only allowed through profile in production version" in distributed builds.

**The app must be signed with a development certificate from a paid account**, by Xcode or a sideloading tool. TestFlight and other distribution builds lose these abilities. That a sideloading tool's signature is enough is **[Inferred]**, see [IOS_PROTOTYPE.md](IOS_PROTOTYPE.md).

### 4.2 What each mechanism can do

| | Packet tunnel, whole device | Content filter | Per-app proxy |
|---|---|---|---|
| Slow traffic down | **Yes** | **No.** Pausing a flow is macOS-only | **Yes** |
| Block traffic | Only for the whole device | **Yes, per app** | Yes, for mapped apps |
| Know the source app | **No** | **Yes** (`sourceAppIdentifier`) | **Yes** (flow metadata) |
| Covers Apple's own apps | Yes | Generally yes. Apple expects some exceptions | No, except Safari for listed domains |
| Covers App Store apps | Yes | Yes | **Unconfirmed** with `NETestAppMapping` |
| Run at the same time | With the filter **[To verify]** | With the tunnel **[To verify]** | **Not with the whole-device tunnel** |

No single mechanism does everything. The tunnel can slow traffic but can't name the app. The filter can name the app but can't slow it.

### 4.3 Global limits and blocking

**Global limits** use the whole-device packet tunnel. Apple's support team says it doesn't support this use, though its engineer describes the design as one developers use, and similar apps ship on the App Store. For personal use the remaining risk is that an iOS update breaks it and Apple won't help.

**App blocking** uses the content filter: when a blocked app opens a connection, the filter drops it. This works without the tunnel. The filter can also keep watching a rule-controlled app's connections, so a block can cut those already open **[To verify]**.

### 4.4 Per-app speed limits: three routes

**Route A, recommended: tunnel plus filter.** The filter tells the tunnel which app owns each connection.

1. An app opens a connection. The filter sees it with the app's identifier.
2. The filter's data extension can't share information, by Apple's design. It returns the "need rules" verdict, which passes the connection to the filter's **control** extension.
3. The control extension writes the app identifier and the connection's addresses to storage shared with the tunnel.
4. The tunnel matches that to the packets it sees and applies the app's limit.

Every step uses public iOS APIs. The unknowns are:

| Unknown | Why it matters |
|---|---|
| Is the local port available early enough? | It gives an exact match. Apple says the local address may be missing until data arrives. Without it, two apps using the same server at the same moment could be confused |
| Is the app identifier right while a tunnel runs? | One developer reported the filter naming the tunnel's app instead of the real one (FB13764321, 2024). Apple found no reason for it and asked for a bug report |
| Is the handover fast enough? | Early packets are unidentified until the match arrives |

**Route B, fallback: per-app proxy.** iOS sends each mapped app's connections to our extension with the app's identity attached, so there's no guessing. The costs are:

- It can't run with the whole-device tunnel. Apple says only one such VPN can run at a time. The global limit would then cover **only the mapped apps**.
- The app list is fixed when the app is built, so adding an app means rebuilding from Xcode.
- Apple's own apps aren't covered, apart from Safari for listed domains.
- Apple's documentation doesn't say whether App Store apps can be mapped this way. Developers have tried it with Chrome and Firefox, but the thread doesn't report the outcome.

**Route C, last resort: manage the iPhone with MDM.** Per-app VPN is officially supported for managed apps, including App Store apps installed or managed by MDM. It needs our own MDM server and an Apple push certificate, whose signing certificate must be requested from Apple. It also has Route B's limits on the global tunnel and Apple's apps. Supervision isn't required for per-app VPN.

### 4.5 If all three routes fail

Per-app **speed limits** on iOS would then not be possible within the brief's rules. Global limits and per-app blocking would remain. Going further would need a jailbreak, which the brief forbids and we don't recommend. That choice would go back to the owner.

### 4.6 Choosing apps on iOS

iOS has no public API to list installed apps. Instead:

- The filter reports identifiers of apps as they use the network, so the list fills itself in during normal use.
- The app ships with names for common apps. Others show their identifier until the user names them.
- App icons aren't available. We use neutral placeholders, since fetching icons would break the no-network-requests rule.

### 4.7 Setup on the iPhone for limiting and blocking

| Item | Needed? |
|---|---|
| Mac with Xcode, or a sideloading tool | **Yes**, one of them |
| Apple Developer Program, individual | **Yes**, paid yearly |
| Organization account or App Review | No |
| Developer Mode on the phone | Yes |
| VPN and content filter permission prompts | Yes, once each |
| Configuration profile | Only for Route B |
| Erasing or supervising the phone | **No** |
| Reinstalling | At least **once a year**, when the development profile expires |

### 4.8 Limits that remain

- **Memory.** Tunnels have about 50 MiB, reported unchanged on iOS 26. Developer-posted figures for filter extensions are far smaller, at 6 MiB for data and 12 MiB for control on iOS 15. Neither is guaranteed.
- **Coverage.** iOS always keeps some traffic outside the tunnel, including DHCP, captive portals, VoLTE and Apple Watch traffic. Recent iOS 27 reports describe Connectivity Assist and Wi-Fi Calling bypassing tunnels.
- **Filter crashes.** On macOS, Apple says connections are dropped while a filter is unavailable, so a broken filter could cut internet. We must assume the same on iOS and test recovery.
- **iCloud Private Relay** is replaced by the tunnel while it's active.
- **`includeAllNetworks`** stays off, because it drops traffic whenever the tunnel reconnects.
- **iOS updates** can break any of this without notice.

## 5. What neither platform can do

| Feature | Android | iOS |
|---|---|---|
| Limit hotspot clients | No | No |
| Work beside another VPN | No | No |
| Separate apps that share an Android UID | No | Not applicable |
| Limit or block ping per app | No | **[To verify]** |
| Stop the user or system turning the VPN off | No | No |
| Control work done by system services for an app, such as push messages | No | **[To verify]** |
| Hold UDP downloads exactly at the limit | No. Excess is dropped after it reaches the phone | Same |

The last row matters for data plans: dropped bytes were already delivered over the network. Most UDP traffic is QUIC, which slows down when packets are dropped, so the average should still settle near the limit **[To verify]**.

## 6. Risks

| # | Risk | Severity | Response |
|---|---|---|---|
| 1 | Route A can't identify apps reliably | High for iOS per-app limits | Test it first, then fall back to B or C |
| 2 | An iOS update breaks the design, with no Apple support | Medium | Keep a working build, and test before updating iOS |
| 3 | A filter fault cuts internet | Medium | Clear off switch, and instructions for removing the filter in Settings |
| 4 | iOS extensions exceed memory limits | Medium | Hard caps on flows and buffers. Keep filter logic tiny |
| 5 | Engine too slow on fast 5G or Wi-Fi | Medium | Native engine, fast on Linux. Still to be measured on the phone |
| 6 | Android vendor software kills the service | Medium | Always-on VPN and a battery exemption |
| 7 | Yearly signing expiry stops the iOS app | Low | The Checks tab shows the expiry date. There is no advance warning yet |

## 7. Decision

- **Android: go**, with every feature. Release 0.2.0 has them. A test on the Galaxy A55 is the next step.
- **iOS: on hold.** The prototype and an unsigned IPA exist. Going further needs a paid Apple Developer account, and starts with the test of Route A on a real iPhone.

## Sources

Apple:
[TN3120, expected packet tunnel uses](https://developer.apple.com/documentation/technotes/tn3120-expected-use-cases-for-network-extension-packet-tunnel-providers) ·
[TN3134, provider deployment](https://developer.apple.com/documentation/technotes/tn3134-network-extension-provider-deployment) ·
[Local bandwidth pacing question](https://developer.apple.com/forums/thread/844482) ·
[Filter restrictions lifted in development builds](https://developer.apple.com/forums/thread/861200) ·
[Same advice in a second thread](https://developer.apple.com/forums/thread/786122) ·
[Filter works in development, fails in distribution](https://developer.apple.com/forums/thread/827228) ·
[`NETestAppMapping`](https://developer.apple.com/documentation/networkextension/netunnelprovidermanager) ·
[Testing app proxies without MDM](https://developer.apple.com/forums/thread/820572) ·
[Mapping attempt with Chrome and Firefox](https://developer.apple.com/forums/thread/737805) ·
[Only one enterprise VPN at a time](https://developer.apple.com/forums/thread/130626) ·
[One tunnel can't mix modes](https://developer.apple.com/forums/thread/807168) ·
[Wrong app identifier with a tunnel](https://developer.apple.com/forums/thread/750414) ·
[Sharing state between extensions](https://developer.apple.com/forums/thread/729794) ·
[Content filter providers](https://developer.apple.com/documentation/networkextension/content-filter-providers) ·
[`needRules()`](https://developer.apple.com/documentation/networkextension/nefilterdataverdict/needrules()) ·
[`pause()`, macOS only](https://developer.apple.com/documentation/networkextension/nefilterdataverdict/pause()) ·
[Filter crash behaviour](https://developer.apple.com/forums/thread/850772) ·
[Filter memory figures](https://developer.apple.com/forums/thread/763392) ·
[No free-account route on iOS](https://developer.apple.com/forums/thread/825136) ·
[Development build lifetime](https://developer.apple.com/forums/thread/92601) ·
[MDM signing certificate](https://developer.apple.com/help/account/certificates/mdm-vendor-csr-signing-certificate) ·
[Identifying the source app](https://developer.apple.com/forums/thread/794762) ·
[Extension memory limits](https://developer.apple.com/forums/thread/73148?page=2) ·
[Hotspot limiting](https://developer.apple.com/forums/thread/852783) ·
[Connectivity Assist report](https://developer.apple.com/forums/thread/860511) ·
[Network Extension forum, incl. Wi-Fi Calling report](https://developer.apple.com/forums/tags/networkextension?sortBy=newest) ·
[Routing VPN traffic](https://developer.apple.com/documentation/networkextension/routing-your-vpn-network-traffic)

Google:
[VPN guide](https://developer.android.com/develop/connectivity/vpn) ·
[`VpnService` source](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/net/VpnService.java) ·
[`ConnectivityManager` reference](https://developer.android.com/reference/android/net/ConnectivityManager) ·
[Android 10 `/proc/net` change](https://developer.android.com/about/versions/10/privacy/changes) ·
[Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types) ·
[Android 15 boot restrictions](https://developer.android.com/about/versions/15/behavior-changes-15) ·
[Local network permission](https://developer.android.com/privacy-and-security/local-network-permission) ·
[Developer verification](https://android-developers.googleblog.com/2026/03/android-developer-verification-rolling-out-to-all-developers.html)

Platform source read through mirrors:
[Connectivity module](https://github.com/LineageOS/android_packages_modules_Connectivity) ·
[DNS resolver, Android 11](https://github.com/LineageOS/android_packages_modules_DnsResolver) ·
[DNS resolver, Android 17](https://github.com/GrapheneOS/platform_packages_modules_DnsResolver) ·
[netd, Android 10](https://github.com/LineageOS/android_system_netd)

Other:
[Internet Speed Limiter](https://apps.apple.com/app/id6760114671) ·
[Curb](https://mwm.ai/apps/curb-internet-speed-limiter/6779025375) (third-party listing) ·
[Data Stretch](https://play.google.com/store/apps/details?id=app.datapace) ·
[Net Data Blocker](https://play.google.com/store/apps/details?id=app.datablocker) ·
[NetGuard FAQ](https://github.com/M66B/NetGuard/blob/master/FAQ.md) ·
[Android 13 rate limit](https://www.esper.io/blog/android-13-network-throttling-setting) ·
[Android 17 VPN exclusions](https://bayton.org/android/android-17-enterprise-features/)
