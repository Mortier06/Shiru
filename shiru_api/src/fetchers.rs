use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use anyhow::{Context, anyhow};
use feed_rs::parser;
use reqwest::header::{ETAG, HeaderMap, IF_MODIFIED_SINCE, IF_NONE_MATCH, LAST_MODIFIED};
use reqwest::{Client, RequestBuilder, StatusCode};

use crate::models::{self, Article, Feed};
use crate::{net, thumbnails};

/// Feeds are 20 KB to 1 MB; anything far bigger is not a feed
const MAX_FEED: usize = 10 * 1024 * 1024;

/// What one fetch of a feed gave: its articles, or None when it hasn't changed since
/// the last fetch (nothing to add: its articles are in the database already)
pub type Fetched = anyhow::Result<Option<Vec<Article>>>;

/// The version of each feed fetched last, by URL, as the server named it. Sent along
/// next time, so a feed that hasn't changed answers "304 Not Modified" with no body
/// instead of all its items again. In memory: after a restart each feed is fetched
/// in full once. (Ars, NASA, TechCrunch and Engadget support this; VRT and BBC don't,
/// and simply send the whole feed each time.)
pub type FeedVersions = Arc<Mutex<HashMap<String, Version>>>;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Version {
    etag: Option<String>,
    last_modified: Option<String>,
}

impl Version {
    fn of(headers: &HeaderMap) -> Option<Version> {
        let get = |name| headers.get(name).and_then(|v| v.to_str().ok()).map(str::to_owned);
        let version = Version { etag: get(ETAG), last_modified: get(LAST_MODIFIED) };
        (version != Version::default()).then_some(version)
    }
}

/// Downloads and parses one feed, unless it hasn't changed since the last time.
pub async fn fetch_feed(client: &Client, feed: &Feed, versions: &FeedVersions) -> Fetched {
    fetch(net::get(client, &feed.url)?, feed, versions).await
}

async fn fetch(mut request: RequestBuilder, feed: &Feed, versions: &FeedVersions) -> Fetched {
    let known = versions.lock().unwrap().get(&feed.url).cloned();
    if let Some(known) = known {
        if let Some(etag) = known.etag {
            request = request.header(IF_NONE_MATCH, etag);
        }
        if let Some(date) = known.last_modified {
            request = request.header(IF_MODIFIED_SINCE, date);
        }
    }

    let response = request.send().await.context("request failed")?;
    if response.status() == StatusCode::NOT_MODIFIED {
        return Ok(None);
    }
    // A 404 or 500 is an error too, not an HTML error page to parse as a feed
    let response = response.error_for_status().context("server returned an error")?;
    let version = Version::of(response.headers());
    // Raw bytes: feed-rs reads the encoding from the XML itself
    let body = net::read_limited(response, MAX_FEED)
        .await
        .context("reading the response failed")?;
    let articles = parse_feed(&body, &feed.name)?;

    // Only now that it read fine: a broken answer is never taken as the current version
    let mut versions = versions.lock().unwrap();
    match version {
        Some(version) => versions.insert(feed.url.clone(), version),
        None => versions.remove(&feed.url),
    };
    Ok(Some(articles))
}

/// Turns a feed's XML (RSS, Atom or JSON Feed) into articles from `source`.
pub fn parse_feed(xml: &[u8], source: &str) -> anyhow::Result<Vec<Article>> {
    let parsed = parser::parse(xml).context("parse failed")?;

    // Thumbnails feed-rs missed (see thumbnails.rs). Only used when the item count
    // matches, so each thumbnail is certain to belong to the right entry.
    let thumbnails = thumbnails::media_thumbnails(xml);
    let thumbnails_match = thumbnails.len() == parsed.entries.len();

    Ok(parsed
        .entries
        .into_iter()
        .enumerate()
        .map(|(i, e)| {
            let mut article = Article::from_entry(e, source);
            if article.image.is_none() && thumbnails_match {
                article.image = thumbnails[i].clone().filter(|url| models::is_web_url(url));
            }
            article
        })
        .collect())
}

