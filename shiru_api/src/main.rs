use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::RwLock;
use tower_http::cors::CorsLayer;

use crate::db::{Db, PageQuery};
use crate::state::{AppState, Shown, Snapshot};

mod config;
mod db;
mod fetchers;
mod models;
mod net;
mod reader;
mod refresh;
mod routes;
mod state;
mod thumb_store;
mod thumbnails;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt::init();

    let feeds = config::load_feeds("feeds.toml");
    let settings = refresh::Settings {
        every: Duration::from_secs(60 * env_or("REFRESH_MINUTES", 15)),
        archive_dir: std::env::var_os("ARCHIVE_DIR").map(PathBuf::from),
        keep_months: env_or("KEEP_MONTHS", 6) as u32,
    };

    let db_path = std::env::var_os("DB_PATH").map_or_else(|| PathBuf::from("shiru.db"), PathBuf::from);
    let db = Db::open(&db_path)?;

    // Start with what the database already has, so after a restart the app shows
    // articles at once; the first refresh follows within seconds.
    let newest = db.page(&PageQuery { limit: refresh::SHOWN, ..Default::default() })?;
    let snapshot = Snapshot {
        updated_at: db.get_meta("last_refresh")?.and_then(|s| s.parse().ok()),
        feeds: Vec::new(),
        articles: newest.articles,
        next_cursor: newest.next_cursor,
        mutes: db.get_meta("mutes")?.and_then(|json| serde_json::from_str(&json).ok()).unwrap_or_default(),
    };

    let state = AppState {
        snapshot: Arc::new(RwLock::new(Shown::new(snapshot))),
        // Only public internet addresses, with limits: see net.rs
        client: net::client()?,
        // Next to the database: /data/thumbs in Docker
        thumbs: Arc::new(thumb_store::ThumbStore::open(
            db_path.parent().unwrap_or(std::path::Path::new(".")).join("thumbs"),
        )?),
        db,
        feeds: Arc::new(feeds),
        refreshing: Default::default(),
        feed_versions: Default::default(),
    };

    println!(
        "Database {}; refreshing feeds every {} min; {}",
        db_path.display(),
        settings.every.as_secs() / 60,
        match &settings.archive_dir {
            Some(dir) => format!("archiving to {}, keeping {} months", dir.display(), settings.keep_months),
            None => "no ARCHIVE_DIR: nothing is archived or deleted".to_string(),
        }
    );
    refresh::spawn(state.clone(), settings);

    let app = routes::router()
        .with_state(state)
        .layer(CorsLayer::permissive());

    // Docker sets BIND_ADDR=0.0.0.0:3000 so the server is reachable from other containers.
    let addr = std::env::var("BIND_ADDR").unwrap_or_else(|_| "127.0.0.1:3000".to_string());
    let listener = tokio::net::TcpListener::bind(&addr).await?;
    println!("Server listening on http://{addr}");
    axum::serve(listener, app).await?;
    Ok(())
}

/// A number from an environment variable, or `default` if it's missing or not a number.
fn env_or(name: &str, default: u64) -> u64 {
    std::env::var(name)
        .ok()
        .and_then(|v| v.parse().ok())
        .filter(|&n| n > 0)
        .unwrap_or(default)
}
