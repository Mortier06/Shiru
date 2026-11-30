use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use axum::body::Bytes;
use chrono::{DateTime, Utc};
use reqwest::Client;
use serde::Serialize;
use tokio::sync::RwLock;

use crate::db::Db;
use crate::fetchers::FeedVersions;
use crate::models::{Article, Feed};

#[derive(Clone)]
pub struct AppState {
    pub snapshot: Arc<RwLock<Snapshot>>,
    pub client: Client,
    /// Small JPEGs made by /thumb, by original image URL. Pruned at every refresh.
    pub thumbs: Arc<Mutex<HashMap<String, Bytes>>>,
    /// Every article from the last months (SQLite)
    pub db: Db,
    /// The feeds from feeds.toml
    pub feeds: Arc<Vec<Feed>>,
    /// Held while the feeds are being fetched, so two refreshes never run at once
    pub refreshing: Arc<tokio::sync::Mutex<()>>,
    /// Which version of each feed was fetched last, to fetch only changed ones
    pub feed_versions: FeedVersions,
}

/// What /articles returns: the newest articles from the database, and how each feed did.
#[derive(Clone, Debug, Default, Serialize)]
pub struct Snapshot {
    /// When the last refresh finished. None until the first one is done.
    pub updated_at: Option<DateTime<Utc>>,
    /// How each feed did at the last refresh, in feeds.toml order
    pub feeds: Vec<FeedStatus>,
    pub articles: Vec<Article>,
    /// For /articles/page: where the articles older than these continue
    pub next_cursor: Option<String>,
}

#[derive(Clone, Debug, Serialize)]
pub struct FeedStatus {
    pub name: String,
    /// The last time this feed was fetched and read without errors
    pub last_success: Option<DateTime<Utc>>,
    /// Why the latest fetch failed; None when it worked
    pub error: Option<String>,
    /// How many of its articles are in the database
    pub articles: usize,
}
