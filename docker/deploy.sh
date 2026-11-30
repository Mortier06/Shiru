#!/bin/sh
# Deploys Shiru to another machine over SSH: tests, copies this repo to ~/shiru there,
# builds both images there and (re)starts the two containers.
#   docker/deploy.sh
# Settings come from .env (see .env.example): DEPLOY_HOST (required), DEPLOY_STACK,
# SHIRU_SERVER (with it, the Android app is built and served at /android/shiru.apk).
set -eu
cd "$(dirname "$0")/.."
if [ -f .env ]; then
  set -a
  . ./.env
  set +a
fi
: "${DEPLOY_HOST:?Set DEPLOY_HOST=user@server in .env}"

# Nothing is copied unless the API's and the frontend's tests pass and the frontend
# lints clean
echo "Testing…"
(cd shiru_api && cargo test --quiet)
(cd shiru_web_react && npm run --silent test && npm run --silent lint)

# The Android app, when its address and toolchain (JDK 21, Android SDK) are here
if [ -n "${SHIRU_SERVER:-}" ] && [ -d "${ANDROID_HOME:-$HOME/Android/Sdk}" ]; then
  echo "Building the Android app…"
  shiru_android/build-apk.sh
else
  echo "No SHIRU_SERVER or Android SDK: the Android app is left out of this deploy."
fi

# Not copied: build output, and a local development database (cargo run creates shiru.db)
rsync -a --delete --exclude .git --exclude target --exclude node_modules --exclude dist \
  --exclude .gradle --exclude .kotlin --exclude build \
  --exclude '*.db' --exclude '*.db-wal' --exclude '*.db-shm' ./ "$DEPLOY_HOST:shiru/"

ssh "$DEPLOY_HOST" sh -s -- "${DEPLOY_STACK:-}" <<'REMOTE'
set -eu
cd ~/shiru
# Plain `docker build`: `docker compose build` needs buildx 0.17+, which older distros
# (Debian 12) don't ship. --network host: build steps can resolve names even where a
# firewall keeps containers off the host's own DNS.
echo "Building shiru-api (Rust; a few minutes when dependencies change)…"
docker build -q --network host -t shiru-api:local -f docker/api.Dockerfile shiru_api
echo "Building shiru-web…"
docker build -q --network host -t shiru-web:local -f docker/web.Dockerfile --build-context nginx-config=docker shiru_web_react

# A compose file of your own that defines shiru-api and shiru-web, or this repo's
STACK=${1:+$HOME/$1}
if [ -n "$STACK" ] && docker compose -f "$STACK" config --services | grep -qx shiru-web; then
  docker compose -f "$STACK" up -d shiru-api shiru-web
  docker compose -f "$STACK" ps shiru-api shiru-web --format "table {{.Name}}\t{{.Status}}"
else
  docker compose up -d --no-build
  docker compose ps --format "table {{.Name}}\t{{.Status}}"
fi
REMOTE
