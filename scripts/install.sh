#!/usr/bin/env bash
# Installs an APK and grants the permission. Usage: scripts/install.sh [release|debug] [adb-serial]
set -euo pipefail
cd "$(dirname "$0")/.."
V=${1:-release}; S=${2:-}
APK=dist/dns-controller-$V.apk
[ -f "$APK" ] || { echo "$APK missing: run scripts/build.sh first"; exit 1; }
A=("${ADB:-adb}"); [ -n "$S" ] && A+=(-s "$S")
"${A[@]}" install -r "$APK"
scripts/grant-permission.sh ${S:+"$S"}
