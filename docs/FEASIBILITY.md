# SpeedLimit: feasibility report

Research date: 23 December 2026. Covers Phase 1 of the project brief.

Each claim is marked by how it is known:

- **[Documented]**: stated by Apple, Google or platform source code. Links are in [Sources](#sources).
- **[Inferred]**: follows from documented behaviour, but nobody states it directly.
- **[To verify]**: must be measured on a real device before we rely on it.

Nothing here has been run on a phone yet.

## 1. Conclusions

1. **Android can deliver the whole product.** Global limits, per-app limits, per-app blocking and live per-app speeds all work on ordinary phones, without root, through a local `VpnService`. Similar apps are live on Google Play.
2. **iOS can technically deliver global limits and global monitoring, but with real platform risk.** Apple's developer support says it does not support this design. Apps that do it are nevertheless on the App Store today.
3. **iOS cannot deliver per-app limits, per-app blocking or per-app monitoring to ordinary users.** iOS only tells a packet tunnel which app sent the traffic on managed (MDM) devices. This is a platform limit, not an engineering problem.
4. **The iOS app should be submitted from an organization developer account.** App Store guideline 5.4 only lets organizations offer VPN apps.
5. **Neither platform can control hotspot clients, and neither can run beside another VPN app.**

## 2. Capability matrix

| Feature | Android (10 and later) | iOS, ordinary iPhone |
|---|---|---|
| Global download limit | **Supported** | **Possible, at risk** (see 4.2) |
| Global upload limit | **Supported** | **Possible, at risk** |
| Per-app download limit | **Supported** | **Not possible** without MDM |
| Per-app upload limit | **Supported** | **Not possible** without MDM |
| Block individual apps | **Supported** | **Not possible** without MDM. Alternative in 4.4 |
| Live global speed monitoring | **Supported** | **Possible, at risk**. Covers tunnel traffic only |
| Live per-app monitoring | **Supported**, with an "unidentified" group | **Not possible** without MDM |
| List installed apps | **Supported** for apps with a launcher icon | **Not possible** |
| Restart after reboot | **Supported** through Always-on VPN | **Possible** through VPN On Demand **[To verify]** |
| Run alongside another VPN app | **Not possible** | **Not possible** |
| Limit hotspot clients | **Not possible** **[To verify per device]** | **Not possible** |

"Possible, at risk" means the public API can do it and shipping apps do it, but Apple does not support that use and could reject it or break it.

## 3. Android

### 3.1 How it works

`VpnService` creates a virtual network interface. Apps' outgoing IP packets arrive on a file descriptor, and packets written back are delivered to the apps **[Documented]**. No remote server is required by the API.

An app cannot simply re-send raw IP packets without root. SpeedLimit must therefore **end each TCP and UDP flow locally** in a user-space network stack, then open a normal socket to the real destination. Each of those sockets is passed to `protect()`, so its traffic doesn't loop back into the tunnel.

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

### 3.6 Google Play

| Requirement | Effect on us |
|---|---|
| `VpnService` declaration | Form in Play Console with a demo video of up to 90 seconds, plus a mention in the store listing |
| Permitted categories | VPN apps, plus exceptions that include app usage tracking, device security such as firewalls, and network tools |
| Prominent disclosure | In-app and requiring an affirmative action, before collecting personal or sensitive data. We should show it regardless |
| Encryption to the tunnel endpoint | The policy assumes a remote endpoint and doesn't address purely local tunnels. The declaration should say plainly that there isn't one |
| No manipulating other apps' traffic for monetization | Compatible with a product that has no ads |
| `QUERY_ALL_PACKAGES` | Restricted, and refused when narrower visibility will do. We use a `<queries>` launcher-intent declaration instead |
| Target API | API 36 since 31 August 2026 |

**Risk: low to medium.** Data Stretch (per-app bandwidth limits) and Net Data Blocker (per-app blocking) are on Google Play and describe local `VpnService` use. Data Stretch says it does **not** limit uploads, hotspot clients or work-profile apps, so upload limits would set SpeedLimit apart.

### 3.7 Battery and performance

Every tunnelled byte crosses user space twice, so there is a real cost. NetGuard, a mature local-VPN firewall, calls it "hardly noticeable on modern devices" and possibly "unacceptable" on older ones. We have no figures of our own. Two points matter:

- Android attributes tunnelled traffic and its battery use to **our** app, which looks alarming in battery settings. Onboarding should explain it.
- When there's no global limit, only restricted apps need to enter the tunnel. This removes most of the cost, and [ARCHITECTURE.md](ARCHITECTURE.md) uses it.

### 3.8 The built-in Android limiter

Android 13 and later have a "network download rate limit" in developer options. It applies per network to downloads, has no per-app control, and is stored in a global system setting. It isn't a substitute for this product.

## 4. iOS

### 4.1 Which extension types an ordinary iPhone allows

From Apple's TN3134:

| Provider | Minimum iOS | Ordinary iPhone? |
|---|---|---|
| Packet tunnel, whole device | 9 | **Yes** |
| Packet tunnel, per-app mode | 9 | No, managed devices only, and target apps must be installed by MDM |
| App proxy | 9 | No, managed devices only |
| Content filter | 9 | No, supervised only. From iOS 16, also per-app on managed devices |
| Content filter with Screen Time | 15 | Only a child's device in a Family Sharing group |
| DNS proxy | 11 | No, supervised only. From iOS 16, also per-app on managed devices |
| URL filter | 26 | Yes, but it filters URLs. It can't limit speed or select apps |

The whole-device packet tunnel is the only candidate.

### 4.2 Global limits: possible, but Apple won't support it

A developer asked Apple this exact question in September 2026: local, device-wide bandwidth pacing with no remote server. Apple's Developer Technical Support answered:

> "No. Packet tunnel providers are intended to be used for VPN and, by definition, that involves a VPN server. While it may be possible to do what you're trying to do, DTS doesn't support that."

The same reply notes that running a TCP/IP stack in the provider and proxying the flows with standard APIs is an approach developers use. That is the same design as Android. In another thread, Apple calls off-label packet tunnels "brittle", and says App Review has the final say on what ships.

**Evidence in favour.** Two apps on the App Store do this:

| App | First release | Seller | Claims |
|---|---|---|---|
| Internet Speed Limiter, $19.99 | March 2026 | Neuralquark Computing LLP | Local VPN limiting download and upload, on-device only |
| Curb: Internet Speed Limiter, free | June 2026 | Zippy IT Solutions Ltd. | Local packet tunnel, no server |

**Evidence against:**

- Guideline 2.5.1 says APIs must be used "for their intended purposes". Apple has rejected an app under it for "using NEVPNManager APIs without using VPN APIs".
- TN3120 lists filtering, proxying traffic elsewhere and intercepting all DNS as unsupported packet tunnel uses.
- Recent iOS 27 forum reports describe traffic bypassing a tunnel (Connectivity Assist over cellular, and Wi-Fi Calling). Apple had not confirmed or explained them in what we read.

**Decision:** feasible enough to prototype, not safe enough to promise. Get a minimal build through TestFlight and App Review before building the full iOS interface.

### 4.3 Per-app control: not possible

Asked whether iOS can link a network flow to its app in a packet tunnel, Apple answered:

> "Current: No. … Source app information is only available with per-app VPN."

Per-app VPN requires MDM. Asked separately about blocking selected apps in a consumer App Store app, Apple pointed only to URL filters and to Screen Time content filters, which are limited to child accounts.

One competitor advertises "per-app" overrides on iOS. Given Apple's answer, it most likely matches known **server names or addresses** for popular services **[Inferred]**. That can't separate, say, Instagram's app from Instagram in Safari, and it misses shared hosting and encrypted server names. We shouldn't call that per-app control.

### 4.4 Legitimate alternatives on iOS

| Wanted | Closest honest alternative | Trade-off |
|---|---|---|
| Limit one app | Global limit, with presets and Shortcuts automation for when a chosen app opens | Slows everything, not one app. Automation **[To verify]** |
| Block one app's internet | Screen Time shield (`FamilyControls` with individual authorization, `ManagedSettings`) | Blocks **opening** the app, not its network. Distribution needs Apple's approval |
| Per-app usage | None | Point users to Settings > Cellular |
| Limit a service | "Service rules" matched by server name, labelled as services | Approximate, and needs in-memory inspection of names. Not recommended for version 1 |

**Recommendation:** iOS version 1 has global limits only. The Applications tab is replaced by a short explanation of why per-app control isn't available.

### 4.5 iOS features in detail

| Feature | APIs | Min. iOS | Reliability |
|---|---|---|---|
| Global download and upload limit | `NEPacketTunnelProvider`, `NEPacketTunnelFlow`, `NEPacketTunnelNetworkSettings`, `NETunnelProviderManager` | 9 technically, 17 for us | Medium |
| Live global monitoring | Engine counters shared through an App Group or provider messages | Same | Medium. Tunnel traffic only |
| Per-app limit, block or monitor | Per-app VPN and MDM | 9 | Not offered |

- **Entitlement.** `packet-tunnel-provider` needs no special request. Any developer can enable it in Xcode, on both the app and the extension.
- **Memory.** Apple measured a 50 MiB limit for packet tunnels on iOS 16 and says it appears unchanged on iOS 26. It isn't contractual and may be lower on older devices. Exceeding it kills the extension, so buffers must be strictly bounded.
- **Coverage.** iOS always keeps some traffic outside the tunnel, including DHCP, captive portals, VoLTE and Apple Watch traffic. Apps that bind to a specific interface can also bypass default routing.
- **`includeAllNetworks`.** Don't enable it. It drops traffic whenever the tunnel is reconnecting, which conflicts with failing safely.
- **Background.** The system runs the extension independently of the app, so the app can be closed.
- **Battery and performance.** Same double handling as Android. No reliable figures found **[To verify]**.

### 4.6 App Store

| Requirement | Effect on us |
|---|---|
| Guideline 5.4 | VPN apps "may only be offered by developers enrolled as an organization". Apple hasn't said whether a serverless tunnel counts. **Plan for an organization account** |
| Data declaration | A screen before first use must state what data is collected and how it's used. The privacy policy must commit to no sale or disclosure |
| VPN licences | Some territories require one. Availability there needs a legal check |
| Family Controls | Distribution needs a separate approval, if we adopt Screen Time shields |
| Toolchain | Xcode 26 SDK now, iOS 27 SDK from April 2027 (reported by the press from Apple's submission page) |

## 5. What ordinary consumer devices cannot do

| Feature | Android | iOS |
|---|---|---|
| Per-app speed limits | Works | **No** |
| Per-app internet blocking | Works | **No** |
| Per-app traffic monitoring | Works | **No** |
| Listing installed apps | Launcher apps only | **No** |
| Separating apps that share a UID | **No** | Not applicable |
| Per-app control of ping | **No** | **No** |
| Limiting hotspot clients | **No** | **No** |
| Working beside another VPN | **No** | **No** |
| Preventing the user or system from stopping the VPN | **No** | **No** |
| Exact limits on UDP downloads | **No**. Excess is dropped after it reaches the device | **No** |

The last row matters for data plans: bytes dropped on the device were already delivered over the network. Most UDP traffic is QUIC, which backs off when packets are dropped, so the average should still settle near the limit **[To verify]**.

## 6. Blockers and risks

| # | Risk | Severity | Response |
|---|---|---|---|
| 1 | App Review rejects the iOS tunnel | High | Submit a minimal build before building the full interface |
| 2 | An iOS update breaks serverless tunnels, with no Apple support | High | Keep the iOS scope small and test each beta |
| 3 | No organization Apple Developer account | High for iOS | Decide early, since enrolment takes time. Android isn't affected |
| 4 | iOS extension exceeds its memory limit | Medium | Hard caps on flows and buffers |
| 5 | Engine too slow on fast 5G or Wi-Fi | Medium | Native engine, benchmarked in Phase 4 |
| 6 | Vendor Android builds kill the service | Medium | Recommend Always-on VPN and test on several brands |
| 7 | Google Play questions a local-only tunnel | Low to medium | Clear declaration, disclosure and video |

## 7. Decision

- **Android: go.** Build the full feature set, starting with the Phase 4 prototype.
- **iOS: conditional go, global limits only.** Prototype, then test App Review early. Stop or change scope if it's rejected.

## Sources

Apple:
[TN3120, expected packet tunnel uses](https://developer.apple.com/documentation/technotes/tn3120-expected-use-cases-for-network-extension-packet-tunnel-providers) ·
[TN3134, provider deployment](https://developer.apple.com/documentation/technotes/tn3134-network-extension-provider-deployment) ·
[Local bandwidth pacing question](https://developer.apple.com/forums/thread/844482) ·
[Consumer per-app blocking question](https://developer.apple.com/forums/thread/852040) ·
[Identifying the source app](https://developer.apple.com/forums/thread/794762) ·
[Off-label tunnels are brittle](https://developer.apple.com/forums/thread/838967) ·
[Extension memory limits](https://developer.apple.com/forums/thread/73148?page=2) ·
[Entitlement availability](https://developer.apple.com/forums/thread/67613) ·
[Hotspot limiting](https://developer.apple.com/forums/thread/852783) ·
[2.5.1 rejection](https://developer.apple.com/forums/thread/757698) ·
[Connectivity Assist report](https://developer.apple.com/forums/thread/860511) ·
[Network Extension forum, incl. Wi-Fi Calling report](https://developer.apple.com/forums/tags/networkextension?sortBy=newest) ·
[Routing VPN traffic](https://developer.apple.com/documentation/networkextension/routing-your-vpn-network-traffic) ·
[App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/) ·
[Family Controls](https://developer.apple.com/documentation/familycontrols) ·
[Upcoming requirements](https://developer.apple.com/support/upcoming-requirements/)

Google:
[VPN guide](https://developer.android.com/develop/connectivity/vpn) ·
[`VpnService` source](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/core/java/android/net/VpnService.java) ·
[`ConnectivityManager` reference](https://developer.android.com/reference/android/net/ConnectivityManager) ·
[Android 10 `/proc/net` change](https://developer.android.com/about/versions/10/privacy/changes) ·
[Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types) ·
[Android 15 boot restrictions](https://developer.android.com/about/versions/15/behavior-changes-15) ·
[Local network permission](https://developer.android.com/privacy-and-security/local-network-permission) ·
[Play `VpnService` policy](https://support.google.com/googleplay/android-developer/answer/12564964) ·
[Play package visibility policy](https://support.google.com/googleplay/android-developer/answer/10158779) ·
[Play target API](https://developer.android.com/google/play/requirements/target-sdk)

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
[Android 17 VPN exclusions](https://bayton.org/android/android-17-enterprise-features/) ·
[April 2027 App Store requirements](https://www.macobserver.com/news/app-store-ios-13-minimum-target/)