/// Fetches all feeds at the same time. Returns each feed's name with its result,
/// so the caller can tell which feeds failed.
pub async fn fetch_all(client: &Client, feeds: &[Feed], versions: &FeedVersions) -> Vec<(String, Fetched)> {
    let mut handles = Vec::new();
    for feed in feeds {
        let (client, feed, versions) = (client.clone(), feed.clone(), versions.clone());
        handles.push(tokio::spawn(async move { fetch_feed(&client, &feed, &versions).await }));
    }

    let mut results = Vec::new();
    for (feed, handle) in feeds.iter().zip(handles) {
        let result = handle
            .await
            .unwrap_or_else(|e| Err(anyhow!("task panicked: {e}")));
        results.push((feed.name.clone(), result));
    }
    results
}

// Each test feed is a small, made-up copy of a real feed's shape: the places where
// the feeds we follow put their links, dates and images.
#[cfg(test)]
mod tests {
    use super::*;

    /// RSS like BBC's: images only as <media:thumbnail>, which feed-rs drops on its own
    const BBC_LIKE: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/">
  <channel>
    <title>Test</title><link>https://example.com</link><description>Test</description>
    <item>
      <title><![CDATA[Rivals &amp; allies meet]]></title>
      <link>https://example.com/1</link>
      <guid isPermaLink="false">id-1</guid>
      <pubDate>Sun, 29 Nov 2026 12:51:56 GMT</pubDate>
      <media:thumbnail width="240" height="134" url="https://img.example.com/1.jpg"/>
    </item>
    <item>
      <title>No image</title>
      <link>https://example.com/2</link>
      <guid>id-2</guid>
      <pubDate>Sun, 29 Nov 2026 11:00:00 GMT</pubDate>
    </item>
    <item>
      <description>An item without a title is valid RSS</description>
      <link>https://example.com/3</link>
      <guid>id-3</guid>
    </item>
    <item>
      <title>Odd thumbnail</title>
      <link>https://example.com/4</link>
      <guid>id-4</guid>
      <media:thumbnail url="javascript:alert(1)"/>
    </item>
  </channel>
</rss>"#;

    /// Atom like VRT NWS: the entry's own XML is the first link, the web page the second
    const VRT_LIKE: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <title>Test</title><id>urn:test</id><updated>2026-11-29T12:00:00Z</updated>
  <entry>
    <id>urn:entry:1</id>
    <title>Only an updated date</title>
    <updated>2026-11-29T11:00:00Z</updated>
    <link href="https://example.com/1.rss.xml" rel="self" type="application/atom+xml"/>
    <link href="https://example.com/p/1" rel="alternate" type="text/html"/>
    <link href="https://img.example.com/1.jpg" rel="enclosure" type="image/jpeg"/>
  </entry>
</feed>"#;

    /// RSS like Engadget (image <enclosure>) and Ars Technica (<media:content>), plus a podcast
    const ENCLOSURES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/">
  <channel>
    <title>Test</title><link>https://example.com</link><description>Test</description>
    <item>
      <title>Enclosure</title><link>https://example.com/e</link><guid>e</guid>
      <enclosure url="https://img.example.com/e.jpg" type="image/jpg" length="1"/>
    </item>
    <item>
      <title>Media content</title><link>https://example.com/m</link><guid>m</guid>
      <media:content url="https://img.example.com/m.jpeg" type="image/jpeg" medium="image"/>
    </item>
    <item>
      <title>Podcast</title><link>https://example.com/p</link><guid>p</guid>
      <enclosure url="https://example.com/p.mp3" type="audio/mpeg" length="1"/>
    </item>
  </channel>
</rss>"#;

    fn parse(xml: &str) -> Vec<Article> {
        parse_feed(xml.as_bytes(), "Test").expect("test feed parses")
    }

    const RSS: &str = r#"<?xml version="1.0"?><rss version="2.0"><channel><title>T</title>
        <item><title>One</title><link>https://example.com/1</link><guid>1</guid></item></channel></rss>"#;

    /// Fetches like `fetch_feed`, but from 127.0.0.1 (past net::get's address check)
    async fn fetch_local(url: &str, versions: &FeedVersions) -> Fetched {
        let feed = Feed { name: "Test".into(), url: url.into() };
        fetch(net::client().unwrap().get(url), &feed, versions).await
    }

