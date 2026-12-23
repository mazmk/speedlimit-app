# speed-breaker for iOS

A prototype that limits internet speed on the iPhone itself, without a VPN server. See [ARCHITECTURE.md](../docs/ARCHITECTURE.md) for the design and [IOS_PROTOTYPE.md](../docs/IOS_PROTOTYPE.md) for what is and isn't proven.

| Folder | Contents |
|---|---|
| `SpeedBreaker/` | The app's screens |
| `PacketTunnel/` | Extension that receives the phone's traffic |
| `FilterData/`, `FilterControl/` | Extensions that identify and block apps |
| `Core/` | Swift package with the engine, the limiter and shared types |
| `Config/` | Permissions, build settings and extension descriptions |
| `scripts/` | Builds the unsigned IPA |

## Building

Open `SpeedBreaker.xcodeproj` in Xcode 26 or later. To run it on a phone, choose your team for all four targets and change the bundle identifiers and App Group if Apple says they're taken. Limiting needs a paid team.

For the IPA, run `ios/scripts/build-ipa.sh`. It needs no Apple account.

## Testing

```
cd ios/Core
swift test
swift build -c release --product TunBench && sudo .build/release/TunBench
```

`TunBench` sends real traffic through a real tunnel interface and checks the speeds from outside. `--long` measures for 30 seconds each. Both also run on Linux, where `/dev/net/tun` is needed.

## Third-party code

`Core/Sources/CLwIP/lwip` is an unmodified subset of [lwIP](https://savannah.nongnu.org/projects/lwip/) 2.2.1, under the BSD licence in its `COPYING` file.
