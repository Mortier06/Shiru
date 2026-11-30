//! The article database (SQLite) and the archive on the backup drive.
//!
//! The database keeps recent articles (the last few months) and is what the app shows.
//! The archive keeps every article ever seen, compressed, one file per month:
//! `<archive>/2026-11.jsonl.zst`, one JSON object per line. Files are only ever appended
//! to, and an article leaves the database only after it is safely in the archive.

use std::collections::BTreeMap;
use std::fs::OpenOptions;
use std::io::Write;
use std::path::Path;
use std::sync::{Arc, Mutex};

use anyhow::{Context, bail};
use chrono::{DateTime, SecondsFormat, Utc};
use rusqlite::types::Value;
use rusqlite::{Connection, OptionalExtension, Row, params, params_from_iter};
use serde::Serialize;

use crate::models::Article;
use crate::reader::Readable;

/// This file must exist in the archive folder. On the Pi the folder is on the backup
/// drive: when the drive isn't mounted the file is missing, and nothing is archived
/// or deleted, instead of writing to the empty folder the drive is mounted on.
pub const ARCHIVE_MARKER: &str = ".shiru-archive";

/// Opened once and shared; every call locks it, so calls never overlap.
#[derive(Clone)]
pub struct Db {
    conn: Arc<Mutex<Connection>>,
}

/// One line of an archive file
#[derive(Serialize)]
struct ArchivedArticle {
    #[serde(flatten)]
    article: Article,
    /// When this server first saw the article
    first_seen: String,
}

/// Which articles to list: all, one source's, or those matching a search; newest first
#[derive(Default)]
pub struct PageQuery<'a> {
    /// Continue after this point (`Page::next_cursor` of the page before)
    pub cursor: Option<&'a str>,
    pub source: Option<&'a str>,
    /// Words to search for in title, summary and source
    pub search: Option<&'a str>,
    pub limit: usize,
}

#[derive(Debug, Serialize)]
pub struct Page {
    pub articles: Vec<Article>,
    /// Pass this as `cursor` for the next, older page; None when there is no more
    pub next_cursor: Option<String>,
    /// How many articles match in total (all pages)
    pub total: usize,
}

/// What the reader view got from an article's page, and when
#[derive(Debug, PartialEq)]
pub struct StoredReadable {
    pub fetched_at: DateTime<Utc>,
    /// The article's text, or why there is none
    pub content: Result<Readable, String>,
}

/// The columns every article query selects, in the order `article_from_row` reads them
const COLUMNS: &str =
    "a.source, a.id, a.title, a.link, a.published, a.summary, a.image, a.saved, a.read_at IS NOT NULL";
/// How many columns that is: a query's own extra columns come after
const N_COLUMNS: usize = 9;
/// Newest first; source and id break ties, so every article has a unique place
const SORT_KEY: &str = "COALESCE(a.published, a.first_seen)";
/// Separates the parts of a cursor: a character that's in no date, feed name or id
const CURSOR_SEPARATOR: char = '\u{1f}';

impl Db {
    pub fn open(path: &Path) -> anyhow::Result<Db> {
        let conn = Connection::open(path).with_context(|| format!("opening {}", path.display()))?;
        Db::init(conn)
    }

    #[cfg(test)]
    pub fn in_memory() -> Db {
        Db::init(Connection::open_in_memory().unwrap()).unwrap()
    }

