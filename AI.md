# Shiru: notes for an AI assistant

You're helping someone run (and maybe change) Shiru, a self-hosted RSS reader. This file
is the map: what it is, how it fits together, how to start it, and what isn't obvious.
Read it before changing anything.

## What it is

One person's news reader. A server fetches RSS feeds every 15 minutes and keeps the
articles (6 months by default); a web app (installable as a phone app, a PWA) and a
native Android app show them. Features: newest articles from all feeds, full-text
search, per-source pages, saved articles, read/unread (synced across devices), muted
words and sources, and a **reader view**: the server fetches an article's web page,
extracts the text (no ads, menus, cookie banners) and keeps it.

There are **no accounts and no login**: whoever can open the web app can use it (and
mark things read, mute, etc.). Keep it on a private network (home LAN, a VPN such as
Tailscale or WireGuard) rather than on the open internet. Don't add auth unless asked.

## Layout

```
compose.yaml          Docker: starts everything (api + web). Settings from .env
.env.example          every setting, documented; copy to .env (git-ignored)
shiru_api/            the server: Rust (axum, SQLite). feeds.toml = the feed list
shiru_web_react/      the web app: React 19, TypeScript, Vite, Tailwind 4
shiru_android/        the Android app: Kotlin, Jetpack Compose (its own README.md)
docker/               Dockerfiles, nginx.conf, deploy.sh (deploy over SSH)
```

How a request flows: the browser/phone talks only to the **web** container (nginx, port
8080 inside, `WEB_PORT` outside). nginx serves the built web app and forwards API paths
(`/articles…`, `/refresh`, `/health`, `/thumb`) to the **api** container on port 3000,
which isn't published. The Android app calls the same paths on the same address.

## Starting it

Needs Docker with Compose v2 (and buildx 0.17+ for `--build`; see Gotchas).

```sh
cp .env.example .env              # optional; defaults work
docker compose up -d --build      # first build: several minutes (Rust)
# open http://<this machine>:8080
```

- **Feeds:** edit `shiru_api/feeds.toml` (`[[feeds]]` with `name` and `url`), then
  `docker compose restart api`. Names are shown in the app and identify the source
  (renaming a feed starts it as a new source).
- **Data:** everything (articles, saved, read, mutes, reader texts) is one SQLite file
  in the `shiru-data` volume. Beside it, `thumbs/` holds the made thumbnails (about
  20 KB each, deleted with their article or after 30 days); no need to back that up. Back up: `docker compose stop api`, copy
  `/data/shiru.db` out (e.g. `docker compose cp api:/data/shiru.db .`), start again.
- **Update after a `git pull`:** `docker compose up -d --build`.
- **Logs:** `docker compose logs -f api`.
- **HTTPS:** the web app works on plain http, but phones only install it as an app
  (and keep it offline) over https. Easiest: `tailscale serve --bg --https=443
  http://localhost:8080` on the host, or any reverse proxy (Caddy, nginx) in front.

Settings (`.env`, see `.env.example`): `WEB_PORT`, `REFRESH_MINUTES`, `KEEP_MONTHS`
(articles older than this are archived to JSON and removed, **only** when
`ARCHIVE_DIR` is set up as described in compose.yaml; otherwise nothing is deleted).
The api also reads `BIND_ADDR` and `DB_PATH` (set in its Dockerfile).

## The Android app

Optional. Built on a machine with JDK 21 and the Android SDK (platform `android-37.1`,
build tools 37), not inside Docker:

```sh
echo 'SHIRU_SERVER=https://the-address-phones-use' >> .env   # built into the app
shiru_android/build-apk.sh        # unit tests, signed APK → shiru_web_react/public/android/
docker compose up -d --build      # the web image now serves it
# on the phone: <server>/android/shiru.apk   (or the link at the bottom of Sources)
```

The app checks `<server>/android/version.json` and offers newer builds itself. Details,
signing and architecture: `shiru_android/README.md`. Without `SHIRU_SERVER` the APK
build stops with a message (on purpose: the address is compiled in).

## Developing

