# Testing

Three layers: unit tests (JVM, no device), on-device checks, and an integration plan of ten network and settings transitions. Results below are from one device: a Pixel 4a on Android 13, used as the shared test phone. Serial numbers are omitted here; use `adb devices` and pass your own serial.

## Unit tests

Run:

```sh
source env.sh
./gradlew :app:testDebugUnitTest
```

`scripts/build.sh` runs the same task before it builds the APKs, so a failing test stops the build.

There are 58 `@Test` methods in four files under `app/src/test/kotlin/app/dnscontroller/`:

| File | Tests | Covers |
|---|---|---|
| `PolicyEngineTest.kt` | 22 | Decision order, trusted matching (incl. fingerprint), overrides and expiry, cellular, VPN, transport picking |
| `SyncAndVerifyTest.kt` | 19 | AdGuard sync success, failure, read-back mismatch, no key in error messages; verification honesty (`VERIFIED` needs OS + TLS + lookup); VPN, failures, quick mode; transport picking; codec round trips |
| `PrivateDnsControllerTest.kt` | 10 | Writes, unchanged-skip, original capture, restore, missing or revoked permission |
| `DomainRulesTest.kt` | 7 | Domain validation, rule text (`@@||` and `@@|`), managed-block merge, import parsing |

Unit tests use `unitTests.isReturnDefaultValues = true` and fake HTTP and secure-settings seams. They do not call AdGuard or touch a real Settings.Global.

The VPN and reboot behaviour rests on unit tests of the policy and transport logic. No unit test runs `BootReceiver` or a real VPN; those are in the on-device plan below.

## On-device results

Device: Pixel 4a, Android 13. Build: the debug APK, unless noted.

### Passed on device

| Check | Result |
|---|---|
| Wi-Fi off and on: trusted Wi-Fi sets Private DNS off; no network sets the filtering hostname | Passed |
| Trusted to untrusted by disabling the trust entry | Passed |
| Quick Settings tile cycling Protected > Bypass > Automatic | Passed |
| Manual bypass with 45 s expiry, process killed: DNS returned to automatic | Passed |
| External change to `private_dns_mode` re-applied within seconds | Passed |
| Permission revoked: "Permission missing" card shows the adb command | Passed |
| Restore original settings: phone's original hostname `dns.adguard.com` put back | Passed |
| Checks screen: VERIFIED for `dns.adguard-dns.com` (Android reports Private DNS active, TLS handshake to :853 OK, lookup OK) | Passed |

### Not run on device

- **Cellular transitions**: the phone had no cellular data. Policy unit tests cover cellular.
- **Reboot**: `BOOT_COMPLETED` is a protected broadcast that the shell cannot send, and a real reboot would leave the shared test phone at its lock screen. Covered by code review of `system/Receivers.kt` and `system/Coordinator.kt`. Owner to run.
- **VPN on and off**: no VPN app on the phone. Owner to run.

### Platform findings

