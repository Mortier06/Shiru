use quick_xml::events::Event;
use quick_xml::{Reader, XmlVersion};

/// Works around a feed-rs limitation: it drops a <media:thumbnail> unless the same item
/// also has <media:content>. BBC only sends the thumbnail, so feed-rs finds no image.
///
/// This reads the first thumbnail of every <item> (RSS) or <entry> (Atom) straight from
/// the XML, in feed order, so result[i] belongs to the i-th entry feed-rs returns.
pub fn media_thumbnails(xml: &[u8]) -> Vec<Option<String>> {
    let mut reader = Reader::from_reader(xml);
    let mut buf = Vec::new();
    let mut items: Vec<Option<String>> = Vec::new();
    let mut in_item = false;

    loop {
        match reader.read_event_into(&mut buf) {
            Ok(Event::Start(e)) if is_item(e.local_name().as_ref()) => {
                items.push(None);
                in_item = true;
            }
            Ok(Event::End(e)) if is_item(e.local_name().as_ref()) => in_item = false,
            // "media:" is the prefix every feed uses for Media RSS
            Ok(Event::Start(e) | Event::Empty(e)) if in_item && e.name().as_ref() == "media:thumbnail" => {
                if let Some(slot @ None) = items.last_mut() {
                    *slot = e
                        .try_get_attribute("url")
                        .ok()
                        .flatten()
                        .and_then(|a| a.normalized_value(XmlVersion::Implicit1_0).ok())
                        .map(|url| url.into_owned());
                }
            }
            Ok(Event::Eof) | Err(_) => break,
            _ => {}
        }
        buf.clear();
    }
    items
}

fn is_item(name: &str) -> bool {
    name == "item" || name == "entry"
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn first_thumbnail_of_each_item_in_feed_order() {
        let xml = br#"<rss xmlns:media="http://search.yahoo.com/mrss/"><channel>
            <item><media:thumbnail url="https://a/1.jpg"/><media:thumbnail url="https://a/1b.jpg"/></item>
            <item><title>none</title></item>
            <item><media:thumbnail url="https://a/3.jpg?w=240&amp;h=134"></media:thumbnail></item>
        </channel></rss>"#;
        assert_eq!(
            media_thumbnails(xml),
            [
                Some("https://a/1.jpg".to_string()),
                None,
                Some("https://a/3.jpg?w=240&h=134".to_string()),
            ]
        );
    }

    #[test]
    fn atom_entries_count_too_and_the_channel_image_does_not() {
        let xml = br#"<feed xmlns:media="http://search.yahoo.com/mrss/">
            <media:thumbnail url="https://a/logo.png"/>
            <entry><media:thumbnail url="https://a/e.jpg"/></entry>
        </feed>"#;
        assert_eq!(media_thumbnails(xml), [Some("https://a/e.jpg".to_string())]);
    }
}
