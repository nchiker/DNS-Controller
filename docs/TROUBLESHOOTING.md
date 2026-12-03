# Troubleshooting

Start with Home and Checks in the app. The status headline and the Checks report say which layer failed.

## Build and install

**`env.sh` points at a missing JDK or SDK.** Edit `env.sh`: `JAVA_HOME` and `ANDROID_HOME` default to `~/.local/share/filen-jdk21` and `~/.local/share/filen-android-sdk`. Source it again in the same shell (`source env.sh`) before `scripts/build.sh`.

**The release APK is unsigned.** `scripts/build.sh` prints `release APK is UNSIGNED`. The signing key is read from `~/APK-Keys/dns-controller/keystore.properties` (or the path in `DNSCONTROLLER_KEYSTORE_PROPS`). Without that file there is no signing config. The debug APK is unaffected.

**Unit tests fail in `build.sh`.** The build stops before the APKs are made. Run `./gradlew :app:testDebugUnitTest` on its own to see the failing test.

**`install.sh` says `dist/dns-controller-<variant>.apk missing`.** Run `scripts/build.sh` first.

**`More than one device attached`.** Pass the serial: `scripts/install.sh debug <serial>` and `scripts/grant-permission.sh <serial>`. Run `adb devices` to list them.

**`No authorised device`.** Enable USB debugging, connect the phone, and accept the RSA prompt on the phone.

## Permission

**Home shows "Permission missing" or "One-time setup needed".** The app does not hold `WRITE_SECURE_SETTINGS`. Run:

```sh
scripts/grant-permission.sh [adb-serial]
```

Then reopen the app. The card updates by itself. The app cannot ask for this permission in a dialog.

**`Grant did not stick`.** Some phones (Xiaomi and others) need "USB debugging (Security settings)" turned on in Developer options. Turn it on, then run the script again.

**Permission was revoked, or a reinstall removed it.** Run the grant script again. `scripts/install.sh` runs it after each install.

## Network and Wi-Fi name

**The Home card says "Android is hiding the Wi-Fi name" or the reason says "Wi-Fi name unavailable, so treated as untrusted".** Android gives the Wi-Fi name only to apps with location permission. Tap **Allow** on the card (or grant "Allow only while using the app" in Settings) and reconnect. The app never reads your location.

**My trusted Wi-Fi is not recognised when the app is in the background.** This is an Android limit (see below). Edit the network in Networks and turn on **Also match by network address**. It works in the background without any permission. It matches on the default gateway and IPv4 subnet, so another network with the same router address would also match.

**"Trust current network" is greyed out.** It needs an active Wi-Fi connection with a readable name. Connect first, and allow location while using the app.

**The wrong Private DNS is applied on cellular.** Mobile data always uses the protected hostname (unless a manual Bypass or DNS off is active, which overrides everything). Check the mode on Home first.

**A VPN is active and nothing changes.** By default the app leaves Private DNS alone while any VPN is up, because the VPN supplies its own DNS. Home shows "VPN detected (not touched)". To change this, turn on Settings > "Advanced: apply Private DNS while a VPN is active". Even then, the VPN's DNS may take precedence, and the status cannot be verified.

## Status and verification

**Home says "Configured, not verified" or "Protected?".** The app wrote the setting, but Android does not yet report the hostname as active. Wait a few seconds, or run Checks. Configured alone is never shown as protection active.

**Checks shows FAILED, or a line says "Not configured as intended".** Read the individual lines. A failed DoT handshake usually means TCP port 853 to the hostname is blocked on this network (try another network, or check a firewall or router that blocks DNS-over-TLS). A failed lookup means DNS is not working.

**Status says "DNS failure".** Either the last write failed (the message is shown), the system does not match the expected setting, or the app detected a conflict: another app keeps changing Private DNS, so the app stopped re-applying after more than four writes in 60 seconds. Check other DNS or security apps on the phone.

**"Private DNS was changed outside this app."** Another app or a person changed `private_dns_mode`. With **Re-apply if another app changes Private DNS** on (the default), the app corrects it within seconds. Turn it off if you want the other change to stay.

