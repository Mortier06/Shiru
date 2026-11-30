use std::hash::{DefaultHasher, Hasher};
use std::sync::Arc;

use axum::body::Bytes;
use chrono::{DateTime, Utc};
use reqwest::Client;
use serde::Serialize;
use tokio::sync::RwLock;

use crate::db::Db;
use crate::fetchers::FeedVersions;
use crate::models::{Article, Feed, Mutes};
use crate::thumb_store::ThumbStore;

#[derive(Clone)]
pub struct AppState {
    /// What /articles answers, kept ready as JSON
    pub snapshot: Arc<RwLock<Shown>>,
    pub client: Client,
    /// Small JPEGs made by /thumb, kept on disk
    pub thumbs: Arc<ThumbStore>,
    /// Every article from the last months (SQLite)
    pub db: Db,
    /// The feeds from feeds.toml
    pub feeds: Arc<Vec<Feed>>,
    /// Held while the feeds are being fetched, so two refreshes never run at once
    pub refreshing: Arc<tokio::sync::Mutex<()>>,
    /// Which version of each feed was fetched last, to fetch only changed ones
    pub feed_versions: FeedVersions,
}

/// What /articles returns: the newest articles from the database, how each feed did,
/// and the mutes (so one request brings everything the lists need).
#[derive(Clone, Debug, Default, Serialize)]
pub struct Snapshot {
    /// When the last refresh finished. None until the first one is done.
    pub updated_at: Option<DateTime<Utc>>,
    /// How each feed did at the last refresh, in feeds.toml order
    pub feeds: Vec<FeedStatus>,
    pub articles: Vec<Article>,
    /// For /articles/page: where the articles older than these continue
    pub next_cursor: Option<String>,
    pub mutes: Mutes,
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

/// The snapshot together with its JSON, made once per change instead of once per
/// request. The snapshot can only be changed through `change`, which makes the JSON
/// again, so the two always agree.
pub struct Shown {
    snapshot: Snapshot,
    json: Encoded,
}

/// The snapshot as JSON, and a tag that changes whenever the JSON does (the ETag)
#[derive(Clone)]
pub struct Encoded {
    pub body: Bytes,
    pub etag: String,
}

impl Shown {
    pub fn new(snapshot: Snapshot) -> Shown {
        let json = Encoded::of(&snapshot);
        Shown { snapshot, json }
    }

    pub fn get(&self) -> &Snapshot {
        &self.snapshot
    }

    pub fn json(&self) -> &Encoded {
        &self.json
    }

    pub fn change<R>(&mut self, change: impl FnOnce(&mut Snapshot) -> R) -> R {
        let result = change(&mut self.snapshot);
        self.json = Encoded::of(&self.snapshot);
        result
    }
}

impl Encoded {
    fn of(snapshot: &Snapshot) -> Encoded {
        let body = serde_json::to_vec(snapshot).expect("a snapshot is always valid JSON");
        let mut hasher = DefaultHasher::new();
        hasher.write(&body);
        Encoded {
            body: Bytes::from(body),
            etag: format!("\"{:016x}\"", hasher.finish()),
        }
    }

    /// Whether an If-None-Match header names this version. Proxies that compress the
    /// answer (nginx's gzip) make the tag weak, W/"…", so that prefix is ignored.
    pub fn matches(&self, if_none_match: &str) -> bool {
        if_none_match
            .split(',')
            .map(|tag| tag.trim().trim_start_matches("W/"))
            .any(|tag| tag == self.etag || tag == "*")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_json_and_its_tag_follow_every_change() {
        let mut shown = Shown::new(Snapshot::default());
        let before = shown.json().clone();
        assert!(before.matches(&before.etag));

        shown.change(|s| s.mutes.words.push("voetbal".into()));
        let after = shown.json();
        assert_ne!(after.etag, before.etag);
        assert!(std::str::from_utf8(&after.body).unwrap().contains("voetbal"));
        assert!(!after.matches(&before.etag));
    }

    #[test]
    fn weak_and_listed_tags_match() {
        let shown = Shown::new(Snapshot::default());
        let tag = &shown.json().etag;
        assert!(shown.json().matches(&format!("W/{tag}")));
        assert!(shown.json().matches(&format!("\"other\", {tag}")));
        assert!(!shown.json().matches("\"other\""));
    }
}
