#!/usr/bin/env bash
# Fetches the library from the home server, so documents read there can also be read
# locally in the desktop app (or kept as a backup). Never deletes anything at the target.
#
#   scripts/daten-holen.sh                  library -> local data folder of the desktop app
#   scripts/daten-holen.sh --ohne-audio     same, without the audio cache (re-rendered locally)
#   scripts/daten-holen.sh --backup [ziel]  library + settings.json -> ziel (default $BACKUP_DIR)
#
# Local mode: target is $QUASSELPAGE_DATA or ~/.local/share/QuasselPage. Files that are
# newer locally are kept (--update), the local settings.json is never overwritten (it is
# only copied if there is none yet).
#
# Values from ~/.config/quasselpage/ops.env:
#   DEPLOY_HOST   ssh target of the server
#   DEPLOY_BASE   folder on the server (data/app/ below it)
#   BACKUP_DIR    default target for --backup (e.g. on pCloud)
set -euo pipefail
OPS="${QUASSELPAGE_OPS:-$HOME/.config/quasselpage/ops.env}"
[ -f "$OPS" ] || { echo "Fehlt: $OPS" >&2; exit 1; }
. "$OPS"
: "${DEPLOY_HOST:?fehlt in $OPS}" "${DEPLOY_BASE:?fehlt in $OPS}"

OHNE_AUDIO=0
BACKUP=0
ZIEL=""
while [ $# -gt 0 ]; do
  case "$1" in
    --ohne-audio) OHNE_AUDIO=1 ;;
    --backup)
      BACKUP=1
      if [ $# -gt 1 ] && [ "${2#--}" = "$2" ]; then ZIEL="$2"; shift; fi ;;
    -h|--help) sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unbekannte Option: $1 (siehe --help)" >&2; exit 2 ;;
  esac
  shift
done

QUELLE="$DEPLOY_HOST:$DEPLOY_BASE/data/app"
ssh "$DEPLOY_HOST" "test -d $DEPLOY_BASE/data/app/library" || {
  echo "Auf $DEPLOY_HOST gibt es noch keine Bibliothek ($DEPLOY_BASE/data/app/library) – nichts zu holen." >&2
  exit 1; }

# -a without owner/group: files on the server may belong to the container user
OPTS=(-rlt --exclude '*.tmp')
[ "$OHNE_AUDIO" = 1 ] && OPTS+=(--exclude '/*/audio/')

if [ "$BACKUP" = 1 ]; then
  ZIEL="${ZIEL:-${BACKUP_DIR:-}}"
  [ -n "$ZIEL" ] || { echo "Kein Ziel: --backup <ziel> angeben oder BACKUP_DIR in $OPS setzen." >&2; exit 1; }
  # Without a mounted pCloud drive rsync would silently write into a local folder
  case "$ZIEL" in
    "$HOME/pCloudDrive"|"$HOME/pCloudDrive/"*)
      mountpoint -q "$HOME/pCloudDrive" && [ -n "$(ls -A "$HOME/pCloudDrive")" ] || {
        echo "$HOME/pCloudDrive ist nicht eingehängt – Backup abgebrochen." >&2; exit 1; } ;;
  esac
  mkdir -p "$ZIEL/library"
  rsync "${OPTS[@]}" "$QUELLE/library/" "$ZIEL/library/"
  rsync -t "$QUELLE/settings.json" "$ZIEL/" 2>/dev/null || true
else
  ZIEL="${QUASSELPAGE_DATA:-$HOME/.local/share/QuasselPage}"
  mkdir -p "$ZIEL/library"
  rsync "${OPTS[@]}" --update "$QUELLE/library/" "$ZIEL/library/"
  rsync -t --ignore-existing "$QUELLE/settings.json" "$ZIEL/" 2>/dev/null || true
fi

echo "Fertig: $(find "$ZIEL/library" -mindepth 1 -maxdepth 1 -type d | wc -l) Dokumente in $ZIEL" \
  "$([ "$OHNE_AUDIO" = 1 ] && echo '(ohne Audio)')"
