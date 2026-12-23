## iPhone: `speed-breaker-ios-unsigned.ipa`

Needs iOS 17 or later. **This is an untested prototype: it hasn't run on a real iPhone yet.**

The file isn't signed, so a sideloading tool has to sign it with your own Apple account. **What the app can do depends on that account:**

| You sign with | Installs | Limits for the whole iPhone | Blocking and per-app limits |
|---|---|---|---|
| Free Apple account | Yes, for 7 days at a time | **No** | **No** |
| Paid Apple Developer account, development certificate | Yes, up to a year | Expected | Expected for blocking, unproven for per-app limits |
| Paid account, ad hoc or distribution certificate | Yes | Expected | No |

Limiting needs Apple's Network Extensions permission, and Apple doesn't give it to free accounts. No sideloading tool can get around that. Signed with a free account, the app opens and says that limiting is unavailable.

If you have a paid account:

- **Keep the app extensions** when the tool asks. They do the limiting.
- Use a tool that requests Network Extensions and gives each extension its own profile. From their source code, [Impactor](https://github.com/khcrysalis/Impactor) and SideStore do. AltStore only requests App Groups, so turn on Network Extensions for all four app identifiers in Apple's developer portal and then sign again.
- After installing, the app's Checks tab shows which permissions your copy got.