    fn init(conn: Connection) -> anyhow::Result<Db> {
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;  -- readers and the writer don't block each other
             -- Safe with WAL: a power cut can lose the last moments, never corrupt. Spares
             -- a disk sync on every tap (read, save) on the Pi's storage.
             PRAGMA synchronous = NORMAL;
             PRAGMA busy_timeout = 5000;
             PRAGMA temp_store = MEMORY;
             PRAGMA cache_size = -8000;  -- KiB: the whole database, for a long time
             CREATE TABLE IF NOT EXISTS articles (
                 source     TEXT NOT NULL,
                 id         TEXT NOT NULL,
                 title      TEXT NOT NULL,
                 link       TEXT NOT NULL,
                 published  TEXT,              -- RFC 3339, UTC
                 summary    TEXT,
                 image      TEXT,
                 first_seen TEXT NOT NULL,     -- when this server first saw it
                 archived   INTEGER NOT NULL DEFAULT 0,  -- 1 once in the archive
                 PRIMARY KEY (source, id)
             );
             CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);",
        )?;

        // Added after the first version: saved articles
        let has_saved: bool = conn
            .prepare("SELECT 1 FROM pragma_table_info('articles') WHERE name = 'saved'")?
            .exists([])?;
        if !has_saved {
            conn.execute_batch(
                "ALTER TABLE articles ADD COLUMN saved INTEGER NOT NULL DEFAULT 0;
                 ALTER TABLE articles ADD COLUMN saved_at TEXT;",
            )?;
        }

        // Added later: read/unread, kept on the server so every device agrees
        let has_read: bool = conn
            .prepare("SELECT 1 FROM pragma_table_info('articles') WHERE name = 'read_at'")?
            .exists([])?;
        if !has_read {
            conn.execute_batch("ALTER TABLE articles ADD COLUMN read_at TEXT;")?;
        }

        conn.execute_batch(
            "-- Newest first, all sources or one: the lists read these in order, so a page
             -- reads just its rows (no sorting the whole table). They hold the whole sort
             -- key, source and id included; with the date alone SQLite doesn't use them.
             DROP INDEX IF EXISTS articles_newest;
             CREATE INDEX IF NOT EXISTS articles_order
                 ON articles (COALESCE(published, first_seen), source, id);
             CREATE INDEX IF NOT EXISTS articles_by_source
                 ON articles (source, COALESCE(published, first_seen), id);

             -- /thumb asks whether an image belongs to an article
             CREATE INDEX IF NOT EXISTS articles_image ON articles (image) WHERE image IS NOT NULL;

             -- Search: a full-text index of title, summary and source, kept in step with
             -- the articles table by the triggers below. remove_diacritics: 'lencois'
             -- finds 'Lençóis'.
             CREATE VIRTUAL TABLE IF NOT EXISTS articles_fts USING fts5(
                 title, summary, source,
                 content = 'articles', content_rowid = 'rowid',
                 tokenize = 'unicode61 remove_diacritics 2'
             );
             CREATE TRIGGER IF NOT EXISTS articles_fts_insert AFTER INSERT ON articles BEGIN
                 INSERT INTO articles_fts (rowid, title, summary, source)
                 VALUES (new.rowid, new.title, new.summary, new.source);
             END;
             CREATE TRIGGER IF NOT EXISTS articles_fts_delete AFTER DELETE ON articles BEGIN
                 INSERT INTO articles_fts (articles_fts, rowid, title, summary, source)
                 VALUES ('delete', old.rowid, old.title, old.summary, old.source);
             END;
             CREATE TRIGGER IF NOT EXISTS articles_fts_update AFTER UPDATE OF title, summary, source ON articles BEGIN
                 INSERT INTO articles_fts (articles_fts, rowid, title, summary, source)
                 VALUES ('delete', old.rowid, old.title, old.summary, old.source);
                 INSERT INTO articles_fts (rowid, title, summary, source)
                 VALUES (new.rowid, new.title, new.summary, new.source);
             END;

             -- Reader view: each opened article's page reduced to its text, fetched once.
             -- html is NULL when that failed, with the reason in problem. Rows go when
             -- their article is pruned.
             CREATE TABLE IF NOT EXISTS readable (
                 source     TEXT NOT NULL,
                 id         TEXT NOT NULL,
                 fetched_at TEXT NOT NULL,
                 html       TEXT,
                 byline     TEXT,
                 minutes    INTEGER,
                 problem    TEXT,
                 PRIMARY KEY (source, id)
             );

             -- Rebuilt at every start: a fraction of a second for months of articles, and
             -- the index is then right even for articles stored before it existed.
             INSERT INTO articles_fts (articles_fts) VALUES ('rebuild');",
        )?;

        Ok(Db {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    /// Adds new articles and updates changed ones. A changed article is archived again,
    /// so the archive also has the new version. Never touches `saved`.
    pub fn upsert(&self, articles: &[Article], now: DateTime<Utc>) -> anyhow::Result<()> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        {
            let mut insert = tx.prepare_cached(
                "INSERT INTO articles (source, id, title, link, published, summary, image, first_seen)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
                 ON CONFLICT (source, id) DO UPDATE SET
                     title = excluded.title, link = excluded.link, published = excluded.published,
                     summary = excluded.summary, image = excluded.image, archived = 0
                 WHERE articles.title IS NOT excluded.title OR articles.link IS NOT excluded.link
                    OR articles.published IS NOT excluded.published
                    OR articles.summary IS NOT excluded.summary OR articles.image IS NOT excluded.image",
            )?;
            for a in articles {
                insert.execute(params![
                    a.source,
                    a.id,
                    a.title,
                    a.link,
                    a.published.map(timestamp),
                    a.summary,
                    a.image,
                    timestamp(now),
                ])?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    /// One page of articles, newest first. See `PageQuery`.
    pub fn page(&self, query: &PageQuery) -> anyhow::Result<Page> {
        let mut filters = Vec::new();
        let mut values: Vec<Value> = Vec::new();

        let search = query.search.and_then(fts_query);
        if let Some(search) = &search {
            filters.push("a.rowid IN (SELECT rowid FROM articles_fts WHERE articles_fts MATCH ?)".to_string());
            values.push(Value::Text(search.clone()));
        }
        if let Some(source) = query.source {
            filters.push("a.source = ?".to_string());
            values.push(Value::Text(source.to_string()));
        }
        let filter_count = values.len();
        if let Some(cursor) = query.cursor {
            let [time, source, id] = parse_cursor(cursor)?;
            filters.push(cursor_filter());
            values.extend([time, time, source, id].map(|v| Value::Text(v.to_string())));
        }
        let where_clause = if filters.is_empty() {
            String::new()
        } else {
            format!("WHERE {}", filters.join(" AND "))
        };

        let conn = self.conn.lock().unwrap();
        // One more than asked: whether it comes back says if there's a next page
        let sql = list_sql(&where_clause, query.limit + 1);
        let mut rows: Vec<(Article, String)> = conn
            .prepare_cached(&sql)?
            .query_map(params_from_iter(&values), |row| Ok((article_from_row(row)?, row.get(N_COLUMNS)?)))?
            .collect::<Result<_, _>>()?;

        let next_cursor = if rows.len() > query.limit {
            rows.truncate(query.limit);
            rows.last()
                .map(|(a, time)| [time.as_str(), &a.source, &a.id].join(&CURSOR_SEPARATOR.to_string()))
        } else {
            None
        };

        // The total ignores the cursor: it's the same for every page
        let count_filters = &filters[..filters.len() - usize::from(query.cursor.is_some())];
        let count_sql = if count_filters.is_empty() {
            "SELECT count(*) FROM articles a".to_string()
        } else {
            format!("SELECT count(*) FROM articles a WHERE {}", count_filters.join(" AND "))
        };
        let total: i64 = conn
            .prepare_cached(&count_sql)?
            .query_row(params_from_iter(&values[..filter_count]), |row| row.get(0))?;

        Ok(Page {
            articles: rows.into_iter().map(|(a, _)| a).collect(),
            next_cursor,
            total: total as usize,
        })
    }

    /// Saved articles, most recently saved first
    pub fn saved(&self) -> anyhow::Result<Vec<Article>> {
        let conn = self.conn.lock().unwrap();
        let mut select = conn.prepare_cached(&format!(
            "SELECT {COLUMNS} FROM articles a WHERE a.saved = 1 ORDER BY a.saved_at DESC"
        ))?;
        let articles = select.query_map([], article_from_row)?.collect::<Result<_, _>>()?;
        Ok(articles)
    }

    /// Saves or unsaves an article. False if there is no such article.
    pub fn set_saved(&self, source: &str, id: &str, saved: bool, now: DateTime<Utc>) -> anyhow::Result<bool> {
        let conn = self.conn.lock().unwrap();
        let saved_at = saved.then(|| timestamp(now));
        let changed = conn.execute(
            "UPDATE articles SET saved = ?1, saved_at = ?2 WHERE source = ?3 AND id = ?4",
            params![saved, saved_at, source, id],
        )?;
        Ok(changed > 0)
    }

    /// Marks an article read or unread. False if there is no such article.
    pub fn set_read(&self, source: &str, id: &str, read: bool, now: DateTime<Utc>) -> anyhow::Result<bool> {
        let conn = self.conn.lock().unwrap();
        // Already read stays read since then; unread clears it
        let changed = conn.execute(
            "UPDATE articles SET read_at = CASE WHEN ?1 THEN COALESCE(read_at, ?2) END
             WHERE source = ?3 AND id = ?4",
            params![read, timestamp(now), source, id],
        )?;
        Ok(changed > 0)
    }

    /// Marks every unread article the server had at `until` as read (all sources, or one),
    /// not ones that arrived later. They all get the same `stamp`, which `undo_read` takes
    /// to make exactly those unread again. Returns how many there were.
    pub fn mark_all_read(&self, until: DateTime<Utc>, source: Option<&str>, stamp: &str) -> anyhow::Result<usize> {
        let conn = self.conn.lock().unwrap();
        Ok(conn.execute(
            "UPDATE articles SET read_at = ?1
             WHERE read_at IS NULL AND first_seen <= ?2 AND (?3 IS NULL OR source = ?3)",
            params![stamp, timestamp(until), source],
        )?)
    }

    /// Makes the articles marked read together with `stamp` unread again
    pub fn undo_read(&self, stamp: &str) -> anyhow::Result<usize> {
        let conn = self.conn.lock().unwrap();
        Ok(conn.execute("UPDATE articles SET read_at = NULL WHERE read_at = ?1", [stamp])?)
    }

    /// How many articles each source has in the database
    pub fn count_by_source(&self) -> anyhow::Result<std::collections::HashMap<String, usize>> {
        let conn = self.conn.lock().unwrap();
        let mut select = conn.prepare_cached("SELECT source, count(*) FROM articles GROUP BY source")?;
        let counts = select
            .query_map([], |row| Ok((row.get(0)?, row.get::<_, i64>(1)? as usize)))?
            .collect::<Result<_, _>>()?;
        Ok(counts)
    }

    /// One article, if it is in the database
    pub fn article(&self, source: &str, id: &str) -> anyhow::Result<Option<Article>> {
        let conn = self.conn.lock().unwrap();
        Ok(conn
            .prepare_cached(&format!(
                "SELECT {COLUMNS} FROM articles a WHERE a.source = ?1 AND a.id = ?2"
            ))?
            .query_row([source, id], article_from_row)
            .optional()?)
    }

    /// What the reader view stored for an article, if it has been opened before
    pub fn readable(&self, source: &str, id: &str) -> anyhow::Result<Option<StoredReadable>> {
        let conn = self.conn.lock().unwrap();
        let row = conn
            .prepare_cached(
                "SELECT fetched_at, html, byline, minutes, problem FROM readable WHERE source = ?1 AND id = ?2",
            )?
            .query_row([source, id], |row| {
                let fetched_at: String = row.get(0)?;
                let content = match row.get::<_, Option<String>>(1)? {
                    Some(html) => Ok(Readable {
                        html,
                        byline: row.get(2)?,
                        minutes: row.get::<_, Option<i64>>(3)?.unwrap_or(1) as usize,
                    }),
                    None => Err(row.get::<_, Option<String>>(4)?.unwrap_or_default()),
                };
                Ok((fetched_at, content))
            })
            .optional()?;
        row.map(|(fetched_at, content)| {
            Ok(StoredReadable {
                fetched_at: fetched_at.parse()?,
                content,
            })
        })
        .transpose()
    }

    /// Stores (or replaces) what the reader view got for an article
    pub fn set_readable(
        &self,
        source: &str,
        id: &str,
        content: &Result<Readable, String>,
        now: DateTime<Utc>,
    ) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        let (html, byline, minutes, problem) = match content {
            Ok(r) => (
                Some(&r.html),
                r.byline.as_ref(),
                Some(r.minutes as i64),
                None,
            ),
            Err(problem) => (None, None, None, Some(problem)),
        };
        conn.execute(
            "INSERT OR REPLACE INTO readable (source, id, fetched_at, html, byline, minutes, problem)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![source, id, timestamp(now), html, byline, minutes, problem],
        )?;
        Ok(())
    }

    /// Every article's image URL (to know which thumbnails are still needed)
    pub fn images(&self) -> anyhow::Result<Vec<String>> {
        let conn = self.conn.lock().unwrap();
        let mut select = conn.prepare_cached("SELECT DISTINCT image FROM articles WHERE image IS NOT NULL")?;
        let images = select.query_map([], |row| row.get(0))?.collect::<Result<_, _>>()?;
        Ok(images)
    }

    /// Whether some article has this image (/thumb only serves those)
    pub fn has_image(&self, url: &str) -> anyhow::Result<bool> {
        let conn = self.conn.lock().unwrap();
        Ok(conn
            .prepare_cached("SELECT 1 FROM articles WHERE image = ?1")?
            .exists([url])?)
    }

    /// Appends every article not yet archived to `<dir>/<year-month>.jsonl.zst`, then
    /// marks them archived. Returns how many were written.
    pub fn archive(&self, dir: &Path) -> anyhow::Result<usize> {
        if !dir.join(ARCHIVE_MARKER).is_file() {
            bail!(
                "{} has no {ARCHIVE_MARKER} file (is the backup drive mounted?)",
                dir.display()
            );
        }
        // Held throughout, so no refresh can change an article between writing and marking
        let mut conn = self.conn.lock().unwrap();

        let mut by_month: BTreeMap<String, Vec<(String, String, String)>> = BTreeMap::new();
        {
            let mut select = conn.prepare(&format!(
                "SELECT {COLUMNS}, a.first_seen FROM articles a WHERE a.archived = 0 ORDER BY {SORT_KEY}"
            ))?;
            let mut rows = select.query([])?;
            while let Some(row) = rows.next()? {
                let article = article_from_row(row)?;
                let first_seen: String = row.get(N_COLUMNS)?;
                // "2026-11" from "2026-11-29T12:00:00Z"
                let month = match article.published {
                    Some(published) => timestamp(published)[..7].to_string(),
                    None => first_seen[..7].to_string(),
                };
                let (source, id) = (article.source.clone(), article.id.clone());
                let line = serde_json::to_string(&ArchivedArticle { article, first_seen })?;
                by_month.entry(month).or_default().push((source, id, line));
            }
        }

        let mut written = 0;
        for (month, records) in &by_month {
            let path = dir.join(format!("{month}.jsonl.zst"));
            let file = OpenOptions::new()
                .create(true)
                .append(true)
                .open(&path)
                .with_context(|| format!("opening {}", path.display()))?;
            // Each run adds one zstd frame; `zstd -d` reads a file of frames as one stream
            let mut encoder = zstd::Encoder::new(file, 19)?;
            for (_, _, line) in records {
                writeln!(encoder, "{line}")?;
            }
            // On the drive before the articles count as archived
            encoder.finish()?.sync_all()?;

            let tx = conn.transaction()?;
            {
                let mut mark = tx.prepare_cached("UPDATE articles SET archived = 1 WHERE source = ?1 AND id = ?2")?;
                for (source, id, _) in records {
                    mark.execute(params![source, id])?;
                }
            }
            tx.commit()?;
            written += records.len();
        }
        Ok(written)
    }

    /// Deletes archived articles that were both published and first seen before `cutoff`.
    /// Unarchived and saved articles always stay.
    /// Their reader-view text goes with them.
    pub fn prune(&self, cutoff: DateTime<Utc>) -> anyhow::Result<usize> {
        let mut conn = self.conn.lock().unwrap();
        let tx = conn.transaction()?;
        let deleted = tx.execute(
            "DELETE FROM articles WHERE archived = 1 AND saved = 0 AND first_seen < ?1
                 AND COALESCE(published, first_seen) < ?1",
            [timestamp(cutoff)],
        )?;
        tx.execute(
            "DELETE FROM readable WHERE NOT EXISTS
                 (SELECT 1 FROM articles a WHERE a.source = readable.source AND a.id = readable.id)",
            [],
        )?;
        tx.commit()?;
        Ok(deleted)
    }

    pub fn get_meta(&self, key: &str) -> anyhow::Result<Option<String>> {
        let conn = self.conn.lock().unwrap();
        Ok(conn
            .query_row("SELECT value FROM meta WHERE key = ?1", [key], |row| row.get(0))
            .optional()?)
    }

    pub fn set_meta(&self, key: &str, value: &str) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO meta (key, value) VALUES (?1, ?2)
             ON CONFLICT (key) DO UPDATE SET value = excluded.value",
            [key, value],
        )?;
        Ok(())
    }
}

