#!/usr/bin/env bash
# Builds unit-tested debug and release APKs into dist/. Needs env.sh (JDK 21 + Android SDK).
set -euo pipefail
cd "$(dirname "$0")/.."; source env.sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
mkdir -p dist
cp app/build/outputs/apk/debug/app-debug.apk dist/dns-controller-debug.apk
R=app/build/outputs/apk/release; [ -f $R/app-release.apk ] && cp $R/app-release.apk dist/dns-controller-release.apk || echo "release APK is UNSIGNED (no key at ~/APK-Keys/dns-controller)"
ls -l dist
