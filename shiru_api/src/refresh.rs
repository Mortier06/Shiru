use std::path::PathBuf;
use std::time::{Duration, Instant};

use chrono::{DateTime, Months, Utc};
use tokio::time::MissedTickBehavior;

use crate::db::{Db, PageQuery, timestamp};
use crate::fetchers::{self, Fetched};
use crate::models::Article;
use crate::state::{AppState, FeedStatus};

/// How many of the newest articles /articles serves
pub const SHOWN: usize = 200;

pub struct Settings {
    /// Time between two fetches of all feeds
    pub every: Duration,
    /// Where every article is archived (on the Pi: the backup drive). None: no archive,
    /// and then nothing is ever deleted from the database either.
    pub archive_dir: Option<PathBuf>,
    /// Articles older than this leave the database (once archived)
    pub keep_months: u32,
}

/// Starts the background task that fetches all feeds now and then every `settings.every`,
/// and once a day archives and cleans up the database.
pub fn spawn(state: AppState, settings: Settings) {
    tokio::spawn(async move {
        let mut ticker = tokio::time::interval(settings.every);
        // If a refresh runs long, wait a full interval after it instead of catching up
        ticker.set_missed_tick_behavior(MissedTickBehavior::Delay);
        let mut last_maintenance_attempt = None;
        let mut last_thumb_prune: Option<Instant> = None;
        loop {
            ticker.tick().await; // the first tick fires immediately
            refresh(&state, Duration::ZERO).await;
            maintain(&state.db, &settings, &mut last_maintenance_attempt).await;
            // At the start, then once a day (after the clean-up above deleted articles)
            if last_thumb_prune.is_none_or(|last| last.elapsed() >= Duration::from_secs(24 * 60 * 60)) {
                last_thumb_prune = Some(Instant::now());
                prune_thumbs(&state).await;
            }
        }
    });
}

/// Deletes stored thumbnails no article needs any more, and old ones
async fn prune_thumbs(state: &AppState) {
    let (db, thumbs) = (state.db.clone(), state.thumbs.clone());
    let result = tokio::task::spawn_blocking(move || thumbs.prune(&db.images()?, std::time::SystemTime::now())).await;
    match result {
        Ok(Ok(deleted)) => tracing::info!(deleted, "thumbnails cleaned up"),
        Ok(Err(e)) => tracing::warn!("cleaning up thumbnails: {e:#}"),
        Err(e) => tracing::warn!("cleaning up thumbnails: {e}"),
    }
}

/// Fetches every feed and stores what came in, unless the last refresh finished less
/// than `min_age` ago ("refresh now" uses 30 s, so tapping it twice fetches once).
/// Reads the newest articles from the database again (after many changed, like "mark all
/// read"), without fetching the feeds
pub async fn reload_articles(state: &AppState) {
    let db = state.db.clone();
    match tokio::task::spawn_blocking(move || db.page(&PageQuery { limit: SHOWN, ..Default::default() })).await {
        Ok(Ok(page)) => {
            state.snapshot.write().await.change(|s| {
                s.articles = page.articles;
                s.next_cursor = page.next_cursor;
            });
        }
        Ok(Err(e)) => tracing::error!("database: {e:#}"),
        Err(e) => tracing::error!("database: {e}"),
    }
}

pub async fn refresh(state: &AppState, min_age: Duration) {
    // Waits for a refresh that is already running, then decides whether it's needed
    let _running = state.refreshing.lock().await;
    let last = state.snapshot.read().await.get().updated_at;
    if last.is_some_and(|last| (Utc::now() - last).to_std().is_ok_and(|age| age < min_age)) {
        return;
    }

    let started = Instant::now();
    // Fetch without holding the snapshot lock, so /articles keeps answering meanwhile
    let results = fetchers::fetch_all(&state.client, &state.feeds, &state.feed_versions).await;
    let now = Utc::now();

    // Store what came in; serve the newest from the database. A feed that failed, or
    // hasn't changed, simply adds nothing this time: its articles are in the database.
    let fresh: Vec<Article> = results
        .iter()
        .filter_map(|(_, result)| result.as_ref().ok()?.as_ref())
        .flatten()
        .cloned()
        .collect();
    let unchanged = results.iter().filter(|(_, result)| matches!(result, Ok(None))).count();
    let db = state.db.clone();
    let stored = tokio::task::spawn_blocking(move || {
        db.upsert(&fresh, now)?;
        db.set_meta("last_refresh", &timestamp(now))?;
        Ok::<_, anyhow::Error>((db.page(&PageQuery { limit: SHOWN, ..Default::default() })?, db.count_by_source()?))
    })
    .await
    .map_err(anyhow::Error::from)
    .and_then(|stored| stored);

    let mut shown = state.snapshot.write().await;
    shown.change(|snapshot| {
        snapshot.feeds = feed_statuses(&snapshot.feeds, &results, now);
        snapshot.updated_at = Some(now);
        match stored {
            Ok((page, counts)) => {
                snapshot.articles = page.articles;
                snapshot.next_cursor = page.next_cursor;
                for feed in &mut snapshot.feeds {
                    feed.articles = counts.get(&feed.name).copied().unwrap_or(0);
                }
            }
            Err(e) => tracing::error!("database: {e:#} (showing the previous articles)"),
        }
    });
    let snapshot = shown.get();

    let failing: Vec<&FeedStatus> = snapshot.feeds.iter().filter(|f| f.error.is_some()).collect();
    for feed in &failing {
        tracing::warn!("{}: {}", feed.name, feed.error.as_deref().unwrap_or_default());
    }

    tracing::info!(
        articles = snapshot.articles.len(),
        unchanged,
        failed = failing.len(),
        took = ?started.elapsed(),
        "feeds refreshed"
    );
}

