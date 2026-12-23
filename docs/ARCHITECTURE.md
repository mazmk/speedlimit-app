# speed-breaker: architecture

Phase 2 of the project brief, updated on 23 December 2026 to match release 0.2.0. Based on [FEASIBILITY.md](FEASIBILITY.md).

| | Android | iOS |
|---|---|---|
| State in 0.2.0 | Every core feature is built | Prototype. With a free Apple account it can't limit or block |
| Tested on | Linux and Android 10 and 16 emulators | Linux and macOS. The app only starts in the simulator |
| Tested on a real phone | Not yet | No |

Results are in [TESTING.md](TESTING.md) and [IOS_PROTOTYPE.md](IOS_PROTOTYPE.md).

## 1. Recommendation

- **Two native apps** with separate UI, storage and VPN integration.
- **The same engine design on both:** a local tunnel that ends each flow on the device, applies the rules, and forwards data through ordinary sockets.
- **All features on Android.** The iOS design aims for the same, but needs a paid Apple Developer account, which the owner decided against. Per-app identification there is untested.
- **Personal use:** installed directly on the owner's devices, not through app stores.
- **Shaping:** hierarchical token buckets with fair queueing between apps and between flows.

```
 app ──packets──▶ tunnel ──▶ user-space ──▶ flow ──▶ rules ──▶ shaper ──▶ protected ──▶ internet
                  interface   TCP/UDP       table    (UID)     up/down     socket
 app ◀─packets── interface ◀── stack    ◀───────────────────── shaper ◀─── socket   ◀── internet
```

## 2. Engine choice

| Option | Verdict |
|---|---|
| Forward raw IP packets | Not possible without root on Android. No supported API on iOS |
| Drop or delay packets without ending flows | Same forwarding problem. Delays also inflate latency |
| **End flows in a user-space stack, relay through sockets** | **Chosen.** Uses public APIs only and gives natural TCP backpressure |

### Which TCP/IP stack

| Stack | Language, licence | For | Against |
|---|---|---|---|
| **lwIP** | C, BSD | Small footprint. A fork is used by hev-socks5-tunnel (MIT), which supports Android and iOS | Manual memory safety. Accepting connections to any address needs a small adaptation |
| gVisor netstack | Go, Apache 2.0 | Memory-safe | Go runtime is tight inside iOS's 50 MiB |
| smoltcp | Rust, 0BSD | Memory-safe, no heap needed | Its README lists missing features, and it isn't aimed at proxying many flows |
| Written in Kotlin / Swift | ours | No native code | TCP is hard to get right, plus garbage collection cost per packet |

**Chosen: lwIP behind a narrow interface**, so it can be swapped. Both platforms use it. On Linux it's far faster than the 200 Mbit/s target, but its speed and battery use on a phone haven't been measured. NetGuard's code can be studied but not copied: it's GPLv3.

Each platform gets its own integration of the stack, and both must pass the same test scenarios. On Android the shaper and accounting are C++ and run in the engine itself, while units, rules and tunnel membership are Kotlin. The reasons are in [NETWORKING.md](NETWORKING.md).

## 3. Packet pipeline

### TCP

1. A SYN arrives from the tunnel.
2. Identify the app, then find its rule. Android looks up the UID. iOS uses the filter, as described in section 8.
3. **Blocked:** answer with a reset, so the app fails quickly. Open no outside socket.
4. **Otherwise:** open a protected socket to the real destination. Complete the app's handshake only after that succeeds, so connection errors stay truthful.
5. Relay both ways through the shaper.

### UDP

- One entry per local and remote address pair, with an idle timeout of 60 s, or 10 s for DNS. Android uses one entry per local port instead, so calls and games keep a stable address.
- Each entry has a small bounded queue. When it's full or packets have waited too long, packets are dropped. QUIC and video calls treat this as a signal to slow down.
- Blocked apps' packets are answered with ICMP unreachable where possible, otherwise dropped.

### DNS

- Queries go to the network's own DNS servers. We run no resolver and keep no log of names.
- DNS bypasses the wait queue but is still counted. Slow lookups make a limited connection feel broken, and the volume is tiny. The exemption is capped at 4 KB/s so it can't be used as a loophole.

### Other traffic

