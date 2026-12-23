# Releases

Releases appear on the repository's Releases page. Nothing is sent to Google Play or the App Store.

## Making one

1. Change the number in `VERSION`, for example from `0.1.0` to `0.2.0`, and merge that to `main`.
2. `release.yml` sees that there is no `v0.2.0` tag yet. It builds the apps, creates the tag and
   publishes the release with the files, their SHA-256 sums and notes.

Pushes that leave `VERSION` alone publish nothing.

- **Version:** semantic versioning, shared by Android and iOS. 0.x versions are marked as pre-releases.
- **Build number:** the number of commits on `main`. Android uses it as the version code.

Each release has `speed-breaker-android-<version>.apk`, `speed-breaker-ios-unsigned.ipa` and
`SHA256SUMS.txt`. If either app fails to build, nothing is published. The IPA is built by
`ios-ci.yml` and isn't signed, see [the iPhone install notes](../ios/ios-install-notes.md).

## Android signing

Android installs only signed apps, and installs an update only if it has **the same key** as the
version on the phone.

Without a key in the repository's secrets, each release is signed with a one-time key. It installs
fine, but the older version has to be uninstalled first, which deletes its settings.

To set a permanent key, run this once on a computer with Java, and choose your own password:

```sh
keytool -genkeypair -keystore speedbreaker.jks -alias speedbreaker \
  -keyalg RSA -keysize 4096 -validity 10000 -dname CN=speed-breaker
base64 < speedbreaker.jks | tr -d '\n'
```

Then add three secrets under **Settings > Secrets and variables > Actions**:

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | The output of the second command |
| `ANDROID_KEYSTORE_PASSWORD` | The password |
| `ANDROID_KEY_ALIAS` | `speedbreaker` |

Keep a copy of `speedbreaker.jks` and the password somewhere safe. They can't be read back from GitHub,
and must never be committed.
