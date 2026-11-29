#!/usr/bin/env bash
# Deploys the current state to a home server running Docker: copy code, build there,
# set the image tag, restart the container. Data under $DEPLOY_BASE/data stays untouched.
#
# Values from ~/.config/quasselpage/ops.env:
#   DEPLOY_HOST     ssh target of the server
#   DEPLOY_BASE     folder on the server (src/, compose/, data/ below it)
#   DEPLOY_PORT     port (default 8743)
#   DEPLOY_COMPOSE  docker-compose.yml for the server (default ~/.config/quasselpage/docker-compose.yml)
# The server needs $DEPLOY_BASE/compose/geheim.env with QUASSELPAGE_PASSWORD=… (chmod 600).
set -euo pipefail
cd "$(dirname "$0")/.."
OPS="${QUASSELPAGE_OPS:-$HOME/.config/quasselpage/ops.env}"
[ -f "$OPS" ] || { echo "Fehlt: $OPS" >&2; exit 1; }
. "$OPS"
: "${DEPLOY_HOST:?fehlt in $OPS}" "${DEPLOY_BASE:?fehlt in $OPS}"
DEPLOY_PORT="${DEPLOY_PORT:-8743}"
DEPLOY_COMPOSE="${DEPLOY_COMPOSE:-$HOME/.config/quasselpage/docker-compose.yml}"
[ -f "$DEPLOY_COMPOSE" ] || { echo "Fehlt: $DEPLOY_COMPOSE" >&2; exit 1; }

TAG="$(git rev-parse --short HEAD)"
if [ -n "$(git status --porcelain)" ]; then
  TAG="$TAG-dirty-$(date +%Y%m%d%H%M)"
  echo "Achtung: ungespeicherte Änderungen, Tag $TAG" >&2
fi

ssh "$DEPLOY_HOST" "test -d $DEPLOY_BASE/data && mkdir -p $DEPLOY_BASE/src $DEPLOY_BASE/compose"
ssh "$DEPLOY_HOST" "test -s $DEPLOY_BASE/compose/geheim.env" || {
  echo "Fehlt: $DEPLOY_HOST:$DEPLOY_BASE/compose/geheim.env mit QUASSELPAGE_PASSWORD=… (chmod 600)" >&2; exit 1; }
rsync -a --delete --exclude-from=.dockerignore --exclude /.git ./ "$DEPLOY_HOST:$DEPLOY_BASE/src/"
scp -q "$DEPLOY_COMPOSE" "$DEPLOY_HOST:$DEPLOY_BASE/compose/docker-compose.yml"

ssh "$DEPLOY_HOST" bash -s -- "$TAG" "$DEPLOY_BASE" <<'REMOTE'
set -euo pipefail
TAG="$1"; BASE="$2"
docker build -t "quasselpage:$TAG" "$BASE/src"
echo "IMAGE_TAG=$TAG" > "$BASE/compose/.env"
cd "$BASE/compose" && docker compose up -d
REMOTE

for i in $(seq 1 60); do
  code=$(ssh "$DEPLOY_HOST" "curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:$DEPLOY_PORT/api/status" 2>/dev/null || true)
  if [ "$code" = 401 ] || [ "$code" = 200 ]; then echo "Läuft: quasselpage:$TAG"; exit 0; fi
  sleep 2
done
echo "Server antwortet nicht – Logs: ssh $DEPLOY_HOST docker logs quasselpage" >&2
exit 1
