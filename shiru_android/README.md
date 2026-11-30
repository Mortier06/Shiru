# Shiru for Android

The web app (`shiru_web_react`) as a native Android app: the same screens, look and
behaviour, talking to the same API.

**Install:** build it with `build-apk.sh` (below); the server then serves it. On the
phone, open `<server>/android/shiru.apk` (or the link at the bottom of Sources in the
web app, shown on Android). Android asks once to allow installing from the browser.
After that the app says on Latest when the server has a newer version.

## How it's built

- **Kotlin + Jetpack Compose**: native UI, no WebView. Lists are `LazyColumn`s, so
  only the articles on screen exist, however long the list.
- **OkHttp + kotlinx.serialization** for the API (`data/Api.kt`), **Coil** for images
  (in memory and on disk: thumbnails are fetched once), **Jsoup** to turn the reader
  view's HTML into native blocks (`ui/reader/Html.kt`).
- `data/Store.kt` is the web app's `useArticleData`: the newest articles, saved/read
  flags changed here ahead of the server, mutes, mark all read with undo. The last
  `/articles` answer is kept on disk, so the app opens with articles on screen at once;
  opened and saved articles' texts are kept too (the last 150), readable offline.
- `data/Logic.kt` holds the rules shared with the web app (mutes, relative times,
  source summaries), with unit tests in `app/src/test`.
- Release builds are shrunk and optimised by R8 (about 3 MB).

## Building

Needs JDK 21 and the Android SDK (platform `android-37.1`, build tools 37) in
`~/Android/Sdk` or `$ANDROID_HOME`, and the server's address as phones reach it:
`SHIRU_SERVER=https://…` in the repo's `.env` (it's built into the app). Then:

    shiru_android/build-apk.sh   # tests, signed APK, copied into the web app

It puts `shiru.apk` and `version.json` in `shiru_web_react/public/android/` (not in
git), so they're part of the web image built after it: `docker compose up -d --build`
or `docker/deploy.sh` (which runs this script itself). The version number counts the
commits that touched this folder (plus one for uncommitted changes).

**Signing key:** with `~/.config/shiru-android/signing.properties` (`storeFile`,
`storePassword`, `keyAlias`, `keyPassword`), release builds are signed with that key;
without it, with the SDK's debug key (fine for personal use). Android only installs an
update signed with the same key as the installed app, so keep whichever you use.