/// Reads the `COLUMNS` of a row
fn article_from_row(row: &Row) -> rusqlite::Result<Article> {
    Ok(Article {
        source: row.get(0)?,
        id: row.get(1)?,
        title: row.get(2)?,
        link: row.get(3)?,
        published: row.get::<_, Option<String>>(4)?.and_then(|s| s.parse().ok()),
        summary: row.get(5)?,
        image: row.get(6)?,
        saved: row.get(7)?,
        read: row.get(8)?,
    })
}

/// A page of articles, newest first
fn list_sql(where_clause: &str, limit: usize) -> String {
    format!(
        "SELECT {COLUMNS}, {SORT_KEY} FROM articles a {where_clause}
         ORDER BY {SORT_KEY} DESC, a.source DESC, a.id DESC LIMIT {limit}"
    )
}

/// Articles after a cursor: values time, time, source, id. The first part is implied by
/// the second, but lets SQLite start reading the index right at the cursor instead of
/// skipping every newer article.
fn cursor_filter() -> String {
    format!("{SORT_KEY} <= ? AND ({SORT_KEY}, a.source, a.id) < (?, ?, ?)")
}

fn parse_cursor(cursor: &str) -> anyhow::Result<[&str; 3]> {
    let parts: Vec<&str> = cursor.split(CURSOR_SEPARATOR).collect();
    match parts[..] {
        [time, source, id] => Ok([time, source, id]),
        _ => bail!("not a valid cursor"),
    }
}