**The mode does not change when I expected it to.** Check, in order:
1. Is control paused? The Home card says "Paused" when Restore original settings was used. Tap Resume control.
2. Is a manual override active? Home shows "Override: ..." with the expiry. Tap Automatic to clear it.
3. Is Wi-Fi trusted? See the network section above.

## AdGuard sync

**"AdGuard rejected the API key (HTTP 401/403)".** The key is wrong, revoked, or belongs to another account. Create a new key in AdGuard DNS > Settings > API keys, then Remove key and Save key again.

**"Not found (HTTP 404)"** when choosing a server. The server was deleted in AdGuard. Test connection again and choose a current one.

**"AdGuard did not return the rules we sent (read-back differs)".** AdGuard accepted the write but the read-back differs. Exceptions are not confirmed active. Try Sync again. If it persists, copy the rules (Sites > Copy rules) and paste them into AdGuard by hand under the server's Custom rules.

**"Network error"** or **"AdGuard returned HTTP 5xx"**. Check the connection and try again later. The message never contains the key.

**Sites says "Not active: not synced yet", "list changed since the last verified sync", or "last sync failed".** Only a verified sync counts. Tap Sync to AdGuard after every change.

**Sites says "Synced to your account, but you use a public AdGuard hostname".** Exceptions are active only if the filtering hostname in Settings is your own personal AdGuard hostname. The public hostnames (`dns.adguard-dns.com`, etc.) do not apply account rules. Enter your personal hostname as the filtering hostname.

**Import shows invalid lines.** Each line must be a plain domain (`example.com`) or an `@@||domain^` / `@@|domain^` rule. No `http://`, paths, `*`, IP addresses, or numeric TLDs.

## Quick Settings tile

**Tapping the tile opens the app instead of changing the mode.** The permission is missing. See the permission section above.

**The tile does not appear.** Add it from Android's Quick Settings editor. It is labelled **DNS**.

## Android limitations

These are platform behaviours verified on a Pixel 4a with Android 13. The app is built around them. They are not bugs in the app.

- **`NEARBY_WIFI_DEVICES` does not release the Wi-Fi name.** On Android 13, granting it alone still returns `<unknown ssid>`. The app therefore requests `ACCESS_FINE_LOCATION`, used in the foreground only. It never reads location and does not request background location.
- **The Wi-Fi name is hidden in the background.** Even with fine location granted, Android hides the SSID while the app is in the background. A trusted network is then recognised only with the "match by network address" option. That option is less precise than the name.
- **Force-stop stops everything until the app is opened.** After a force-stop (from Settings > Apps, or `adb shell am force-stop`), Android stops all receivers and callbacks for the app. Nothing changes until you open the app again. This cannot be avoided.
- **A killed process is still woken.** If the system kills the process (not a force-stop), the persistent network callback (a `PendingIntent` to `NetworkChangeReceiver`) and the override expiry alarm still start the app's code. This was verified with a 45-second bypass.
- **BOOT_COMPLETED is a protected broadcast.** Only the system can send it. A test on a device must reboot the phone.
- **Private DNS needs `WRITE_SECURE_SETTINGS`.** A normal app cannot change `private_dns_mode`. The grant is a one-time adb command. Some vendors also block it until "USB debugging (Security settings)" is on.
- **Android validates a new hostname with a delay.** The app re-reads the OS state about 2.5 seconds after a change, so Home may briefly show "not verified".

## Reading the state from adb

```sh
adb -s <serial> shell settings get global private_dns_mode
adb -s <serial> shell settings get global private_dns_specifier
adb -s <serial> shell dumpsys package app.dnscontroller | grep WRITE_SECURE_SETTINGS
```

`null` for the mode means the setting was never set (Android then treats it as opportunistic). If you change these values by hand while the app is running, the app puts its own setting back when "Re-apply if another app changes Private DNS" is on. To stop that, turn the option off or use Restore original settings first.

## Getting help

The source contains no logging calls, so logcat shows only Android's own messages. Errors appear in the app: the status line on Home and the Checks report. The Checks report contains no API keys and no Wi-Fi names, so it is safe to copy when asking for help.
