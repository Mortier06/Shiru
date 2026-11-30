use crate::models::Feed;
use serde::Deserialize;

#[derive(Debug, Deserialize)]
struct Config {
    feeds: Vec<Feed>,
}

pub fn load_feeds(path: &str) -> Vec<Feed> {
    let text = std::fs::read_to_string(path).expect("Couldn't read file.");
    let config: Config = toml::from_str(&text).unwrap();
    config.feeds
}