- **ICMP echo** is relayed on Android for connectivity tests. It can't be attributed to an app. The iOS prototype doesn't relay it.
- **Local network** addresses stay outside the tunnel by default, so printing and casting keep working at full speed. On Android, **Include local network** changes this. By default the dashboard says limits apply to internet traffic. Blocked apps can therefore still reach local devices, and the blocking screen says so.
- **IPv6** follows the same path as IPv4 throughout.

## 4. Traffic shaping

### Algorithm

Upload and download have separate, independent shapers. Each has:

- one **global** token bucket, if a global limit is set,
- one bucket **per limited app**,
- **round-robin** service between apps, then between that app's flows.

A block of data moves only when both the app's bucket and the global bucket have tokens. An app waiting on its own bucket is skipped, so it never holds up the others.

### Backpressure

- **TCP download:** without tokens, don't read the outside socket. The server is slowed by the receive window.
- **TCP upload:** without tokens, don't accept more data from the app. The user-space stack's window closes.
- **UDP:** can't be paused, so it uses the bounded queue above.

There is no unbounded queue anywhere.

### Parameters

| Parameter | Android | iOS |
|---|---|---|
| Burst | 50 ms of the configured rate | 200 ms. 50 ms made uploads up to 8% slow on GitHub's Macs |
| Block size | 20 ms of the rate, from 1.4 to 32 KB | 1 to 4 KB, or 16 KB without a limit |
| Connections at once | 1024 TCP and 1024 UDP ports | 512 in total |
| Buffered uploads | 32 MB, then new TCP connections are refused | Bounded by the connection cap |
| Timer | Sleep until the next token is due | Same |

### Why fair queueing is required

We tested both designs with a small model on a Linux host: loopback TCP, 8-second runs, 1024 KiB/s global limit.

| Scenario | Simple nested buckets | With round-robin between apps |
|---|---|---|
| App A limited to 256, app B unlimited with 4 downloads | A **5.5**, B 1018.4 | A **256.0**, B 767.5 |
| App A limited to 512 with 2 downloads, app B unlimited | A 511.9, B 511.9 | A 512.0, B 512.0 |
| A at 256, B at 64, C unlimited with 6 downloads | not run | A 256.0, B 61.0, C 707.0 |

Values are KiB/s. Both designs hold the total to within 0.1%. Simple buckets nearly starve a limited app while others are busy, though, and fair queueing fixes that.

**This validated the algorithm only.** The model wasn't kept. The same scenarios are now unit tests of the shipped shaper and run with real traffic on Linux, where the fair design holds. Accuracy on a phone is still unmeasured.

### Units

- 1 KB/s = 1000 bytes per second = 8 kbit/s. MB and GB are also decimal, which matches how network speeds are sold.
- Limits are stored as whole bytes per second. Units are a display choice only.

## 5. Rules and precedence

| Order | Rule |
|---|---|
| 1 | Master switch off: no limits and no blocks |
| 2 | App blocked: no traffic |
| 3 | App limited: bound by its own limit **and** the global limit |
| 4 | App normal: shares the global limit |
| 5 | Unidentified traffic: shares the global limit, shown as "Unidentified" |

- An app's effective limit is the lower of its own and the global limit. Entering a higher app limit is allowed, and the screen shows what applies.
- App limits are ceilings, not reservations.
- Switching an app back to normal keeps its values.
- If an app shares a UID with others, the rule covers the group and the screen lists the members. If they have different rules, the strictest applies.
- **Failed lookup while any app is blocked (Android):** drop the first packet and look up again when the app retries. If it still fails, refuse the flow. This stops a blocked app slipping through as "unidentified". With no blocks active, the flow is allowed. On iOS the filter blocks by app directly, so this case doesn't arise.
- Changes apply immediately. Existing flows move to the new limit, and flows of a newly blocked app are reset.

## 6. Which apps enter the tunnel (Android)

| Situation | Mode | Reason |
|---|---|---|
| A global limit is set | All apps except ours | The limit must cover everything |
| Only app rules, no global limit | Only the limited and blocked apps | Everything else runs at native speed with no battery cost |
| "Block connections without VPN" is on | All apps except ours | Excluded apps would lose internet |
| "Measure every app" is on | All apps except ours | Only tunnelled traffic can be measured per app |

Blocked and limited apps are **always inside** the tunnel. A unit test checks this over random configurations.

