# iOS prototype: status

23 December 2026. Covers Phase 6 of the brief.

**The prototype has never run on an iPhone.** Limiting needs Apple's Network Extensions permission, which only paid developer accounts get. The owner decided against a paid account, so the device tests are open. The release contains an unsigned IPA.

## What is proven, and where

| Part | Status |
|---|---|
| Rate limits, fairness between apps, rule precedence | Unit tests, with a simulated clock |
| Forwarding TCP and UDP through a real tunnel interface at a set speed | Measured on Linux, and on macOS in every CI run |
| Cutting an app's connections once its owner is known | Measured, with the owner supplied by the test |
| App and extensions build, and the app starts | Checked in every CI run, in the simulator |
| iOS starting the tunnel and the filter | **Not tested** |
| Identifying apps on iOS (Route A in [FEASIBILITY.md](FEASIBILITY.md#44-per-app-speed-limits-three-routes)) | **Not tested.** The app contains the test |
| Speed accuracy, memory and battery on an iPhone | **Not tested** |

## Measurements

Linux, 6 seconds each, loopback server behind the tunnel. These say nothing about accuracy on a phone.

| Scenario | Configured | Measured |
|---|---|---|
| TCP download | 64 / 512 / 5000 KB/s | within 0.5% |
| TCP upload | 64 / 512 / 5000 KB/s | within 0.5% |
| 8 downloads together | 1000 KB/s | within 0.5% |
| UDP download, sender at 4800 KB/s | 1000 KB/s | within 0.5% |
| Limited app beside a busy one, 1024 KB/s global | 256 and 768 KB/s | within 0.5% |
| No limit, download / upload | none | 449 / 301 MB/s in one run |

GitHub's Mac runners repeat these measurements in every CI run, with a tolerance of 5%, or 10% for UDP. They showed that 50 ms of burst credit, the initial value in ARCHITECTURE.md, is too little: when the system paused the process, uploads came out up to 8% slow. The prototype uses 200 ms.

GitHub's Macs are often overloaded and then carry as little as 6 MB/s of uploads without any limit, so a 5 MB/s upload measured 7.7% slow there. A profile showed the engine waiting about 80% of the time, so the machine sets that ceiling. The test therefore measures the unlimited speed first and uses at most a third of it as its highest limit, but at least 1 MB/s. Their speed also changes from one second to the next, so a result that is too slow is measured up to two more times. A result that is too fast fails at once.

Speeds count TCP and UDP contents, not packet headers. Header bytes add a few percent on the network.

## Signing with sideloading tools

| Question | Finding | Basis |
|---|---|---|
| Can a free account sign it so that it limits? | No. The profile lacks Network Extensions | Apple developer forum, linked in FEASIBILITY.md |
| Do tools ask Apple for the permission? | Impactor does, based on the permissions inside the program file. SideStore does for paid teams. AltStore only knows App Groups | Source code, December 2026 |
| Tools that use a certificate and profile you supply, such as Feather and zsign | Each extension needs its own matching profile. A wildcard profile can't include Network Extensions | Source code. The wildcard rule is inferred |
| Does the filter still work after re-signing? | It should with a development certificate, and shouldn't otherwise. Apple's exception depends on development signing and not on Xcode | Apple engineer in [thread 786200](https://developer.apple.com/forums/thread/786200). Not tested |
| What do tools rename? | Bundle identifiers and the App Group. The app reads both from its own signature at run time | Source code, unit tests |

The IPA therefore carries the wanted permissions in an ad hoc signature. Without them, Impactor and SideStore wouldn't request anything.

## The open test: identifying apps

With a suitable signature, the Checks tab counts how many connections are matched to an app, how fast, and how surely. It offers three methods, because Apple doesn't document when the local port is known:

1. **At first data** (default): hold the connection until it sends something, when the port should be known.
2. **At connection:** hold it as soon as it opens. Earliest, but may lack the port.
3. **By report:** don't hold it, and let iOS report it.

The goal is 95% within 100 ms. If no method reaches it, continue with Route B.

## Known gaps

- Ping and fragmented IP packets don't pass the tunnel.
- Blocked apps' UDP is dropped without an error message, so those apps notice slowly.
- Each UDP destination uses its own port on the network. Direct peer-to-peer connections, as in some calls and games, may fall back to relays.
- An app that is already online appears in the list only with its next connection.
- Blocking an app cuts its open connections only if they were matched to it.
- No start after a reboot, history, themes, export or unit choice yet. Those belong to Phase 7.