/// Once a day: append new articles to the archive, then delete articles older than
/// `keep_months` from the database (only archived ones). After a failure, for example
/// the backup drive missing, it tries again an hour later.
async fn maintain(db: &Db, settings: &Settings, last_attempt: &mut Option<Instant>) {
    let Some(dir) = settings.archive_dir.clone() else {
        return;
    };
    if last_attempt.is_some_and(|t| t.elapsed() < Duration::from_secs(60 * 60)) {
        return;
    }

    let db = db.clone();
    let keep_months = settings.keep_months;
    let result = tokio::task::spawn_blocking(move || -> anyhow::Result<Option<(usize, usize)>> {
        let now = Utc::now();
        let last: Option<DateTime<Utc>> = db.get_meta("last_archive")?.and_then(|s| s.parse().ok());
        if last.is_some_and(|last| now - last < chrono::Duration::hours(24)) {
            return Ok(None); // done today
        }
        let archived = db.archive(&dir)?;
        let cutoff = now - Months::new(keep_months);
        let deleted = db.prune(cutoff)?;
        db.set_meta("last_archive", &timestamp(now))?;
        Ok(Some((archived, deleted)))
    })
    .await
    .map_err(anyhow::Error::from)
    .and_then(|result| result);

    match result {
        Ok(None) => {}
        Ok(Some((archived, deleted))) => {
            *last_attempt = Some(Instant::now());
            tracing::info!(archived, deleted, "archive and clean-up done");
        }
        Err(e) => {
            *last_attempt = Some(Instant::now());
            tracing::warn!("archive: {e:#}; nothing deleted, trying again in an hour");
        }
    }
}

/// How each feed did in this refresh. A failing feed keeps its last success time from
/// `old`, and its error is recorded for the Sources page.
pub fn feed_statuses(
    old: &[FeedStatus],
    results: &[(String, Fetched)],
    now: DateTime<Utc>,
) -> Vec<FeedStatus> {
    results
        .iter()
        .map(|(name, result)| match result {
            // Fetched, or unchanged since the last fetch: working either way
            Ok(_) => FeedStatus {
                name: name.clone(),
                last_success: Some(now),
                error: None,
                articles: 0, // counted in the database afterwards
            },
            Err(e) => FeedStatus {
                name: name.clone(),
                last_success: old.iter().find(|f| &f.name == name).and_then(|f| f.last_success),
                error: Some(format!("{e:#}")),
                articles: 0,
            },
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use anyhow::anyhow;
    use chrono::TimeZone;

    fn at(hour: u32) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(2026, 11, 29, hour, 0, 0).unwrap()
    }

    #[test]
    fn working_feeds_record_this_refresh_as_their_last_success() {
        let statuses = feed_statuses(&[], &[("A".to_string(), Ok(Some(vec![]))), ("B".to_string(), Ok(None))], at(12));
        assert!(statuses.iter().all(|f| f.error.is_none() && f.last_success == Some(at(12))));
        assert_eq!(statuses.iter().map(|f| f.name.as_str()).collect::<Vec<_>>(), ["A", "B"], "feeds.toml order");
    }

    #[test]
    fn a_failing_feed_keeps_its_last_success_and_gets_its_error() {
        let old = feed_statuses(&[], &[("B".to_string(), Ok(Some(vec![])))], at(10));
        let new = feed_statuses(
            &old,
            &[("B".to_string(), Err(anyhow!("timed out").context("request failed")))],
            at(12),
        );
        assert_eq!(new[0].last_success, Some(at(10)));
        assert_eq!(new[0].error.as_deref(), Some("request failed: timed out"));
    }

    #[test]
    fn a_feed_that_never_worked_has_no_last_success() {
        let statuses = feed_statuses(&[], &[("C".to_string(), Err(anyhow!("parse failed")))], at(12));
        assert_eq!(statuses[0].last_success, None);
    }
}
