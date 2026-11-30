use chrono::{DateTime, Utc};
use feed_rs::model::Entry;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Deserialize)]
pub struct Feed {
    pub name: String,
    pub url: String,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Article {
    pub id: String,
    pub title: String,
    pub link: String,
    pub published: Option<DateTime<Utc>>,
    pub summary: Option<String>,
    /// Thumbnail URL, when the feed provides one
    pub image: Option<String>,
    pub source: String,
    /// Kept in the Saved tab, and never deleted by the clean-up. Not from the feed.
    #[serde(default)]
    pub saved: bool,
    /// Opened (or marked read) on any device. Not from the feed.
    #[serde(default)]
    pub read: bool,
}

impl Article {
    pub fn from_entry(e: Entry, source: &str) -> Self {
        // Atom entries can have several links; "alternate" (or no rel, as in RSS) is the web page.
        // Others like "self" point to the entry's XML, which a browser downloads instead of showing.
        let link = e
            .links
            .iter()
            .find(|l| matches!(l.rel.as_deref(), None | Some("alternate")))
            .or(e.links.first())
            .map(|l| l.href.clone())
            .unwrap_or_default();
        let image = image_url(&e);
        let content = e.content.as_ref().and_then(|c| c.body.as_deref()).unwrap_or_default();
        let summary = e.summary.as_ref().map(|s| s.content.as_str()).map(|summary| {
            let summary = apod_explanation(summary, content).unwrap_or(summary);
            strip_tags(summary)
        });

        Article {
            id: e.id,
            // Entries without a title are valid RSS; don't let one break the whole feed
            title: e.title.map(|t| t.content).unwrap_or_else(|| "Untitled".to_string()),
            link,
            // Some Atom feeds only give an "updated" date
            published: e.published.or(e.updated),
            summary: summary.filter(|s| !s.is_empty()),
            image,
            source: source.to_string(),
            saved: false,
            read: false,
        }
    }
}

/// Feeds put images in different places. In order of preference:
/// 1. a Media RSS thumbnail (BBC, Ars Technica, Engadget): small, made for this
/// 2. a Media RSS image, or an RSS <enclosure> (feed-rs stores both as media content)
/// 3. an Atom link with rel="enclosure" and an image type (VRT NWS)
fn image_url(e: &Entry) -> Option<String> {
    let thumbnail = e
        .media
        .iter()
        .flat_map(|m| &m.thumbnails)
        .map(|t| t.image.uri.clone())
        .next();

    let media_image = || {
        e.media
            .iter()
            .flat_map(|m| &m.content)
            .filter(|c| c.content_type.as_ref().is_some_and(|t| t.to_string().starts_with("image/")))
            .find_map(|c| c.url.as_ref().map(|u| u.to_string()))
    };

    let enclosure_link = || {
        e.links
            .iter()
            .find(|l| {
                l.rel.as_deref() == Some("enclosure")
                    && l.media_type.as_deref().is_some_and(|t| t.starts_with("image/"))
            })
            .map(|l| l.href.clone())
    };

    thumbnail
        .or_else(media_image)
        .or_else(enclosure_link)
        .filter(|url| is_web_url(url))
}

/// NASA's feed gives Astronomy Picture of the Day posts the page's navigation as their
/// summary ("APOD Science APOD APOD: 2026 November 29 –… Today's APOD Archive …").
/// The picture's explanation is in the full content, after "Explanation:".
fn apod_explanation<'a>(summary: &str, content: &'a str) -> Option<&'a str> {
    if !summary.contains("Astronomy Picture of the Day") {
        return None;
    }
    let start = content.find("Explanation:")? + "Explanation:".len();
    let rest = &content[start..];
    let paragraph = &rest[..rest.find("</p>").unwrap_or(rest.len())];
    // "Explanation:" sits in <strong>…</strong>; the closing tag is stripped later
    Some(paragraph)
}

/// Summaries are plain text: tags removed, whitespace collapsed. Entities such as &amp;
/// stay; the app decodes them. Plain text also keeps tags and links out of search.
fn strip_tags(html: &str) -> String {
    let mut text = String::with_capacity(html.len());
    let mut in_tag = false;
    for c in html.chars() {
        match c {
            '<' => in_tag = true,
            // A tag ends a word: "<p>One</p><p>Two</p>" is "One Two"
            '>' if in_tag => {
                in_tag = false;
                text.push(' ');
            }
            _ if !in_tag => text.push(c),
            _ => {}
        }
    }
    text.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Words and sources hidden from the lists, the same on every device
#[derive(Clone, Debug, Default, Deserialize, PartialEq, Serialize)]
pub struct Mutes {
    /// Titles with one of these (a word, or several in a row) are hidden from Latest and
    /// from the source pages
    #[serde(default)]
    pub words: Vec<String>,
    /// These sources are hidden from Latest (their own page still shows them)
    #[serde(default)]
    pub sources: Vec<String>,
}

/// Only http(s) addresses are used as images, never `javascript:`, `data:` or a file path.
pub fn is_web_url(url: &str) -> bool {
    url.starts_with("https://") || url.starts_with("http://")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tags_are_removed_and_whitespace_collapsed() {
        assert_eq!(
            strip_tags("<p>Rivals &amp; <a href=\"https://x\">allies</a></p>\n\t<p>meet</p>"),
            "Rivals &amp; allies meet"
        );
        assert_eq!(strip_tags("No tags at all"), "No tags at all");
        assert_eq!(strip_tags("<img src=\"x.jpg\"/>"), "");
    }

    #[test]
    fn apod_posts_use_the_explanation_instead_of_the_page_navigation() {
        let summary = "APOD Science APOD APOD: 2026 November 29 –… Today’s APOD Archive Astronomy Picture of the Day Discover the cosmos!";
        let content = "<h1>Barnard 68</h1><p class=\"x\">\n\t<strong>Explanation:</strong> Where did all the <a href=\"/s\">stars</a> go?</p><p>Tomorrow’s Picture</p>";
        let explanation = apod_explanation(summary, content).unwrap();
        assert_eq!(strip_tags(explanation), "Where did all the stars go?");
    }

    #[test]
    fn other_summaries_are_left_alone() {
        let content = "<p><strong>Explanation:</strong> not used</p>";
        assert_eq!(apod_explanation("NASA astronaut Andre Douglas visits the VAB.", content), None);
        assert_eq!(apod_explanation("Astronomy Picture of the Day", "<p>no explanation here</p>"), None);
    }
}
