//! Reader view: an article's web page reduced to its text, like Firefox's Reader View.
//!
//! The page is fetched once, the article is picked out of it (dom_smoothie, a port of
//! Mozilla's Readability), and the result is cleaned down to plain formatting tags
//! (ammonia) before the app shows it: no scripts, styles, classes, ids or event handlers
//! can come through, whatever the page contains.

use std::collections::HashSet;

use ammonia::{Builder, Url, UrlRelative};
use anyhow::{Context, bail};
use dom_smoothie::{Config, Readability};
use reqwest::header::{ACCEPT, ACCEPT_LANGUAGE, CONTENT_TYPE, USER_AGENT};
use reqwest::{Client, RequestBuilder};
use serde::Serialize;
use tokio::sync::Semaphore;

use crate::net;

/// Bigger pages are refused (news pages are 100 KB to 2 MB)
const MAX_PAGE: usize = 8 * 1024 * 1024;
/// Less text than this is a teaser, a paywall or a video page, not an article. Short
/// news items (VRT's are often 60 words) are above it.
const MIN_WORDS: usize = 50;
/// How many pages are fetched and parsed at the same time, at most
static SLOTS: Semaphore = Semaphore::const_new(3);
/// Reading speed for the "5 min read" estimate
const WORDS_PER_MINUTE: usize = 220;

/// Some news sites turn away clients that don't look like a browser, so the page is
/// asked for the way Firefox would. Only used here, for the article the user opened.
const BROWSER: &str = "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0";