- **API:** `cd shiru_api && cargo run` (port 3000, `shiru.db` in that folder),
  `cargo test`, `cargo clippy`. Entry `src/main.rs`; routes in `src/routes/`; feeds
  fetched in `src/fetchers.rs` + `src/refresh.rs` (conditional GET: unchanged feeds
  aren't downloaded); database and migrations in `src/db.rs`; reader view in
  `src/reader.rs`; **every outgoing request goes through `src/net.rs`** (see Security).
- **Web:** `cd shiru_web_react && npm ci && npm run dev` (Vite proxies the API to
  localhost:3000), `npm test` (Vitest), `npm run lint`. State lives in
  `src/lib/useArticleData.ts`; pages in `src/pages/`; offline support in `public/sw.js`.
- **Android:** `cd shiru_android && ./gradlew :app:testDebugUnitTest`, then
  `build-apk.sh`. `data/Store.kt` mirrors the web app's `useArticleData.ts`, and
  `data/Logic.kt` its rules (mutes, times): **change both apps together** so they agree.
- **Deploying to another machine:** `docker/deploy.sh` (needs `DEPLOY_HOST` in .env)
  runs all tests, builds the APK if it can, copies the repo over SSH and starts it there.

### API (all JSON; ids are only unique within a source, so articles are `source`+`id`)

| | |
|---|---|
| `GET /articles` | newest 200 articles, feed statuses, `updated_at`, `next_cursor`, `mutes`; with an ETag (`304` when unchanged) |
| `GET /articles/page?cursor=&source=&q=&limit=` | older pages, one source, search |
| `GET/PUT /articles/saved` | saved list / `{source,id,saved}` |
| `PUT /articles/seen` | `{source,id,read}` |
| `POST /articles/seen/all` → `/articles/seen/undo` | mark all read `{until}` → `{marked,stamp}`; undo `{stamp}` |
| `GET/PUT /articles/mutes` | `{words:[], sources:[]}` |
| `GET /articles/read?source=&id=` | reader view: article + extracted text (cached) |
| `POST /refresh` | fetch the feeds now (at most every 30 s) |
| `GET /thumb?url=` | an article's image as a small JPEG (only for stored articles), kept on disk |
| `GET /health` | `{"status":"healthy"}` |

## Security (keep these properties)

- The server fetches URLs that come from feeds (articles, images, redirects). `net.rs`
  only allows http(s) on ports 80/443 to **public** IPs, checked at DNS resolution and
  at every redirect, with size limits after decompression. This stops a feed from making
  the server read the local network. New outgoing requests must use `net::get`.
- `/thumb` and `/articles/read` only work for articles already in the database.
- Reader HTML is sanitised on the server (ammonia: formatting, links, images only), and
  the web app's Content-Security-Policy (nginx.conf) blocks scripts as a second guard.
  The Android app renders it natively (no WebView), so nothing in it can run.

## Gotchas

- **`docker compose build` needs buildx ≥ 0.17.** Debian 12's Docker packages ship
  older; then build the two images by hand, as `docker/deploy.sh` does, and run
  `docker compose up -d --no-build`.
- If image builds can't resolve hostnames (a host firewall blocking containers' DNS),
  add `--network host` to `docker build` (deploy.sh does).
- The reader view asks sites for Dutch/Belgian pages first (`Accept-Language` in
  `shiru_api/src/reader.rs`); change it for another language.
- The web app opens from the service worker's cached copy at once (never waiting for
  the network) and fetches the new one alongside: after a deploy, the new version shows
  from the second start.
- Article cards must not follow React Router's location (`useLocation`, `useNavigate`,
  `<Link>`): a kept page's `<Routes location>` gives them a new one at every render, and
  every card would redraw. They use `src/lib/navigation.ts` instead.
- `/articles` JSON is made once per change (`state.rs`, `Shown::change`): change the
  snapshot only through `change`, or the app gets the old JSON.
- `shiru_web_react/public/sw.js` must keep ignoring `/android/`: as a page navigation
  the APK would otherwise be cached as the app's start page.
- Android: Compose 1.13 needs `compileSdk` 37.1 (`release(37) { minorApiLevel = 1 }`);
  AGP 9 only has debug unit tests (`testDebugUnitTest`).
- Times from the API are RFC 3339 with up to nanoseconds; `/articles/seen/all` must be
  sent back the exact `updated_at` string it got.
