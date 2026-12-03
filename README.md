# DNS Controller

Android app (`app.dnscontroller`) that switches the phone's Private DNS between AdGuard DNS-over-TLS hostnames depending on the current network. For example: filtering on untrusted Wi-Fi and mobile data, Private DNS off on a trusted home Wi-Fi.

It does not run a VPN and has no foreground service. It changes two system settings, `Settings.Global` `private_dns_mode` and `private_dns_specifier`, and reacts to network and settings changes through system callbacks.

## Download

**[⬇ Download the latest APK](https://github.com/nchiker/DNS-Controller/releases/latest/download/dns-controller.apk)** (`dns-controller.apk`, always the newest release). Release notes and older versions: [Releases](https://github.com/nchiker/DNS-Controller/releases).

First install:

1. Open the link on the phone (or copy the file to it) and install it. Android asks you to allow installs from your browser or file manager.
2. Grant the DNS permission once from a computer with `adb` (USB debugging on):
   ```sh
   adb shell pm grant app.dnscontroller android.permission.WRITE_SECURE_SETTINGS
   ```
   The app shows this command on its Home screen until it is done. See [One-time permission grant](#one-time-permission-grant).
3. Open DNS Controller and follow [First run](#first-run).

Later updates install from inside the app (Settings → Updates).

Documentation:

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): how the code is organised and how a change flows through it.
- [docs/TESTING.md](docs/TESTING.md): unit tests, device results, and the integration plan.
- [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md): common problems and the Android limitations.

## Requirements

- Android 10 or later (`minSdk` 29). Built for `targetSdk` 36.
- A computer with `adb` and USB debugging enabled on the phone, for the one-time permission grant.
- JDK 21 and the Android SDK. `env.sh` points at the toolchain in `~/.local/share/filen-jdk21` and `~/.local/share/filen-android-sdk`; edit it if yours is elsewhere.
- Optional: an AdGuard DNS account and API key, for the Sites sync.

## Build

```sh
source env.sh
scripts/build.sh
```

`scripts/build.sh` runs the unit tests (`./gradlew :app:testDebugUnitTest`), then builds the debug and release APKs and copies them to:

- `dist/dns-controller-debug.apk`
- `dist/dns-controller-release.apk`

The release build is signed with the key described in `~/APK-Keys/dns-controller/keystore.properties` (path can be overridden with `DNSCONTROLLER_KEYSTORE_PROPS`). The key is never in the repository. If that file is missing, the release APK is left unsigned and the script says so.

The debug build also contains a test-only broadcast receiver. The release build does not (see [TESTING.md](docs/TESTING.md)).

## Install

```sh
scripts/install.sh [release|debug] [adb-serial]
```

This runs `adb install -r` on the chosen APK, then `scripts/grant-permission.sh`. Pass the serial if more than one device is attached. `ADB` can override the `adb` binary.

## One-time permission grant

Changing Private DNS needs `WRITE_SECURE_SETTINGS`. Android does not offer this in a dialog, so it must be granted once from a computer:

```sh
scripts/grant-permission.sh [adb-serial]
```

It runs `pm grant app.dnscontroller android.permission.WRITE_SECURE_SETTINGS` and checks that the grant took. Until it is done, the Home screen shows a "Permission missing" card with the same command (and a Copy command button). Some phones (for example Xiaomi) also need "USB debugging (Security settings)" enabled in Developer options.

## First run

1. Open DNS Controller. On the Settings tab, check the hostnames (see below).
2. On Networks, connect to the Wi-Fi you trust and tap **Trust current network**. Android must give the app the Wi-Fi name for this, so the app asks for location permission "only while using the app". The app never reads your location.
3. On Home, check the status. Tap **Checks** > **Run checks** to confirm.

## Configuration

Everything is set in the app. Nothing is read from files at run time.

**Home**
- **Mode**: Automatic (the default policy), Protected (always filtering), Bypass (unfiltered AdGuard DNS), or DNS off. Bypass asks for a duration: 15 minutes, 30 minutes, 1 hour, 4 hours, or until you restore it.
- **Restore original settings**: writes back the Private DNS mode and hostname saved before the app first changed them, then pauses control. **Resume control** turns it back on.

**Networks** (trusted Wi-Fi)
- **Trust current network**: available only while connected to Wi-Fi with a readable name. Options:
  - *This access point only*: match the BSSID as well as the name. Off means every access point with this name is trusted.
  - *Also match by network address*: recognises the network by its default gateway and IPv4 subnet. This works in the background when Android hides the name. It is less precise: another network with the same router address would also match.
- Each entry has an on/off switch, plus Edit and Delete.

On a trusted network Private DNS is set to off. On untrusted Wi-Fi, mobile data, or no connection, the filtering hostname is used.

**Sites** (AdGuard exceptions)
- Add a website (a plain domain such as `example.com`). *With subdomains* on means `@@||example.com^`; off means `@@|example.com^` (exact name only).
- **Import** accepts bare domains or `@@||domain^` / `@@|domain^` lines. Invalid lines are listed and skipped.
- **Copy rules** and **Export** give the rules as text, for pasting into the AdGuard dashboard by hand (Custom rules).
- **Sync to AdGuard** (see below).

**Settings**
- **DNS provider**: the filtering hostname (default `dns.adguard-dns.com`), the non-filtering hostname (default `unfiltered.adguard-dns.com`), and the family hostname (default `family.adguard-dns.com`). **Use Family instead of Filtering** switches the protected hostname.
- **Filtering** is also used as your personal AdGuard hostname. Sites exceptions only take effect when this is set to your own personal hostname, not one of the public ones.
- **Re-apply if another app changes Private DNS** (on by default).
- **Advanced: apply Private DNS while a VPN is active** (off by default). When off, the app leaves Private DNS alone while any VPN is up.
- **Tile bypass length**: 15, 30, 60 (default), or 240 minutes.
- **AdGuard account sync**: paste an API key (created in AdGuard DNS > Settings > API keys) and tap **Save key**. Then **Test connection** loads your DNS servers, and you choose one. **Remove key** deletes the key and the sync state.

**Quick Settings tile**

Add the tile labelled **DNS** from the Quick Settings editor. Each tap cycles Automatic > Protected > Bypass (for the duration in Settings) > Automatic. The tile shows the real system state.

## Security and privacy

- The AdGuard API key is encrypted with an AES-GCM key held in the Android Keystore. It is never shown after saving, and never logged.
- Backups are disabled (`allowBackup=false`).
- No analytics. Network use is limited to the AdGuard API (sync and Test connection) and the Checks screen (a TLS handshake to the filtering hostname on port 853, and DNS lookups of `example.com` and `ad.doubleclick.net` through the system resolver).
- The app does not read device location. Location permission is requested only to let Android show the Wi-Fi name.

## Version

Current release: 0.1.5 (`versionName`; `versionCode` 6), set in `app/build.gradle.kts`. Every version and its notes are on the [Releases](https://github.com/nchiker/DNS-Controller/releases) page. The repository has no licence file yet.

## Updates

Settings → Updates → **Check for updates** reads the latest release of `nchiker/DNS-Controller` on GitHub (only when you tap), downloads the `.apk`, checks it (checksum, same package, higher versionCode, same signing key) and hands it to Android's installer, which asks you to confirm. Settings and trusted networks are kept. To publish one: raise `versionCode`/`versionName` in `app/build.gradle.kts`, run `scripts/build.sh`, then `scripts/release.sh vX.Y.Z NOTES.md`. It uploads the APK as `dns-controller.apk`, so the Download link above always points at the newest release. A debug build cannot update to a release build (different key); uninstall it first.

## Extras (v0.1.0)
- **First-run setup**: one short step at a time (DNS permission with auto-detect, Wi-Fi name, alerts, test).
- **Failure alert**: one notification if DNS stays broken for ~25 s (Settings > Alerts). Cleared on recovery.
- **Per-network DNS**: each trusted Wi-Fi can be Off / Filter / Family / Open.
- **Lock to this router**: one tap on a trusted network card when connected.
- **Widget** and **tile** (tile shows "Until HH:mm" during a bypass).
- **Backup**: export/import networks, sites and settings (the API key is never included).
- Not built: "sites allowed per family host" (needs a query log; conflicts with the no-analytics design).