/// The request details Firefox sends for a page, in Belgium (compression and cookies
/// are added by the client, see net.rs)
fn as_browser(request: RequestBuilder) -> RequestBuilder {
    request
        .header(USER_AGENT, BROWSER)
        .header(ACCEPT, "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        .header(ACCEPT_LANGUAGE, "nl-BE,nl;q=0.9,en-US;q=0.8,en;q=0.7")
}

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct Readable {
    /// Safe HTML: paragraphs, headings, lists, quotes, links, images, tables
    pub html: String,
    pub byline: Option<String>,
    /// Estimated reading time
    pub minutes: usize,
}

/// Fetches `url` and extracts its article
pub async fn fetch(client: &Client, url: &str) -> anyhow::Result<Readable> {
    // A few at a time: each can hold a page of up to 8 MB while it's parsed
    let _slot = SLOTS.acquire().await?;
    let response = as_browser(net::get(client, url)?)
        .send()
        .await?
        .error_for_status()?;

    let content_type = response
        .headers()
        .get(CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("text/html")
        .to_ascii_lowercase();
    if !content_type.contains("html") {
        bail!("not a web page ({content_type})");
    }
    // After redirects: relative links and images resolve against where the page really is
    let final_url = response.url().to_string();

    let page = net::read_limited(response, MAX_PAGE).await.context("reading the page")?;

    // Parsing a large page takes a moment of CPU: keep it off the threads serving requests
    tokio::task::spawn_blocking(move || extract(&decode(&page, &content_type), &final_url)).await?
}

/// Picks the article out of a page and cleans it. `url` is the page's address.
pub fn extract(page: &str, url: &str) -> anyhow::Result<Readable> {
    let base = Url::parse(url).context("not a valid page address")?;
    let config = Config {
        max_elements_to_parse: 30_000, // a limit on CPU time and memory for odd pages
        ..Default::default()
    };
    let article = Readability::new(page, Some(url), Some(config))
        .and_then(|mut r| r.parse())
        .map_err(|e| anyhow::anyhow!("no article found on the page ({e})"))?;

    let words = article.text_content.split_whitespace().count();
    if words < MIN_WORDS {
        bail!("only {words} words of text on the page (paywall, video or teaser)");
    }

    // Some sites (VRT, often the BBC) load their photos with JavaScript, so the text
    // comes without any. Their pages still name a lead image for sharing: put it on top.
    let lead = article
        .image
        .as_deref()
        .and_then(|image| base.join(image).ok())
        .filter(|image| matches!(image.scheme(), "http" | "https"))
        .filter(|_| !article.content.contains("<img"))
        .map(|image| format!(r#"<figure><img src="{}" alt=""></figure>"#, attribute(image.as_str())))
        .unwrap_or_default();

    Ok(Readable {
        html: tidy(&sanitize(&format!("{lead}{}", article.content), base)),
        byline: article
            .byline
            .map(|b| b.split_whitespace().collect::<Vec<_>>().join(" "))
            .filter(|b| !b.is_empty() && b.len() <= 120),
        minutes: words.div_ceil(WORDS_PER_MINUTE).max(1),
    })
}

/// Only formatting tags survive, with links and images as absolute http(s) URLs.
/// Links open in a new tab; images load lazily and don't tell the site where from.
fn sanitize(html: &str, base: Url) -> String {
    Builder::default()
        // Layout-only and interactive tags go, their text stays
        .rm_tags([
            "div", "span", "header", "footer", "nav", "aside", "article", "center", "details",
            "summary",
        ])
        .url_schemes(HashSet::from(["http", "https", "mailto"]))
        .url_relative(UrlRelative::RewriteWithBase(base))
        .set_tag_attribute_value("a", "target", "_blank")
        .set_tag_attribute_value("img", "loading", "lazy")
        .set_tag_attribute_value("img", "referrerpolicy", "no-referrer")
        .clean(html)
        .to_string()
}

/// The page as text, in the character set it declares: in the Content-Type header, else
/// in a <meta> near the top, else UTF-8 (a byte-order mark wins over all of them)
fn decode(page: &[u8], content_type: &str) -> String {
    let head = String::from_utf8_lossy(&page[..page.len().min(2048)]).to_ascii_lowercase();
    let label = charset(content_type).or_else(|| charset(&head));
    let encoding = label
        .and_then(|label| encoding_rs::Encoding::for_label(label.as_bytes()))
        .unwrap_or(encoding_rs::UTF_8);
    encoding.decode(page).0.into_owned()
}

/// The value after the first `charset=` in `text`, e.g. "windows-1252"
fn charset(text: &str) -> Option<String> {
    let rest = &text[text.find("charset=")? + "charset=".len()..];
    let label: String = rest
        .trim_start_matches(['"', '\''])
        .chars()
        .take_while(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | ':' | '.'))
        .collect();
    (!label.is_empty()).then_some(label)
}

/// Labels of page widgets that come through as text, each as its own paragraph:
/// VRT's audio player ("Artikel luisteren | 4min", "Meer info")
const WIDGET_LABELS: [&str; 4] = ["Artikel luisteren", "Meer info", "Listen to this article", "|"];

/// Drops empty paragraphs and those that are only a widget's label. Works on the
/// cleaned HTML, where a paragraph is always exactly `<p>…</p>`.
fn tidy(html: &str) -> String {
    let mut out = String::with_capacity(html.len());
    let mut rest = html;
    while let Some(start) = rest.find("<p>") {
        out.push_str(&rest[..start]);
        let inside = &rest[start + 3..];
        match inside.find("</p>") {
            Some(end) if is_clutter(&inside[..end]) => rest = &inside[end + 4..],
            _ => {
                out.push_str("<p>");
                rest = inside;
            }
        }
    }
    out.push_str(rest);
    out
}

/// A paragraph's inner HTML that is nothing, or only a widget label or a duration ("8min")
fn is_clutter(inner: &str) -> bool {
    let text = inner.replace("<br>", "").replace("&nbsp;", " ");
    if text.contains('<') {
        return false; // has links, images or formatting: real content
    }
    let text = text.trim();
    let duration = text
        .strip_suffix("min")
        .is_some_and(|n| !n.trim().is_empty() && n.trim().chars().all(|c| c.is_ascii_digit()));
    text.is_empty() || duration || WIDGET_LABELS.contains(&text)
}

/// Text made safe to put inside an HTML attribute's quotes
fn attribute(text: &str) -> String {
    text.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;").replace('>', "&gt;")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn page(body: &str) -> String {
        let paragraph = "The council met on Tuesday to discuss the new bridge, which has been \
            planned for more than a decade and will connect the two halves of the old town. ";
        format!(
            "<!doctype html><html><head><title>Bridge approved | The Paper</title>
             <script>alert('page script')</script><style>p {{ color: red }}</style></head>
             <body><nav><a href='/'>Home</a> <a href='/news'>News</a></nav>
             <article><h1>Bridge approved</h1><p class='byline'>By Anna Peeters</p>
             {body}
             <p>{p}</p><p>{p}</p><p>{p}</p><p>{p}</p><p>{p}</p></article>
             <footer>Cookie settings · Privacy · Subscribe</footer></body></html>",
            p = paragraph
        )
    }

    #[test]
    fn keeps_the_article_text_and_drops_the_rest_of_the_page() {
        let readable = extract(
            &page("<p>Work starts in spring.</p>"),
            "https://paper.example/news/bridge",
        )
        .unwrap();
        assert!(readable.html.contains("Work starts in spring."));
        assert!(readable.html.contains("halves of the old town"));
        for gone in [
            "Cookie settings",
            "page script",
            "color: red",
            "<script",
            "<style",
            "class=",
        ] {
            assert!(
                !readable.html.contains(gone),
                "{gone:?} should be gone: {}",
                readable.html
            );
        }
        assert_eq!(readable.minutes, 1);
    }

    #[test]
    fn nothing_that_runs_survives() {
        let readable = extract(
            &page(
                r#"<p onclick="steal()">Tap <a href="javascript:steal()">here</a>
                   <img src="x.jpg" onerror="steal()"> <iframe src="https://evil.example"></iframe>
                   <a href="data:text/html,<script>steal()</script>">data</a></p>"#,
            ),
            "https://paper.example/news/bridge",
        )
        .unwrap();
        for gone in ["onclick", "onerror", "javascript:", "<iframe", "data:"] {
            assert!(
                !readable.html.contains(gone),
                "{gone:?} should be gone: {}",
                readable.html
            );
        }
    }

    #[test]
    fn links_and_images_become_absolute_and_open_safely() {
        let readable = extract(
            &page(r#"<p>See <a href="/maps/bridge">the map</a>.</p><figure><img src="img/bridge.jpg" alt="The bridge"></figure>"#),
            "https://paper.example/news/bridge",
        )
        .unwrap();
        assert!(
            readable
                .html
                .contains(r#"href="https://paper.example/maps/bridge""#),
            "{}",
            readable.html
        );
        assert!(readable.html.contains(r#"target="_blank""#));
        assert!(readable.html.contains(r#"rel="noopener noreferrer""#));
        assert!(
            readable
                .html
                .contains(r#"src="https://paper.example/news/img/bridge.jpg""#),
            "{}",
            readable.html
        );
        assert!(readable.html.contains(r#"loading="lazy""#));
        assert!(readable.html.contains(r#"referrerpolicy="no-referrer""#));
    }

    #[test]
    fn the_shared_image_leads_when_the_text_has_no_images() {
        let with_meta = page("<p>Work starts in spring.</p>").replace(
            "<title>",
            r#"<meta property="og:image" content="https://img.paper.example/bridge.jpg?w=1200&amp;q=80"><title>"#,
        );
        let readable = extract(&with_meta, "https://paper.example/news/bridge").unwrap();
        assert!(
            readable.html.starts_with(r#"<figure><img src="https://img.paper.example/bridge.jpg?w=1200&amp;q=80""#),
            "{}",
            readable.html
        );

        // The text has its own images: no extra one
        let with_both = with_meta.replace("<p>Work starts", r#"<p><img src="/a.jpg" alt="A">Work starts"#);
        let readable = extract(&with_both, "https://paper.example/news/bridge").unwrap();
        assert_eq!(readable.html.matches("<img").count(), 1, "{}", readable.html);
    }

    #[test]
    fn empty_paragraphs_and_player_labels_are_dropped() {
        assert_eq!(
            tidy("<p>Caption</p><p>Artikel luisteren</p><p>8min</p><p></p><p>Meer info</p><p> <br> </p><p>Text</p>"),
            "<p>Caption</p><p>Text</p>"
        );
        // Real sentences, and paragraphs with links, stay
        let kept = r#"<p>It took 8 min.</p><p>Meer info over de brug</p><p><a href="https://x.example/">|</a></p>"#;
        assert_eq!(tidy(kept), kept);
    }

    #[tokio::test]
    async fn pages_are_asked_for_like_firefox_does() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", listener.local_addr().unwrap());
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut head = vec![0; 4096];
            let n = socket.read(&mut head).await.unwrap();
            socket.write_all(b"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n").await.unwrap();
            String::from_utf8_lossy(&head[..n]).to_lowercase()
        });
        // Straight to 127.0.0.1, past net::get's address check, which would refuse it
        as_browser(net::client().unwrap().get(&url)).send().await.unwrap();

        let head = server.await.unwrap();
        assert!(head.contains("user-agent: mozilla/5.0"), "{head}");
        assert!(head.contains("accept: text/html,application/xhtml+xml"), "{head}");
        assert!(head.contains("accept-language: nl-be"), "{head}");
        assert!(head.contains("accept-encoding:"), "{head}");
    }

    #[test]
    fn pages_are_read_in_the_character_set_they_declare() {
        // "Café" in windows-1252: é is the single byte 0xE9, which isn't valid UTF-8
        let latin = b"<html><head><meta charset=\"windows-1252\"></head><body><p>Caf\xe9</p></body></html>";
        assert!(decode(latin, "text/html").contains("Café"));
        assert!(decode(b"<p>Caf\xe9</p>", "text/html; charset=iso-8859-1").contains("Café"));
        let declared = r#"<meta http-equiv="Content-Type" content="text/html; charset=utf-8"><p>Café</p>"#;
        assert!(decode(declared.as_bytes(), "text/html").contains("Café"));
        assert!(decode("<p>Café</p>".as_bytes(), "text/html").contains("Café"), "UTF-8 when nothing is declared");
        assert!(decode(b"<p>Caf\xe9</p>", "text/html; charset=nonsense").contains("Caf\u{fffd}"), "unknown: UTF-8");
    }

    #[test]
    fn a_page_with_hardly_any_text_is_not_an_article() {
        let teaser = "<html><body><h1>Watch: the bridge</h1><video src='v.mp4'></video><p>Subscribe to watch.</p></body></html>";
        let error = extract(teaser, "https://paper.example/video").unwrap_err();
        assert!(error.to_string().contains("words"), "{error}");
    }
}
