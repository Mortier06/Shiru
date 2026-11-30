#!/bin/sh
# Builds the signed release APK (after its tests) and puts it where the web app serves
# it, so a phone downloads it from https://<server>/android/shiru.apk. Run by
# docker/deploy.sh; the files it writes aren't in git.
#   shiru_android/build-apk.sh
set -eu
cd "$(dirname "$0")"
# SHIRU_SERVER (the address phones use) from the environment or the repo's .env
if [ -z "${SHIRU_SERVER:-}" ] && [ -f ../.env ]; then
  SHIRU_SERVER=$(sed -n 's/^SHIRU_SERVER=//p' ../.env | tail -n 1)
fi
: "${SHIRU_SERVER:?Set SHIRU_SERVER=https://your-server in .env (the address phones reach the server on)}"
export SHIRU_SERVER

# The version goes up with every commit that changes the app, and by one more while it
# has uncommitted changes (a deploy comes before its commit): the same number before
# and after committing. The app compares it with version.json to offer an update.
commits=$(git rev-list --count HEAD -- . 2>/dev/null || echo 0)
dirty=0
[ -n "$(git status --porcelain -- . 2>/dev/null)" ] && dirty=1
code=$((commits + dirty))
[ "$code" -ge 1 ] || code=1

export JAVA_HOME="${JAVA_HOME:-$(mise where java@temurin-21 2>/dev/null || true)}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
./gradlew -q --console=plain :app:testDebugUnitTest :app:assembleRelease "-Pshiru.versionCode=$code"

out=../shiru_web_react/public/android
mkdir -p "$out"
cp app/build/outputs/apk/release/app-release.apk "$out/shiru.apk"
printf '{"versionCode": %d, "versionName": "1.%d"}\n' "$code" "$code" > "$out/version.json"
echo "Android app 1.$code: $(du -h "$out/shiru.apk" | cut -f1)"
