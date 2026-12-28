# Third-party components

| Component | Version | Licence | Where |
|---|---|---|---|
| [lwIP](https://savannah.nongnu.org/projects/lwip/) | 2.2.1, unmodified | BSD 3-clause, see [COPYING](android/networking/src/main/cpp/third_party/lwip/COPYING) | `android/networking/src/main/cpp/third_party/lwip` |
| AndroidX, Jetpack Compose, Kotlin, kotlinx libraries | see [libs.versions.toml](android/gradle/libs.versions.toml) | Apache 2.0 | downloaded by Gradle |
| [Barlow](https://github.com/jpt/barlow) font | from Google Fonts, unmodified | SIL Open Font License 1.1, see [the licence](android/app/src/main/res/raw/barlow_license.txt) | `android/app/src/main/res/font` |
| [Material Symbols](https://github.com/google/material-design-icons) | rounded, weight 500, converted to vector drawables | Apache 2.0 | `android/app/src/main/res/drawable` |

Only the parts of lwIP that end TCP connections are included. They were copied from the source
archive that Ubuntu distributes (`lwip_2.2.1+dfsg1.orig.tar.xz`, SHA-256
`83729c274c499d3348e9fbbe043a3113f3fa8953e7efddc7c21c7fcbb1f2b7b1`). The security fixes that Ubuntu
adds to 2.2.1 as of December 2026 are for MQTT, SNMP, SMTP and 6LoWPAN, none of which are included here.
