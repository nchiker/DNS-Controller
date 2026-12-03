# Architecture

DNS Controller decides one Private DNS configuration at a time and writes it to Android. It has no VPN, no foreground service, and no background polling. Every trigger (network callback, settings change, expiry alarm, boot, Quick Settings tile, UI action) ends in `Coordinator.evaluateNow()`.

## Source layout

All code is under `app/src/main/kotlin/app/dnscontroller/`.

| Package / file | Role |
|---|---|
| `DnsApp.kt` | `Application`. Creates the `AppStore` and `Coordinator`, and calls `coordinator.start()` in `onCreate`. |
| `core/Models.kt` | Pure data: `DnsConfig`, `OperatingMode`, `Override`, `NetworkSnapshot`, `TrustedNetwork`, `ExceptionEntry`, `AppSettings`, `Defaults`, `OriginalConfig`. |
| `core/Policy.kt` | `PolicyEngine.decide(...)` and `TrustedMatcher`. Pure and deterministic. |
| `core/PrivateDnsController.kt` | The only class that writes Private DNS. Also captures and restores the original setting. |
| `core/DomainRules.kt` | Domain validation, rule generation, managed-block merge, import parsing. |
| `data/AppStore.kt` | Persistence (DataStore `dnscontroller`), one JSON string per concern. Also JSON codec. |
| `data/SecretStore.kt` | AES-GCM with a non-exportable Android Keystore key (alias `dnscontroller_api_key`). |
| `data/AdGuardApi.kt` | AdGuard DNS API client: list servers, read and write user rules, sync with read-back. |
| `data/AndroidSecureSettings.kt` | `SecureSettings` backed by `Settings.Global`. |
| `system/Coordinator.kt` | Orchestration: reads state, calls the policy, applies through the controller, publishes `Status`. |
| `system/NetworkReader.kt` | Reads transport, Wi-Fi name and BSSID, and the network fingerprint. |
| `system/Verifier.kt` | OS Private DNS state, DoT handshake, DNS lookups, and the `VerdictLogic` assurance levels. |
| `system/Receivers.kt` | `NetworkChangeReceiver`, `OverrideExpiryReceiver`, `BootReceiver`. |
| `system/DnsTileService.kt` | Quick Settings tile. |
| `system/StatusKind.kt` | Maps `Status` to the labels shown in the UI and tile. |
| `ui/MainActivity.kt`, `ui/MainViewModel.kt`, `ui/Theme.kt` | Compose UI: tabs Home, Networks, Sites, Checks, Settings. |

Debug-only: `app/src/debug/kotlin/app/dnscontroller/DebugReceiver.kt`, declared in `app/src/debug/AndroidManifest.xml`. It is not in the release APK. It requires the `DUMP` permission, so only adb can send it.

## Decision flow

`PolicyEngine.decide` checks in this order. The first rule that applies wins.

1. `controlEnabled` is false (after Restore original settings): no change (`CONTROL_OFF`).
2. An external VPN is active and "apply while VPN" is off: no change (`VPN_EXTERNAL_DNS`).
3. An unexpired manual override:
   - Protected: protected hostname (`MANUAL_PROTECTED`)
   - Bypass: `unfilteredHost` (`MANUAL_BYPASS`)
   - DNS off: `off` (`MANUAL_DISABLED`)
4. By transport:
   - Wi-Fi and the network matches an enabled trusted entry: `off` (`TRUSTED_WIFI`)
   - Wi-Fi, not trusted: protected hostname (`UNTRUSTED_WIFI`)
   - Cellular: protected hostname (`CELLULAR`)
   - No network: protected hostname (`DISCONNECTED`)
   - Other transport: protected hostname (`OTHER_NETWORK`)

The protected hostname is `familyHost` when "Use Family" is on, otherwise `filteringHost`.

**Trusted matching** (`TrustedMatcher`): the SSID is compared case-insensitively with surrounding quotes removed. If the SSID is empty or `<unknown ssid>`, only entries with the fingerprint opt-in can match, by gateway and IPv4 subnet. If an entry has "this access point only", the BSSID must also match.

**Overrides** are stored with an absolute expiry time, so they survive restarts. `Coordinator` clears an expired override and cancels its alarm. The expiry alarm is an `AlarmManager` exact alarm when allowed, otherwise an inexact one.

## Apply path

`Coordinator.evaluateNow()` runs under a mutex:

1. Read settings, override, trusted list, and network snapshot.
2. Run the policy.
3. If the decision has a desired config and the system differs, call `PrivateDnsController.apply`. The controller:
   - refuses without `WRITE_SECURE_SETTINGS`
   - returns `Unchanged` when the system already matches
   - saves the original mode and hostname once, before the first change
   - writes the hostname first, then the mode, so the mode never points at a stale hostname
4. Loop guard: if the system keeps undoing the change (more than 4 applies in 60 s for the same target), the status is flagged `conflict` and the app stops re-applying.
5. Publish `Status`. A second re-read runs after 2.5 s, because Android validates a new hostname with a delay.

Triggers are absorbed for 1.2 s (`requestEvaluate`) so rapid network flapping does not cause rapid writes.

## Event sources

- **In-process callbacks**: `registerDefaultNetworkCallback` and a `ContentObserver` on `private_dns_mode` and `private_dns_specifier`. An external change triggers a re-check, and with "re-apply" on, the app corrects it.
- **Persistent callback**: `registerNetworkCallback` with a `PendingIntent` to `NetworkChangeReceiver`. The system delivers it even when the process was killed. Registered in `start()` and again on boot or update.
- **Expiry alarm**: `OverrideExpiryReceiver`, request code 2.
- **Boot and update**: `BootReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`) re-registers the persistent callback, reschedules the alarm, and re-evaluates.
- **Quick Settings tile**: `DnsTileService` cycles Automatic > Protected > Bypass > Automatic. It calls `evaluateNow` on listen and on click.

Receivers use `goAsync()` with an 8-second timeout.

## Verification

Each status carries an `Assurance` level: `NOT_CONFIGURED`, `CONFIGURED`, `REACHABLE`, `VERIFIED`, `FAILED`, `UNVERIFIABLE_VPN`.

- Only `VERIFIED` may be shown as "protection active".
- Home uses the OS report only (`osOnly`): Android says Private DNS is active for the expected hostname.
- Checks (`Verifier.full`) also needs a DoT handshake to the hostname on port 853 with endpoint identification, and a successful lookup.
- A configured-but-unchecked state is shown as "Configured, not verified".

## AdGuard sync

Rules are per DNS server in AdGuard (`/oapi/v1/dns_servers/{id}/settings`, field `user_rules_settings`). `AdGuardApi.sync`:

1. Reads the server's current user rules.
2. Replaces only the block between `! --- DNS Controller exceptions begin (managed, do not edit) ---` and `! --- DNS Controller exceptions end ---`, keeping all other rules.
3. Writes the rules back keeping the account's own on/off switch. If custom rules are switched off in AdGuard, or the app's marked block is damaged, the sync stops with an error and nothing is reported active.
4. Reads them back and compares the list and the enabled flag. A mismatch is an error.

Exceptions are shown as "active" only when:

- the read-back hash matches the current list (the list has not changed since the last verified sync),
- there is no last error, and
- the filtering hostname is a personal one (not `dns.adguard-dns.com`).

## Persistence

All state is in DataStore `dnscontroller`, one JSON value per concern: `settings`, `trusted`, `exceptions`, `override`, `original`, `sync`, and the encrypted `apikey_enc`. Each write replaces one value.

`original` holds the Private DNS mode and specifier from before the first change. It is never overwritten. Restore writes it back.
