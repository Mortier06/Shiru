use std::time::Duration;

use axum::extract::{Query, State};
use axum::http::{HeaderMap, StatusCode, header};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post, put};
use axum::{Json, Router};
use chrono::{DateTime, SecondsFormat, TimeDelta, Utc};
use serde::{Deserialize, Serialize};

use crate::db::{Page, PageQuery, StoredReadable};
use crate::models::{Article, Mutes, is_web_url};
use crate::reader::{self, Readable};
use crate::refresh;
use crate::state::{AppState, Encoded};

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/articles", get(articles))
        .route("/articles/page", get(page))
        // Under /articles, not /saved: that is the Saved page's address, and a reload
        // there has to get the app, not this JSON
        .route("/articles/saved", get(saved).put(set_saved))
        .route("/articles/read", get(read))
        .route("/articles/seen", put(set_seen))
        .route("/articles/seen/all", post(mark_all_seen))
        .route("/articles/seen/undo", post(undo_seen))
        .route("/articles/mutes", get(mutes).put(set_mutes))
        .route("/refresh", post(refresh_now))
}

/// GET /articles: the newest articles, how each feed did, the cursor for older ones and
/// the mutes. Made into JSON once per change; when the app already has this version
/// (If-None-Match), only "304 Not Modified" goes back.
async fn articles(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let json = state.snapshot.read().await.json().clone();
    let known = headers
        .get(header::IF_NONE_MATCH)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|tags| json.matches(tags));
    if known {
        return (StatusCode::NOT_MODIFIED, [(header::ETAG, json.etag)]).into_response();
    }
    snapshot_response(json)
}

/// The snapshot's JSON with its ETag. no-cache: the browser may keep it, but asks every
/// time whether it's still the newest (and gets a 304 when it is).
fn snapshot_response(json: Encoded) -> Response {
    (
        [
            (header::CONTENT_TYPE, "application/json".to_string()),
            (header::ETAG, json.etag),
            (header::CACHE_CONTROL, "no-cache".to_string()),
        ],
        json.body,
    )
        .into_response()
}

/// Changes one article in the snapshot, if it's among the newest, so /articles agrees at once
async fn change_shown(state: &AppState, source: &str, id: &str, change: impl FnOnce(&mut Article)) {
    let mut shown = state.snapshot.write().await;
    if shown.get().articles.iter().any(|a| a.source == source && a.id == id) {
        shown.change(|s| {
            if let Some(article) = s.articles.iter_mut().find(|a| a.source == source && a.id == id) {
                change(article);
            }
        });
    }
}

#[derive(Deserialize)]
struct PageParams {
    cursor: Option<String>,
    source: Option<String>,
    /// Search words
    q: Option<String>,
    limit: Option<usize>,
}

/// GET /articles/page?cursor=…&source=…&q=…&limit=…: older articles, one source's,
/// or search results, from everything in the database
async fn page(State(state): State<AppState>, Query(params): Query<PageParams>) -> Result<Json<Page>, StatusCode> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        db.page(&PageQuery {
            cursor: params.cursor.as_deref().filter(|c| !c.is_empty()),
            source: params.source.as_deref().filter(|s| !s.is_empty()),
            search: params.q.as_deref(),
            limit: params.limit.unwrap_or(50).clamp(1, 100),
        })
    })
    .await
    .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?
    .map(Json)
    .map_err(|e| {
        tracing::warn!("page: {e:#}");
        StatusCode::BAD_REQUEST // in practice: a cursor that isn't one
    })
}

/// GET /articles/saved: every saved article, most recently saved first
async fn saved(State(state): State<AppState>) -> Result<Json<Vec<Article>>, StatusCode> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || db.saved())
        .await
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?
        .map(Json)
        .map_err(|e| {
            tracing::error!("saved: {e:#}");
            StatusCode::INTERNAL_SERVER_ERROR
        })
}

#[derive(Deserialize)]
struct SaveRequest {
    source: String,
    id: String,
    saved: bool,
}

/// PUT /articles/saved {"source", "id", "saved"}: saves or unsaves an article
async fn set_saved(State(state): State<AppState>, Json(request): Json<SaveRequest>) -> StatusCode {
    let db = state.db.clone();
    let (source, id, saved) = (request.source.clone(), request.id.clone(), request.saved);
    let result = tokio::task::spawn_blocking(move || db.set_saved(&source, &id, saved, Utc::now())).await;

    match result {
        Ok(Ok(true)) => {
            change_shown(&state, &request.source, &request.id, |a| a.saved = request.saved).await;
            StatusCode::NO_CONTENT
        }
        Ok(Ok(false)) => StatusCode::NOT_FOUND,
        Ok(Err(e)) => {
            tracing::error!("save: {e:#}");
            StatusCode::INTERNAL_SERVER_ERROR
        }
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR,
    }
}

