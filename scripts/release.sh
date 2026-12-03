#!/usr/bin/env bash
# Publishes dist/dns-controller-release.apk as a GitHub release. The asset is always named
# dns-controller.apk so .../releases/latest/download/dns-controller.apk (README) stays valid.
# Usage: scripts/release.sh vX.Y.Z NOTES.md
set -euo pipefail
cd "$(dirname "$0")/.."
TAG=${1:?usage: scripts/release.sh vX.Y.Z NOTES.md}; NOTES=${2:?notes file}
APK=dist/dns-controller-release.apk; [ -f "$APK" ] || { echo "no $APK: run scripts/build.sh" >&2; exit 1; }
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
cp "$APK" "$TMP/dns-controller.apk"
gh release create "$TAG" "$TMP/dns-controller.apk#DNS Controller ${TAG#v} (APK, install this)" --title "DNS Controller ${TAG#v}" --notes-file "$NOTES"