Switching mode creates a new tunnel before closing the old one, which Android supports as a handover. Android closes the TCP connections of apps that newly enter, so those apps reconnect once.

## 7. Android structure

```
android/
  app/          Compose UI, navigation, view models
  core/         models, units, rule precedence (plain Kotlin)
  data/         Room, import and export
  networking/   VpnService, tunnel setup, UID lookup, C++ engine with shaper and lwIP
```

- `core` has no Android dependencies and is tested on the JVM. The engine builds on Linux too, where the shaper is tested with a fake clock and the whole engine with real traffic.
- The service runs in the app's process, so an engine crash also closes the app. A separate process would isolate crashes but complicates state sharing.
- The UI observes one `StateFlow<EngineState>`, published once per second while someone is watching. Otherwise the engine is only checked every 30 s for a stall.
- The configuration is read once when the app starts and kept in memory. Changes apply at once and are
  written in the background, in order.
- Usage is saved every minute and when the limiter stops, as bytes per app and hour. Hours older than
  31 days are deleted on the next save, so WorkManager isn't needed.
- After a restart or an app update, `RestartReceiver` starts the service again if the limiter was on
  and Android still allows it. The quick settings tile uses the same way to start and stop.

**Manifest:** `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE` (to follow the real network on Android 10 and 11), `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, a service protected by `BIND_VPN_SERVICE`, `QUERY_ALL_PACKAGES` to list every app, and `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`. `INTERNET` is needed to forward traffic. The app itself contacts no server.

## 8. iOS structure

```
ios/
  SpeedBreaker/   SwiftUI app
  PacketTunnel/   NEPacketTunnelProvider extension: all speed limits
  FilterData/     NEFilterDataProvider extension: identifies and blocks apps
  FilterControl/  NEFilterControlProvider extension: passes identities on
  Core/           Swift package: Networking (engine, lwIP, sockets), Limiter (shaper), Shared (configuration, state)
```

This is built as a prototype. **None of it has run on an iPhone**, because the Network Extensions permission needs a paid account.

### Identifying apps (Route A)

```
 app opens connection
        │
        ▼
 FilterData ── blocked app? ──▶ drop
        │ app has a limit, or per-app speeds are on
        ▼ "need rules"
 FilterControl ── app + addresses ──▶ App Group ──▶ PacketTunnel ──▶ app's token bucket