#[derive(Deserialize)]
struct ArticleParams {
    source: String,
    id: String,
}

#[derive(Serialize)]
struct ReadResponse {
    article: Article,
    /// The article's text from its web page; None when that didn't work
    content: Option<Readable>,
    /// Why there is no content
    problem: Option<String>,
}

/// A page that had no readable article is tried again after this long
const RETRY_FAILED_AFTER: TimeDelta = TimeDelta::hours(6);

/// GET /articles/read?source=…&id=…: the article with its text for the reader view.
/// The page is fetched the first time and the result kept, so it opens instantly after
/// that, and saved articles stay readable after the site takes them down.
async fn read(
    State(state): State<AppState>,
    Query(params): Query<ArticleParams>,
) -> Result<Json<ReadResponse>, StatusCode> {
    let db = state.db.clone();
    let (source, id) = (params.source.clone(), params.id.clone());
    let (article, stored) = tokio::task::spawn_blocking(move || -> anyhow::Result<_> {
        Ok((db.article(&source, &id)?, db.readable(&source, &id)?))
    })
    .await
    .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?
    .map_err(|e| {
        tracing::error!("read: {e:#}");
        StatusCode::INTERNAL_SERVER_ERROR
    })?;
    // Only stored articles: this can't be used to fetch anything else
    let article = article.ok_or(StatusCode::NOT_FOUND)?;

    let content = match stored {
        Some(StoredReadable {
            content: Ok(readable),
            ..
        }) => Ok(readable),
        Some(StoredReadable {
            content: Err(problem),
            fetched_at,
        }) if Utc::now() - fetched_at < RETRY_FAILED_AFTER => Err(problem),
        _ => fetch_readable(&state, &article).await,
    };

    Ok(Json(match content {
        Ok(readable) => ReadResponse {
            article,
            content: Some(readable),
            problem: None,
        },
        Err(problem) => ReadResponse {
            article,
            content: None,
            problem: Some(problem),
        },
    }))
}

/// Fetches and extracts the article's page, and stores the result. A failure that may
/// pass (the site is down or slow) isn't stored, so the next open tries again.
async fn fetch_readable(state: &AppState, article: &Article) -> Result<Readable, String> {
    if !is_web_url(&article.link) {
        return Err("the article has no web address".into());
    }
    let result = reader::fetch(&state.client, &article.link).await;
    if let Err(e) = &result {
        tracing::warn!("reader view for {}: {e:#}", article.link);
    }
    let transient = result
        .as_ref()
        .err()
        .and_then(|e| e.downcast_ref::<reqwest::Error>())
        .is_some_and(|e| {
            e.is_timeout()
                || e.is_connect()
                || e.status()
                    .is_some_and(|s| s.is_server_error() || s.as_u16() == 429)
        });
    let result = result.map_err(|e| format!("{e:#}"));

    if !transient {
        let (db, source, id, stored) = (
            state.db.clone(),
            article.source.clone(),
            article.id.clone(),
            result.clone(),
        );
        let saved =
            tokio::task::spawn_blocking(move || db.set_readable(&source, &id, &stored, Utc::now()))
                .await;
        if let Ok(Err(e)) = saved {
            tracing::error!("storing reader view: {e:#}");
        }
    }
    result
}

#[derive(Deserialize)]
struct SeenRequest {
    source: String,
    id: String,
    read: bool,
}

/// PUT /articles/seen {"source", "id", "read"}: marks an article read or unread
async fn set_seen(State(state): State<AppState>, Json(request): Json<SeenRequest>) -> StatusCode {
    let db = state.db.clone();
    let (source, id, read) = (request.source.clone(), request.id.clone(), request.read);
    match tokio::task::spawn_blocking(move || db.set_read(&source, &id, read, Utc::now())).await {
        Ok(Ok(true)) => {
            change_shown(&state, &request.source, &request.id, |a| a.read = request.read).await;
            StatusCode::NO_CONTENT
        }
        Ok(Ok(false)) => StatusCode::NOT_FOUND,
        Ok(Err(e)) => {
            tracing::error!("read: {e:#}");
            StatusCode::INTERNAL_SERVER_ERROR
        }
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR,
    }
}

#[derive(Deserialize)]
struct MarkAllRequest {
    /// When the list on screen was made (its updated_at): articles that arrived after
    /// weren't seen, so they stay unread
    until: DateTime<Utc>,
    /// Only this source's
    source: Option<String>,
}

