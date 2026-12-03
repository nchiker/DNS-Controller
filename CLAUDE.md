# DNS Controller (app.dnscontroller)

Android app that switches Private DNS (AdGuard DoT hostnames) by network. Kotlin, Compose, one module `:app`.

- Toolchain: `source env.sh` (shares the Filen JDK 21 + Android SDK). Build + test + APKs: `scripts/build.sh` -> `dist/`.
- Release key: `~/APK-Keys/dns-controller/` (outside the repo; unsigned release if missing). Never commit it.
- Test phone: Pixel 4a `0A121JEC203530` (use `adb -s`). It is shared with other projects; Private DNS is device-wide, so always finish with the app's "Restore original settings" (original there: hostname `dns.adguard.com`). Never touch the 10a.
- Logic lives in `core/` (pure, unit-tested). `system/Coordinator.kt` is the only place that reads state, decides and applies.
- Debug builds include `DebugReceiver` (src/debug) for adb-driven tests; release does not.
- Read `docs/` for architecture, testing results and Android limitations before changing behaviour.