These were verified on the Pixel 4a and drove the design. See [TROUBLESHOOTING.md](TROUBLESHOOTING.md#android-limitations).

- `NEARBY_WIFI_DEVICES` alone does not release the Wi-Fi name on Android 13 (it still returns `<unknown ssid>`). The app therefore asks for `ACCESS_FINE_LOCATION`.
- With the app in the background, Android hides the SSID even with fine location granted. Workaround: the per-network "Also match by network address" option.
- Force-stop stops all receivers and callbacks until the user opens the app again. A killed process is still woken by the persistent `PendingIntent` callback and by the expiry alarm (verified with the 45 s override above).

## Integration plan

Run these on the test phone, one at a time, from a known state. Replace `<serial>` with your device serial.

Read the state with:

```sh
adb -s <serial> shell settings get global private_dns_mode
adb -s <serial> shell settings get global private_dns_specifier
```

Expected values: `off`, `hostname`, or `opportunistic` for the mode; the hostname or `null` for the specifier. The app writes the specifier only in hostname mode.

Hostnames used below (defaults): filtering `dns.adguard-dns.com`, non-filtering `unfiltered.adguard-dns.com`, family `family.adguard-dns.com`.

Set up before the plan: install (`scripts/install.sh debug <serial>`), grant the permission, add your trusted Wi-Fi in Networks, and confirm Home shows the expected state.

| # | Transition | Steps | Expected `private_dns_mode` / `specifier` | Status |
|---|---|---|---|---|
| 1 | Cellular to trusted Wi-Fi | Turn Wi-Fi off, use mobile data, check state. Then turn Wi-Fi on and connect to the trusted network. | After: `hostname` / `dns.adguard-dns.com` on cellular; `off` on trusted Wi-Fi | Not run (no cellular on test phone). Unit tests cover it. |
| 2 | Trusted Wi-Fi to cellular | Reverse of 1: disconnect Wi-Fi with mobile data on. | `hostname` / `dns.adguard-dns.com` | Not run (no cellular). Unit tests cover it. |
| 3 | Trusted to untrusted Wi-Fi | On the trusted network, open Networks, switch off the trust entry. Wait a few seconds. | `hostname` / `dns.adguard-dns.com` | Passed |
| 4 | Untrusted to trusted Wi-Fi | On an untrusted Wi-Fi, Networks > Trust current network (or switch the entry back on). Wait a few seconds. | `off` | Passed: trusting the current network switched `hostname` to `off`; Wi-Fi off/on in the background returned to `off` (address match). |
| 5 | VPN on | Install and connect any VPN app. Wait a few seconds. Expect Home to show "VPN detected (not touched)". | Unchanged from before the VPN | Not run (no VPN app). Owner to run. |
| 6 | VPN off | Disconnect the VPN. Wait a few seconds. | Policy for the current network (see 1 to 4) | Not run. Owner to run. |
| 7 | Reboot | `adb -s <serial> reboot`, unlock the phone, wait 30 s, read the state. | Policy for the current network | Not run (see reason above). Owner to run. |
| 8 | Force-stop, then restart | `adb -s <serial> shell am force-stop app.dnscontroller`. Toggle Wi-Fi off and on. Read the state (expect no change, the platform limit). Relaunch: `adb -s <serial> shell monkey -p app.dnscontroller -c android.intent.category.LAUNCHER 1`. Read the state again. | No change while force-stopped. After relaunch: policy for the current network | Passed as documented: after force-stop a Wi-Fi off/on changed nothing; relaunching the app returned to the policy state. The killed-process path also passed (see 9). |
| 9 | Manual bypass expires | Debug build only: `adb -s <serial> shell am broadcast -n app.dnscontroller/.DebugReceiver --es mode BYPASS --el seconds 45`. Kill the process with `adb -s <serial> shell am kill app.dnscontroller` (kill, not force-stop). Wait 50 s. | During bypass: `hostname` / `unfiltered.adguard-dns.com`. After expiry: policy for the current network, e.g. `hostname` / `dns.adguard-dns.com` on untrusted Wi-Fi | Passed |
| 10 | Permission revoked | `adb -s <serial> shell pm revoke app.dnscontroller android.permission.WRITE_SECURE_SETTINGS`. Open the app. Then re-grant with `scripts/grant-permission.sh <serial>`. | No longer changes the setting. Home shows "Permission missing" with the adb command. After re-grant, policy applies again. | Passed. The exact revoke command used on the day was not recorded; `pm revoke` is the standard way, so check it works before relying on it. |

Note on 9: `am kill` only works on a background process. Press Home before running it.

## Manual checks for each release

1. `scripts/build.sh` passes (tests and both APKs).
2. The release APK has no test receiver: `unzip -l dist/dns-controller-release.apk | grep -i debugreceiver` should print nothing. The class lives only in the debug source set.
3. Install, grant, and run the Checks screen. Expect VERIFIED for the personal or public hostname in use.
4. Restore original settings, then Resume control, and confirm the state returns to the policy.

## Security review (2026-12-03)

Reviewed read-only by an Opus agent. Fixed: Home/tile "Protected" now also needs a validated network (checked on the 4a: a mistyped hostname shows "Failed checks"); the debug-only receiver needs `DUMP`; a Wi-Fi without working internet no longer counts as the transport; the address match never overrides "This router only"; a VPN starting on trusted Wi-Fi makes the app undo its own "DNS off"; sync keeps the account's own rules switch, aborts on a damaged marked block and survives malformed responses; the tile asks to unlock first; host fields save only on blur; redirects are not followed.
Accepted and documented: name-only trust is spoofable by a network with the same name (use "This router only"); a bypass may end a few minutes late when Android denies exact alarms; Checks lookups example.com and ad.doubleclick.net through the active resolver.

## Enhancements check (Pixel 4a, 2026-12-03)
- Setup flow: steps advance on their own as permissions arrive; Run test reached "Verified". Pass.
- Settings: six collapsed sections, none crowded. Network dialog: profile chips, secondary options behind "More options". Pass.
- Family profile on a trusted network applied `family.adguard-dns.com`. Pass.
- Failure alert: mistyped host -> notification after ~25 s; fixing the host cleared it. This found a bug (quick check showed "not verified" instead of failure when Android reports PrivateDnsBroken); fixed and unit tested.
- Not run: widget on the home screen (registered, not placed), export/import via the file picker, reboot/VPN/cellular.
- Phone restored to `dns.adguard.com` afterwards.

## Updater, backup and layout checks (Pixel 4a, 2026-12-03)
- Updater: release 0.1.0 -> 0.1.1 from inside the app (check, download, checksum + signature, Android confirm, Play Protect "Install without scanning"). Permission and DNS setting kept. Pass.
- Export/import: wrote `dns-controller-backup.json` via the system picker (no API key in it); deleted the network, imported the file, network restored. Pass.
- Layout bug found by the owner: the "Open" profile chip wrapped mid-word. Fixed (chips now wrap whole; label "Bypass"), checked on the phone.
- Not run: widget on the home screen, AdGuard sync (no API key), reboot, VPN, cellular.

## Provider presets (Pixel 4a, 2026-12-03, v0.1.3)
- Settings > DNS provider: AdGuard / Control D / Custom chips; host fields only under Custom. Control D hostnames from docs.controld.com/docs/free-dns (p2 filtering, p0 unfiltered, family).
- Control D preset in Protected mode: Android validated `p2.freedns.controld.com`; Home showed "Control D filtering", "Verified by Android". Pass. p0 and family not exercised on a device.
- Exceptions status no longer calls a Control D host "public AdGuard" (personal-host check is AdGuard-only; unit tested).
- 4a restored to `dns.adguard.com` afterwards.

## Checks wording and Home trim (v0.1.4, 2026-12-03)
- Owner found Checks showed "Configured only, not verified" and "want off, have off" on a trusted Wi-Fi where DNS is intentionally off. Now: "DNS is off here, as intended. Nothing to verify.", "Private DNS as planned: Planned: off. Now: off.", "Private DNS is off". Verified on the 10a. Summary names the provider (Control D / AdGuard) instead of always AdGuard.
- Home with the DNS permission missing now shows only the status, one setup card and the Network row. Not yet checked on a device (needs the permission revoked on a test phone).

## Ad-blocking probe (v0.1.5, 2026-12-03)
- Probe domain is now doubleclick.net (blocked by AdGuard and Control D p2). The old ad.doubleclick.net is not on Control D p2's list.
- Control D free DoH must be queried as https://freedns.controld.com/p2 (path); the p2.freedns host form returns unfiltered answers. DoT (p2.freedns.controld.com:853) is correct and verified.
- Android keeps old DNS answers for a few minutes after a provider switch; a stale "ad not blocked" clears on its own (seen on the 10a, Control D to AdGuard).