/// Turns what someone typed into a full-text query: every word must appear, as the start
/// of a word ("elect" finds "election"). Quoted, so characters like - or : are just text.
/// None when there are no words.
fn fts_query(text: &str) -> Option<String> {
    let words: Vec<String> = text
        .split_whitespace()
        .map(|word| format!("\"{}\"*", word.replace('"', "\"\"")))
        .collect();
    (!words.is_empty()).then(|| words.join(" "))
}

/// The one timestamp format in the database: sorts as text, e.g. 2026-11-29T12:00:00Z
pub fn timestamp(time: DateTime<Utc>) -> String {
    time.to_rfc3339_opts(SecondsFormat::Secs, true)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;
    use std::io::Read;

    fn at(month: u32, day: u32) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(2026, month, day, 12, 0, 0).unwrap()
    }

    fn article(id: &str, published: Option<DateTime<Utc>>) -> Article {
        Article {
            id: id.to_string(),
            title: format!("Title {id}"),
            link: format!("https://example.com/{id}"),
            published,
            summary: None,
            image: None,
            source: "Test".to_string(),
            saved: false,
            read: false,
        }
    }

    fn ids(articles: &[Article]) -> Vec<&str> {
        articles.iter().map(|a| a.id.as_str()).collect()
    }

    fn latest(db: &Db, limit: usize) -> Vec<Article> {
        db.page(&PageQuery { limit, ..Default::default() }).unwrap().articles
    }

    fn search(db: &Db, text: &str) -> Vec<String> {
        let page = db.page(&PageQuery { search: Some(text), limit: 50, ..Default::default() }).unwrap();
        page.articles.into_iter().map(|a| a.id).collect()
    }

    /// Pages are read from an index in order: never by sorting all articles
    #[test]
    fn pages_read_an_index_in_order() {
        let db = Db::in_memory();
        let conn = db.conn.lock().unwrap();
        let cursor = cursor_filter();
        for (filter, index) in [
            ("".to_string(), "USING INDEX articles_order"),
            (format!("WHERE {cursor}"), "USING INDEX articles_order (<expr><?)"),
            ("WHERE a.source = ?".to_string(), "USING INDEX articles_by_source (source=?)"),
            (format!("WHERE a.source = ? AND {cursor}"), "USING INDEX articles_by_source (source=? AND <expr><?)"),
        ] {
            let sql = list_sql(&filter, 51);
            let params = sql.matches('?').count();
            let plan: Vec<String> = conn
                .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
                .unwrap()
                .query_map(params_from_iter(std::iter::repeat_n("x", params)), |row| row.get(3))
                .unwrap()
                .collect::<Result<_, _>>()
                .unwrap();
            let plan = plan.join(" | ");
            assert!(plan.contains(index), "{filter}: {plan}");
            assert!(!plan.contains("TEMP B-TREE"), "{filter}: {plan}");
        }
    }

    fn archive_dir() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join(ARCHIVE_MARKER), "").unwrap();
        dir
    }

    /// Every line of every archive file, as (file name, JSON)
    fn read_archive(dir: &Path) -> Vec<(String, serde_json::Value)> {
        let mut files: Vec<_> = std::fs::read_dir(dir)
            .unwrap()
            .map(|e| e.unwrap().path())
            .filter(|p| p.extension().is_some_and(|e| e == "zst"))
            .collect();
        files.sort();
        let mut lines = Vec::new();
        for path in files {
            let mut text = String::new();
            zstd::Decoder::new(std::fs::File::open(&path).unwrap())
                .unwrap()
                .read_to_string(&mut text)
                .unwrap();
            let name = path.file_name().unwrap().to_string_lossy().to_string();
            lines.extend(text.lines().map(|l| (name.clone(), serde_json::from_str(l).unwrap())));
        }
        lines
    }

    #[test]
    fn newest_first_and_survives_reopening() {
        let file = tempfile::NamedTempFile::new().unwrap();
        let db = Db::open(file.path()).unwrap();
        db.upsert(&[article("old", Some(at(10, 1))), article("new", Some(at(11, 1)))], at(11, 2))
            .unwrap();
        drop(db);

        assert_eq!(ids(&latest(&Db::open(file.path()).unwrap(), 10)), ["new", "old"]);
    }

    #[test]
    fn an_article_seen_again_is_updated_not_duplicated() {
        let db = Db::in_memory();
        db.upsert(&[article("a", Some(at(11, 1)))], at(11, 1)).unwrap();
        let mut changed = article("a", Some(at(11, 1)));
        changed.title = "Corrected title".to_string();
        db.upsert(&[changed], at(11, 2)).unwrap();

        let all = latest(&db, 10);
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].title, "Corrected title");
    }

    #[test]
    fn pages_cover_every_article_once_in_order() {
        let db = Db::in_memory();
        // Five on the same day too, so the tie-breaker matters
        let mut articles: Vec<Article> = (1..=7).map(|d| article(&format!("d{d}"), Some(at(11, d)))).collect();
        articles.extend((1..=5).map(|n| article(&format!("same{n}"), Some(at(11, 20)))));
        db.upsert(&articles, at(11, 25)).unwrap();

        let mut seen = Vec::new();
        let mut cursor = None;
        loop {
            let page = db.page(&PageQuery { cursor: cursor.as_deref(), limit: 5, ..Default::default() }).unwrap();
            assert_eq!(page.total, 12);
            seen.extend(page.articles.into_iter().map(|a| a.id));
            match page.next_cursor {
                Some(next) => cursor = Some(next),
                None => break,
            }
        }
        assert_eq!(
            seen,
            ["same5", "same4", "same3", "same2", "same1", "d7", "d6", "d5", "d4", "d3", "d2", "d1"]
        );
    }

    #[test]
    fn a_page_can_be_one_source() {
        let db = Db::in_memory();
        let mut other = article("b1", Some(at(11, 2)));
        other.source = "Other".to_string();
        db.upsert(&[article("a1", Some(at(11, 1))), other], at(11, 3)).unwrap();

        let page = db.page(&PageQuery { source: Some("Other"), limit: 10, ..Default::default() }).unwrap();
        assert_eq!(ids(&page.articles), ["b1"]);
        assert_eq!(page.total, 1);
    }

    #[test]
    fn search_finds_word_starts_in_title_summary_and_source_ignoring_accents() {
        let db = Db::in_memory();
        let mut a = article("a", Some(at(11, 1)));
        a.title = "Spain's general election".to_string();
        let mut b = article("b", Some(at(11, 2)));
        b.summary = Some("The Milky Way over Lençóis".to_string());
        let mut c = article("c", Some(at(11, 3)));
        c.source = "BBC World".to_string();
        db.upsert(&[a, b, c], at(11, 4)).unwrap();

        assert_eq!(search(&db, "elect"), ["a"], "word start");
        assert_eq!(search(&db, "ELECTION spain"), ["a"], "every word, any case");
        assert_eq!(search(&db, "lencois"), ["b"], "accents ignored");
        assert_eq!(search(&db, "bbc"), ["c"], "the source counts");
        assert!(search(&db, "spain milky").is_empty(), "all words must match");
        assert_eq!(search(&db, "\"wor:ld-"), Vec::<String>::new(), "odd characters are just text");
        assert_eq!(search(&db, "   ").len(), 3, "no words: no search");
    }

    #[test]
    fn search_follows_changes_and_deletions() {
        let db = Db::in_memory();
        let dir = archive_dir();
        db.upsert(&[article("a", Some(at(1, 1)))], at(1, 1)).unwrap();
        let mut renamed = article("a", Some(at(1, 1)));
        renamed.title = "Brand new words".to_string();
        db.upsert(&[renamed], at(1, 2)).unwrap();
        assert!(search(&db, "Title").is_empty(), "the old title is gone from the index");
        assert_eq!(search(&db, "brand"), ["a"]);

        db.archive(dir.path()).unwrap();
        db.prune(at(11, 1)).unwrap();
        assert!(search(&db, "brand").is_empty(), "a deleted article is gone from the index");
    }

    #[test]
    fn saved_articles_are_listed_kept_through_refreshes_and_never_deleted() {
        let db = Db::in_memory();
        let dir = archive_dir();
        db.upsert(&[article("old", Some(at(1, 1))), article("other", Some(at(1, 2)))], at(1, 3)).unwrap();
        assert!(db.set_saved("Test", "other", true, at(2, 1)).unwrap());
        assert!(db.set_saved("Test", "old", true, at(2, 2)).unwrap());
        assert!(!db.set_saved("Test", "missing", true, at(2, 2)).unwrap());
        assert_eq!(ids(&db.saved().unwrap()), ["old", "other"], "most recently saved first");

        db.upsert(&[article("old", Some(at(1, 1)))], at(3, 1)).unwrap();
        assert!(latest(&db, 10).iter().all(|a| a.saved), "a refresh doesn't unsave");

        db.set_saved("Test", "other", false, at(4, 1)).unwrap();
        db.archive(dir.path()).unwrap();
        assert_eq!(db.prune(at(11, 1)).unwrap(), 1, "only the unsaved one goes");
        assert_eq!(ids(&latest(&db, 10)), ["old"]);
    }

    #[test]
    fn articles_are_counted_per_source() {
        let db = Db::in_memory();
        let mut other = article("b", Some(at(1, 1)));
        other.source = "Other".to_string();
        db.upsert(&[article("a1", Some(at(1, 1))), article("a2", Some(at(1, 2))), other], at(1, 3)).unwrap();
        let counts = db.count_by_source().unwrap();
        assert_eq!((counts["Test"], counts["Other"]), (2, 1));
    }

    #[test]
    fn has_image_knows_every_stored_image() {
        let db = Db::in_memory();
        let mut a = article("a", Some(at(1, 1)));
        a.image = Some("https://img.example.com/a.jpg".to_string());
        db.upsert(&[a], at(1, 1)).unwrap();
        assert!(db.has_image("https://img.example.com/a.jpg").unwrap());
        assert!(!db.has_image("https://example.com/anything.jpg").unwrap());
    }

    #[test]
    fn articles_are_archived_by_month_once_and_again_after_a_change() {
        let db = Db::in_memory();
        let dir = archive_dir();
        db.upsert(&[article("oct", Some(at(10, 5))), article("nov", Some(at(11, 5))), article("undated", None)], at(11, 20))
            .unwrap();

        assert_eq!(db.archive(dir.path()).unwrap(), 3);
        assert_eq!(db.archive(dir.path()).unwrap(), 0, "nothing new, nothing written");

        let mut changed = article("nov", Some(at(11, 5)));
        changed.summary = Some("Updated".to_string());
        db.upsert(&[changed], at(11, 21)).unwrap();
        assert_eq!(db.archive(dir.path()).unwrap(), 1, "the changed article is archived again");

        let lines = read_archive(dir.path());
        let in_file = |name: &str| lines.iter().filter(|(f, _)| f == name).map(|(_, v)| v["id"].as_str().unwrap().to_string()).collect::<Vec<_>>();
        assert_eq!(in_file("2026-10.jsonl.zst"), ["oct"]);
        assert_eq!(in_file("2026-11.jsonl.zst"), ["nov", "undated", "nov"], "undated goes by first_seen; appended, never rewritten");
        assert_eq!(lines.last().unwrap().1["summary"], "Updated");
        assert_eq!(lines[0].1["first_seen"], "2026-11-20T12:00:00Z");
    }

    #[test]
    fn nothing_is_archived_without_the_marker_file() {
        let db = Db::in_memory();
        db.upsert(&[article("a", Some(at(11, 1)))], at(11, 1)).unwrap();
        let empty = tempfile::tempdir().unwrap(); // like /mnt/backup with the drive missing
        let err = db.archive(empty.path()).unwrap_err();
        assert!(err.to_string().contains("is the backup drive mounted?"));
        assert_eq!(std::fs::read_dir(empty.path()).unwrap().count(), 0, "nothing written");
    }

    #[test]
    fn only_archived_articles_older_than_the_cutoff_are_deleted() {
        let db = Db::in_memory();
        let dir = archive_dir();
        // first seen long ago, published long ago: goes once archived
        db.upsert(&[article("old", Some(at(3, 1)))], at(3, 1)).unwrap();
        // published long ago but first seen recently (an old item still in a feed): stays
        db.upsert(&[article("old-but-new-here", Some(at(3, 1)))], at(11, 1)).unwrap();
        // recent: stays
        db.upsert(&[article("recent", Some(at(11, 1)))], at(11, 1)).unwrap();

        let cutoff = at(6, 1);
        assert_eq!(db.prune(cutoff).unwrap(), 0, "nothing is archived yet, so nothing goes");

        db.archive(dir.path()).unwrap();
        assert_eq!(db.prune(cutoff).unwrap(), 1);
        let mut kept: Vec<String> = latest(&db, 10).into_iter().map(|a| a.id).collect();
        kept.sort();
        assert_eq!(kept, ["old-but-new-here", "recent"]);
        assert_eq!(read_archive(dir.path()).len(), 3, "the deleted article is still in the archive");
    }

    #[test]
    fn a_database_from_before_saved_and_search_is_upgraded() {
        let file = tempfile::NamedTempFile::new().unwrap();
        {
            // The first version's table, with one article in it
            let conn = Connection::open(file.path()).unwrap();
            conn.execute_batch(
                "CREATE TABLE articles (source TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL,
                     link TEXT NOT NULL, published TEXT, summary TEXT, image TEXT, first_seen TEXT NOT NULL,
                     archived INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (source, id));
                 INSERT INTO articles VALUES ('Test', 'a', 'An older article', 'https://x', NULL, NULL, NULL,
                     '2026-11-01T00:00:00Z', 1);",
            )
            .unwrap();
        }
        let db = Db::open(file.path()).unwrap();
        assert_eq!(search(&db, "older"), ["a"], "stored before the index existed, still found");
        assert!(db.set_saved("Test", "a", true, at(11, 2)).unwrap());
    }

    #[test]
    fn one_article_can_be_looked_up() {
        let db = Db::in_memory();
        db.upsert(&[article("a", Some(at(11, 1)))], at(11, 1))
            .unwrap();
        assert_eq!(db.article("Test", "a").unwrap().unwrap().id, "a");
        assert!(db.article("Test", "nope").unwrap().is_none());
        assert!(db.article("Other", "a").unwrap().is_none());
    }

    #[test]
    fn reader_text_and_failures_are_stored_and_replaced() {
        let db = Db::in_memory();
        db.upsert(&[article("a", Some(at(11, 1)))], at(11, 1))
            .unwrap();
        assert_eq!(db.readable("Test", "a").unwrap(), None);

        db.set_readable("Test", "a", &Err("paywall".into()), at(11, 2))
            .unwrap();
        assert_eq!(
            db.readable("Test", "a").unwrap(),
            Some(StoredReadable {
                fetched_at: at(11, 2),
                content: Err("paywall".into())
            })
        );

        let text = Readable {
            html: "<p>Hi</p>".into(),
            byline: Some("Anna".into()),
            minutes: 3,
        };
        db.set_readable("Test", "a", &Ok(text.clone()), at(11, 3))
            .unwrap();
        assert_eq!(
            db.readable("Test", "a").unwrap(),
            Some(StoredReadable {
                fetched_at: at(11, 3),
                content: Ok(text)
            })
        );
    }

    #[test]
    fn reader_text_is_pruned_with_its_article_but_kept_while_saved() {
        let dir = archive_dir();
        let db = Db::in_memory();
        db.upsert(
            &[
                article("old", Some(at(1, 1))),
                article("kept", Some(at(1, 1))),
            ],
            at(1, 1),
        )
        .unwrap();
        db.set_saved("Test", "kept", true, at(1, 2)).unwrap();
        let text = Ok(Readable {
            html: "<p>Hi</p>".into(),
            byline: None,
            minutes: 1,
        });
        db.set_readable("Test", "old", &text, at(1, 2)).unwrap();
        db.set_readable("Test", "kept", &text, at(1, 2)).unwrap();
        db.archive(dir.path()).unwrap();

        assert_eq!(db.prune(at(8, 1)).unwrap(), 1);
        assert_eq!(db.readable("Test", "old").unwrap(), None);
        assert!(db.readable("Test", "kept").unwrap().is_some());
    }

    #[test]
    fn read_and_unread_are_kept_and_survive_refreshes() {
        let db = Db::in_memory();
        db.upsert(&[article("a", Some(at(11, 1))), article("b", Some(at(11, 2)))], at(11, 2)).unwrap();
        assert!(db.set_read("Test", "a", true, at(11, 3)).unwrap());
        assert!(!db.set_read("Test", "nope", true, at(11, 3)).unwrap());

        // A refresh that brings the same article again (changed even) keeps it read
        let mut changed = article("a", Some(at(11, 1)));
        changed.title = "New title".into();
        db.upsert(&[changed], at(11, 4)).unwrap();
        let read: Vec<_> = latest(&db, 10).into_iter().map(|a| (a.id, a.read)).collect();
        assert_eq!(read, [("b".to_string(), false), ("a".to_string(), true)]);

        db.set_read("Test", "a", false, at(11, 5)).unwrap();
        assert!(!db.article("Test", "a").unwrap().unwrap().read);
    }

    #[test]
    fn mark_all_read_spares_later_articles_and_other_sources_and_can_be_undone() {
        let db = Db::in_memory();
        let mut other = article("o", Some(at(11, 1)));
        other.source = "Other".into();
        db.upsert(&[article("old", Some(at(11, 1))), other], at(11, 1)).unwrap();
        db.set_read("Test", "old", true, at(11, 1)).unwrap(); // read before: stays read after undo
        db.upsert(&[article("seen", Some(at(11, 2)))], at(11, 2)).unwrap();
        db.upsert(&[article("later", Some(at(11, 4)))], at(11, 4)).unwrap();

        // The list was from 11-03: "later" wasn't in it
        assert_eq!(db.mark_all_read(at(11, 3), Some("Test"), "stamp-1").unwrap(), 1);
        let is_read = |source: &str, id: &str| db.article(source, id).unwrap().unwrap().read;
        assert!(is_read("Test", "seen") && is_read("Test", "old"));
        assert!(!is_read("Test", "later"), "arrived after the list was shown");
        assert!(!is_read("Other", "o"), "another source");

        assert_eq!(db.undo_read("stamp-1").unwrap(), 1);
        assert!(!is_read("Test", "seen"));
        assert!(is_read("Test", "old"), "read before Mark all: still read");

        assert_eq!(db.mark_all_read(at(11, 5), None, "stamp-2").unwrap(), 3);
    }

    #[test]
    fn meta_values_are_stored_and_replaced() {
        let db = Db::in_memory();
        assert_eq!(db.get_meta("k").unwrap(), None);
        db.set_meta("k", "1").unwrap();
        db.set_meta("k", "2").unwrap();
        assert_eq!(db.get_meta("k").unwrap().as_deref(), Some("2"));
    }
}
