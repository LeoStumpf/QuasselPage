#!/usr/bin/env bash
# Puts the signed release APK on the own server, so the app offers the update by itself
# and the library shows "Android-App laden" (both only after login). Before: scripts/apk-bauen.sh
#
# Values from ~/.config/quasselpage/ops.env: DEPLOY_HOST, DEPLOY_BASE, optional SERVER_URL.
# Target on the server: $DEPLOY_BASE/data/app/android/{quasselpage.apk,version.json}
# (= <data folder>/android in the container, served by GET /api/app and /api/app/quasselpage.apk).
set -euo pipefail
cd "$(dirname "$0")/.."
OPS="${QUASSELPAGE_OPS:-$HOME/.config/quasselpage/ops.env}"
[ -f "$OPS" ] || { echo "Fehlt: $OPS" >&2; exit 1; }
. "$OPS"
: "${DEPLOY_HOST:?fehlt in $OPS}" "${DEPLOY_BASE:?fehlt in $OPS}"

APK=android/app/build/outputs/apk/release/app-release.apk
GRADLE=android/app/build.gradle
DIR="$DEPLOY_BASE/data/app/android"
code=$(sed -n "s/^ *versionCode \([0-9]*\).*/\1/p" "$GRADLE")
name=$(sed -n "s/^ *versionName '\(.*\)'.*/\1/p" "$GRADLE")
[ -n "$code" ] && [ -n "$name" ] || { echo "versionCode/versionName nicht gefunden in $GRADLE" >&2; exit 1; }
[ -f "$APK" ] || { echo "Kein APK – erst scripts/apk-bauen.sh" >&2; exit 1; }
[ "$APK" -nt "$GRADLE" ] || { echo "APK ist älter als build.gradle – erst scripts/apk-bauen.sh" >&2; exit 1; }

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
printf '{ "versionCode": %s, "versionName": "%s" }\n' "$code" "$name" > "$tmp/version.json"
ssh "$DEPLOY_HOST" "mkdir -p $DIR && chmod 700 $DIR"
# APK first, then the version – the app never sees a version whose file is still missing
scp -q "$APK" "$DEPLOY_HOST:$DIR/quasselpage.apk.tmp"
ssh "$DEPLOY_HOST" "chmod 600 $DIR/quasselpage.apk.tmp && mv $DIR/quasselpage.apk.tmp $DIR/quasselpage.apk"
scp -q "$tmp/version.json" "$DEPLOY_HOST:$DIR/version.json"
echo "Veröffentlicht: QuasselPage $name ($code) -> $DEPLOY_HOST:$DIR"
if [ -n "${SERVER_URL:-}" ]; then
  echo "Prüfen (ohne Login muss 401 kommen): $(curl -s -o /dev/null -w '%{http_code}' "$SERVER_URL/api/app")"
fi
