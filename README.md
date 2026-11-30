# Shiru

A self-hosted RSS reader: a Rust server that fetches your feeds and keeps the
articles, a web app (installable on phones) and a native Android app. Saved and
read/unread sync between devices; articles open in a clean reader view.

```sh
docker compose up -d --build    # then open http://localhost:8080
```

Feeds: `shiru_api/feeds.toml`. Settings: `.env.example`. Everything else, written for
an AI assistant (and readable by people): [AI.md](AI.md).