    #[tokio::test]
    async fn an_unchanged_feed_is_not_downloaded_again() {
        use crate::net::testing::{response, serve};
        let versions = FeedVersions::default();
        let (url, server) = serve(vec![
            response("ETag: \"v1\"\r\nLast-Modified: Sat, 28 Nov 2026 12:00:00 GMT\r\n", RSS.as_bytes()),
            b"HTTP/1.1 304 Not Modified\r\nConnection: close\r\n\r\n".to_vec(),
        ])
        .await;

        let first = fetch_local(&url, &versions).await.unwrap();
        assert_eq!(first.unwrap().len(), 1);
        assert!(fetch_local(&url, &versions).await.unwrap().is_none(), "not modified: nothing to add");

        let heads = server.await.unwrap();
        assert!(!heads[0].contains("if-none-match"), "nothing known the first time");
        assert!(heads[1].contains("if-none-match: \"v1\""), "{}", heads[1]);
        assert!(heads[1].contains("if-modified-since: sat, 28 nov 2026 12:00:00 gmt"), "{}", heads[1]);
    }

    #[tokio::test]
    async fn a_broken_answer_is_not_remembered_as_the_feeds_version() {
        use crate::net::testing::{response, serve};
        let versions = FeedVersions::default();
        let (url, server) = serve(vec![
            response("ETag: \"v1\"\r\n", RSS.as_bytes()),
            response("ETag: \"v2\"\r\n", b"<html>Something went wrong</html>"),
            response("ETag: \"v3\"\r\n", RSS.as_bytes()),
        ])
        .await;

        fetch_local(&url, &versions).await.unwrap();
        assert!(fetch_local(&url, &versions).await.is_err());
        fetch_local(&url, &versions).await.unwrap();

        let heads = server.await.unwrap();
        assert!(heads[2].contains("if-none-match: \"v1\""), "still the last good one: {}", heads[2]);
    }

    #[tokio::test]
    async fn a_feed_without_versions_is_fetched_whole_each_time() {
        use crate::net::testing::{response, serve};
        let versions = FeedVersions::default();
        let (url, server) = serve(vec![response("", RSS.as_bytes()), response("", RSS.as_bytes())]).await;
        assert!(fetch_local(&url, &versions).await.unwrap().is_some());
        assert!(fetch_local(&url, &versions).await.unwrap().is_some());
        assert!(!server.await.unwrap()[1].contains("if-"), "nothing to ask with");
    }

    #[test]
    fn rss_items_become_articles() {
        let articles = parse(BBC_LIKE);
        assert_eq!(articles.len(), 4);
        let first = &articles[0];
        assert_eq!(first.id, "id-1");
        assert_eq!(first.title, "Rivals &amp; allies meet", "entities are decoded by the frontend");
        assert_eq!(first.link, "https://example.com/1");
        assert_eq!(first.source, "Test");
        assert_eq!(first.published.unwrap().to_rfc3339(), "2026-11-29T12:51:56+00:00");
    }

    #[test]
    fn thumbnail_only_items_get_their_image() {
        let articles = parse(BBC_LIKE);
        assert_eq!(articles[0].image.as_deref(), Some("https://img.example.com/1.jpg"));
        assert_eq!(articles[1].image, None, "an item without an image gets none of its neighbour's");
    }

    #[test]
    fn an_untitled_item_does_not_break_the_feed() {
        assert_eq!(parse(BBC_LIKE)[2].title, "Untitled");
    }

    #[test]
    fn only_web_urls_are_used_as_images() {
        assert_eq!(parse(BBC_LIKE)[3].image, None);
    }

    #[test]
    fn atom_uses_the_web_page_link_not_the_entry_xml() {
        assert_eq!(parse(VRT_LIKE)[0].link, "https://example.com/p/1");
    }

    #[test]
    fn atom_without_published_falls_back_to_updated() {
        let published = parse(VRT_LIKE)[0].published.unwrap();
        assert_eq!(published.to_rfc3339(), "2026-11-29T11:00:00+00:00");
    }

    #[test]
    fn image_enclosure_links_are_images() {
        assert_eq!(parse(VRT_LIKE)[0].image.as_deref(), Some("https://img.example.com/1.jpg"));
    }

    #[test]
    fn rss_enclosures_and_media_content_are_images_but_audio_is_not() {
        let articles = parse(ENCLOSURES);
        assert_eq!(articles[0].image.as_deref(), Some("https://img.example.com/e.jpg"));
        assert_eq!(articles[1].image.as_deref(), Some("https://img.example.com/m.jpeg"));
        assert_eq!(articles[2].image, None);
    }

    #[test]
    fn something_that_is_not_a_feed_is_an_error() {
        let err = parse_feed(b"<html><body>404 Not Found</body></html>", "Test").unwrap_err();
        assert!(format!("{err:#}").starts_with("parse failed"));
    }
}
