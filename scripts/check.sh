#!/usr/bin/env bash
# Host-only checks. Never install or instrument an app from this script.
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew testDebugUnitTest lintDebug lintRelease assembleDebug assembleDebugAndroidTest assembleRelease
grep -Fq 'android:targetPackage="com.example.beast_academy_apk.inputlab"' \
  app/build/intermediates/packaged_manifests/debugAndroidTest/processDebugAndroidTestManifest/AndroidManifest.xml
node --test scripts/test-{audio-lifecycle,chapter-tile-redraw,capture-webview-state,speech-polyfill}.mjs
python3 scripts/test-diagnostic-capture.py
node scripts/test-puzzle-touch-policy.mjs
for version in v12.119.0 v12.154.0; do
  cache="${XDG_CACHE_HOME:-$HOME/.cache}/beastacademy/$version"
  node scripts/fetch-input-test-bundles.mjs "$cache" "$version"
  node scripts/test-retired-touch-guard.mjs "$cache" "$version"
done