#[derive(Serialize)]
struct MarkAllResponse {
    marked: usize,
    /// For /articles/seen/undo
    stamp: String,
}

/// POST /articles/seen/all {"until", "source"?}: everything unread up to `until` becomes read
async fn mark_all_seen(
    State(state): State<AppState>,
    Json(request): Json<MarkAllRequest>,
) -> Result<Json<MarkAllResponse>, StatusCode> {
    // Unique to this one call (ms), so an undo touches exactly these articles
    let stamp = Utc::now().to_rfc3339_opts(SecondsFormat::Millis, true);
    let (db, until, source, batch) = (state.db.clone(), request.until.min(Utc::now()), request.source, stamp.clone());
    let marked = blocking(move || db.mark_all_read(until, source.as_deref(), &batch)).await?;
    refresh::reload_articles(&state).await;
    Ok(Json(MarkAllResponse { marked, stamp }))
}

#[derive(Deserialize)]
struct UndoRequest {
    stamp: String,
}

/// POST /articles/seen/undo {"stamp"}: the articles one "mark all read" marked are unread again
async fn undo_seen(State(state): State<AppState>, Json(request): Json<UndoRequest>) -> Result<StatusCode, StatusCode> {
    let db = state.db.clone();
    blocking(move || db.undo_read(&request.stamp)).await?;
    refresh::reload_articles(&state).await;
    Ok(StatusCode::NO_CONTENT)
}

impl Mutes {
    /// Trimmed, without empties or repeats (ignoring case), and within limits
    fn cleaned(self) -> Result<Mutes, StatusCode> {
        fn clean(list: Vec<String>) -> Result<Vec<String>, StatusCode> {
            let mut out: Vec<String> = Vec::new();
            for item in list {
                let item = item.split_whitespace().collect::<Vec<_>>().join(" ");
                if item.is_empty() || out.iter().any(|o| o.to_lowercase() == item.to_lowercase()) {
                    continue;
                }
                if item.chars().count() > 80 {
                    return Err(StatusCode::UNPROCESSABLE_ENTITY);
                }
                out.push(item);
            }
            if out.len() > 200 {
                return Err(StatusCode::UNPROCESSABLE_ENTITY);
            }
            Ok(out)
        }
        Ok(Mutes { words: clean(self.words)?, sources: clean(self.sources)? })
    }
}

/// GET /articles/mutes (also part of /articles; the Android app's older versions ask here)
async fn mutes(State(state): State<AppState>) -> Json<Mutes> {
    Json(state.snapshot.read().await.get().mutes.clone())
}

/// PUT /articles/mutes {"words": [...], "sources": [...]}: replaces them
async fn set_mutes(State(state): State<AppState>, Json(request): Json<Mutes>) -> Result<Json<Mutes>, StatusCode> {
    let mutes = request.cleaned()?;
    let (db, json) = (state.db.clone(), serde_json::to_string(&mutes).map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?);
    blocking(move || db.set_meta("mutes", &json)).await?;
    let shown = mutes.clone();
    state.snapshot.write().await.change(|s| s.mutes = shown);
    Ok(Json(mutes))
}

/// Runs database work off the request threads; any error is a 500, logged
async fn blocking<T: Send + 'static>(work: impl FnOnce() -> anyhow::Result<T> + Send + 'static) -> Result<T, StatusCode> {
    tokio::task::spawn_blocking(work)
        .await
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?
        .map_err(|e| {
            tracing::error!("database: {e:#}");
            StatusCode::INTERNAL_SERVER_ERROR
        })
}

/// POST /refresh: fetches the feeds now (unless that happened in the last 30 s), then
/// answers like /articles
async fn refresh_now(State(state): State<AppState>) -> Response {
    refresh::refresh(&state, Duration::from_secs(30)).await;
    snapshot_response(state.snapshot.read().await.json().clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mutes_are_trimmed_without_repeats_and_within_limits() {
        let cleaned = Mutes {
            words: vec!["  voetbal ".into(), "Voetbal".into(), "".into(), "Champions   League".into()],
            sources: vec!["BBC World".into()],
        }
        .cleaned()
        .unwrap();
        assert_eq!(cleaned.words, ["voetbal", "Champions League"]);
        assert_eq!(cleaned.sources, ["BBC World"]);

        let too_long = Mutes { words: vec!["x".repeat(81)], sources: vec![] };
        assert_eq!(too_long.cleaned(), Err(StatusCode::UNPROCESSABLE_ENTITY));
        let too_many = Mutes { words: (0..201).map(|n| n.to_string()).collect(), sources: vec![] };
        assert_eq!(too_many.cleaned(), Err(StatusCode::UNPROCESSABLE_ENTITY));
    }
}
