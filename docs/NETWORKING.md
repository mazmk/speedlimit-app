# Networking: the Android engine

How the design in [ARCHITECTURE.md](ARCHITECTURE.md) was built. The code is in
`android/networking/src/main/cpp/engine`.

## Files

| File | Role |
|---|---|
| `shaper` | Token buckets and round-robin service. No Android or socket code, tested with a fake clock |
| `packet` | Reads and builds IP, UDP, ICMP and TCP reset packets |
| `engine` | Event loop, flows, rules, owner lookups |
| `../jni` | Bridge to `NativeEngine.kt` |
| `../host` | Tests and a Linux harness that runs the same engine |

## Threads

One thread owns all flow state, so there are no locks on the data path. It sleeps in `epoll` until a
packet, a socket, a command or a timer needs it. Two helper threads ask Android who owns a new
connection and create its protected socket, because both are calls into other processes.

lwIP's own timer runs only while a connection needs it, so idle connections don't wake the phone.

## How a limit works

- A transfer may start when both the app's bucket and the global bucket are above zero. It may take
  them below zero, and that debt is repaid before the next one. The average is therefore exact
  whatever the packet sizes are.
- One transfer is 20 ms worth of data, between 1.4 KB and 32 KB. Savings are capped at 50 ms.
- Every app gets the same number of bytes per turn, and an app waiting for its own bucket is skipped.
- **TCP download:** we stop reading the real socket, and the server slows down.
- **TCP upload:** we stop giving the app new window space, and the app slows down.
- **UDP:** the queue holds 150 ms of data (at least 12 KB), and nothing older than 500 ms is sent.
  The rest is dropped.

## Decisions made while building

| Decision | Reason |
|---|---|
| The shaper is C++, not Kotlin as first planned | It runs for every block of data on the engine's thread. This way the exact code that ships is also what the Linux tests measure |
| lwIP handles TCP only | UDP and ping need no state machine, and staying out of lwIP keeps them simple |
| lwIP is unmodified | For each connection the engine opens a listener on the server's address, then feeds in the original SYN |
| One outside socket per app-side UDP port, not per destination | Calls and games need a stable public address to connect directly to each other |
| DNS goes to a virtual address inside the tunnel | The engine forwards it to the current network's servers, so changing network needs no new tunnel |
| MTU is 1500 | One thread handled several Gbit/s on a desktop processor at this size |

## Known limits

- UDP packets larger than 1472 bytes arrive in fragments and are dropped. QUIC, calls and games stay
  below this size.
- Traffic is counted without headers. A network counter shows a few percent more.
- A TCP server can send about 64 KB before a new limit slows it down.
- UDP over the limit has already used the network, and mobile data, when it is dropped.
- At most 1024 TCP connections and 1024 UDP ports at once. New TCP connections beyond that are refused.
- An app's traffic can only be told apart by UID, so apps that share one share a rule.
- Ping can't be attributed, so a blocked app could still ping. It carries no useful traffic.
