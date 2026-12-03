#!/usr/bin/env bash
# Grants DNS Controller the one permission Android will not show in a dialog: WRITE_SECURE_SETTINGS.
# Usage: scripts/grant-permission.sh [adb-serial]      (serial needed only if several devices are attached)
set -euo pipefail
PKG=app.dnscontroller
ADB=${ADB:-adb}
S=${1:-}
A=("$ADB"); [ -n "$S" ] && A+=(-s "$S")
if [ -z "$S" ] && [ "$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l)" -gt 1 ]; then
  echo "More than one device attached: pass the serial, e.g. $0 <serial>  (see: adb devices)"; exit 2; fi
"${A[@]}" get-state >/dev/null 2>&1 || { echo "No authorised device. Enable USB debugging, connect, accept the prompt."; exit 1; }
"${A[@]}" shell pm list packages "$PKG" | grep -q "$PKG" || { echo "$PKG is not installed: run scripts/install.sh first."; exit 1; }
"${A[@]}" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS
if "${A[@]}" shell dumpsys package "$PKG" | grep -q "android.permission.WRITE_SECURE_SETTINGS: granted=true"; then
  echo "OK: WRITE_SECURE_SETTINGS granted. Reopen DNS Controller."
else echo "Grant did not stick. Some phones (Xiaomi/others) need 'USB debugging (Security settings)' enabled in Developer options."; exit 1; fi
