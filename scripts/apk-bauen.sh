#!/usr/bin/env bash
# Builds the signed release APK of the Android app (android/), then stops the Gradle daemon.
#   scripts/apk-bauen.sh            -> android/app/build/outputs/apk/release/app-release.apk
# With .env.android.local (gitignored) the server access is built in – such an APK is only
# for yourself, never publish it. Signing: android/key.properties (else the debug key).
set -euo pipefail
cd "$(dirname "$0")/../android"
if [ ! -f local.properties ] && [ -z "${ANDROID_HOME:-}" ] && [ -d "$HOME/Android/Sdk" ]; then
  echo "sdk.dir=$HOME/Android/Sdk" > local.properties
fi
avail=$(awk '/MemAvailable/ {print int($2/1024)}' /proc/meminfo 2>/dev/null || echo 9999)
[ "$avail" -ge 1500 ] || echo "Achtung: nur $avail MB RAM frei" >&2
if [ -f ../.env.android.local ]; then echo "Eigene Variante: Zugang zum Server eingebaut (nicht weitergeben)"
else echo "Allgemeine Variante: fragt beim ersten Start nach Server und Passwort"; fi
trap './gradlew --stop >/dev/null 2>&1 || true' EXIT
./gradlew --no-daemon assembleRelease "$@"
ls -l app/build/outputs/apk/release/app-release.apk