```

- The filter allows everything else at once and stays out of the way.
- By default the filter holds a connection until its first data, when the local port should be known. The Checks tab offers two other methods to compare.
- Until a connection is identified, it shares the global limit. If it's never identified, it stays in "Unidentified".
- Matching uses protocol, local port and remote address. If the local port is missing, it uses remote address and time. When two apps fit, the connection stays unidentified and isn't guessed.
- Only the filter blocks apps, so blocking keeps working even when identification for limits fails.
- The shared record holds the current connections only and is overwritten in place.

**The open test.** With a suitable signature, on an iPhone with tunnel and filter both running: does the filter name the right app, is the local port present, and are at least 95% of connections matched within 100 ms? If not, switch to Route B (per-app proxy) and then Route C (MDM), described in [FEASIBILITY.md](FEASIBILITY.md#44-per-app-speed-limits-three-routes). Because the shaper takes an app identifier as input, it doesn't change between routes.

### Other iOS points

- The tunnel uses default routes for IPv4 and IPv6, with local networks excluded. `includeAllNetworks` stays off.
- Configuration is a small versioned JSON file in the App Group, which is easier to read safely from a memory-limited extension than a database.
- Live values reach the app through provider messages while it's open.
- The tunnel's memory target is 30 MiB, not yet measured on an iPhone. The filter data extension keeps no per-connection buffers.
- The Applications screen lists apps as the filter sees them, since iOS can't list installed apps.
- The release holds an unsigned IPA. Blocking and per-app limits need it signed with a development certificate from a paid account. The Checks tab shows what the signature allows and when it expires.

## 9. Stored data

Android uses Room. The iOS prototype stores limits, app rules and the list of apps it has seen, and no usage history.

| Entity | Fields |
|---|---|
| Global settings | limiter on/off, download limit, upload limit, include local network, measure every app, unit, theme, startup preference, created, modified |
| App rule | package name, mode (normal, limited, blocked), download limit, upload limit, created, modified |
| Usage history | hour, app, bytes down, bytes up. No addresses or site names |

- "Unlimited" is stored as null, never as zero.
- Limits are validated from 8 KB/s to 10 GB/s. Lower values make most connections time out. Blocking is a separate mode.
- Android rules are keyed by package name and resolved to a UID when the tunnel starts and when apps are installed or removed.
- Every schema change has a migration and a test. Exported files carry a version number.

## 10. States and failure behaviour

**Principle: fail open.** If the engine can't work, the tunnel closes and normal internet returns. speed-breaker is a utility and not a security product, and losing connectivity is worse than losing a limit. The app must say clearly that restrictions, **including blocks**, are off.

The exception is Android's "Block connections without VPN". If the user enables it, the system cuts internet when our tunnel stops. The app detects it and explains how to turn it off.

| State | Meaning |
|---|---|
| Off | No tunnel, normal internet |
| Permission required | Consent missing or revoked |
| Starting | Not yet enforcing |
| Active | Tunnel up and the engine reports healthy |
| Waiting for network | Tunnel up, no connection |
| Error | Tunnel closed, with reason and next step |

| Event | Response |
|---|---|
| Master switch off | Close the tunnel. Rules are kept but nothing enforces them |
| Engine crash | The OS removes the tunnel. Restart at most 3 times in 5 minutes, then stay off and notify |
| Engine stalled | A watchdog closes the tunnel if the engine stops responding, after 5 s without an answer on Android and 10 s on iOS |
| Another VPN takes over | Stop, show "Another VPN took over", and don't fight to restart |
| Wi-Fi to mobile | Close sockets on the lost network, refresh DNS servers, keep the tunnel |
| Reboot | Android: the app turns the limiter back on if it was on, unless that is switched off in the settings. Always-on VPN also does it. iOS: not built |
| iOS filter stops or misbehaves | Turn the filter off from the app. If the app can't, guide the user to Settings, because a broken filter may cut internet |
| Too many connections or full buffers | Refuse new connections. Nothing reacts to the system's low-memory signals yet |

On Android the notification has a Stop action, and a Quick Settings tile gives a second way out.

## 11. Privacy

- No accounts, analytics, ads or crash-reporting SDK. No requests initiated by the app.
- Addresses and ports live in memory for the life of a flow only.
- Server names are not inspected. The iOS filter reads the app identifier and addresses, and never page content.
- Release builds log no addresses. History can be cleared, and is excluded from cloud backup.

## 12. Testing

| Level | What |
|---|---|
| Unit | Units, shaper with a fake clock, the fairness scenarios in section 4, precedence, tunnel membership, migrations |
| Engine on a computer | Full engine against a Linux tunnel with added delay and loss. Runs in CI |
| Device | Controlled local server and independent measurement, for TCP and UDP, IPv4 and IPv6, Wi-Fi and mobile |

Acceptance targets on a real phone, **none measured yet**:

| Measure | Target |
|---|---|
| TCP average over 30 s | Within 5% of the limit, from 128 KB/s to 5 MB/s |
| UDP average over 30 s | Within 10% |
| Added latency for other apps while one is limited | Under 20 ms |
| Blocked app | Zero successful TCP or UDP internet connections |
| Unlimited throughput | At least 200 Mbit/s on a mid-range phone |
| Memory | Stable over 1 hour of load |

These are goals, not results. [TESTING.md](TESTING.md) has the Linux and emulator results, and the steps for testing on a phone.

## 13. Open questions

| Question | State after 0.2.0 |
|---|---|
| Does lwIP reach the throughput target, and at what battery cost? | Speed is ample on Linux. Open on a phone |
| How often does the owner lookup fail in practice? | It works on emulators. Rate not measured |
| How closely do QUIC downloads follow a limit? | UDP sent at a constant rate holds its limit on Linux. Real QUIC not tested |
| Does Samsung's Android keep the service alive on the Galaxy A55? | Open |
| Does the internet always return at once after stopping? | One unexplained failure on an emulator, see [TESTING.md](TESTING.md) |
| Does Route A identify apps, and can filter and tunnel run together? | Open. Needs a paid Apple account |
| How much traffic bypasses the tunnel on iOS 27? | Open. Needs a paid Apple account |
