use std::io::Cursor;

use axum::body::Bytes;
use axum::extract::{Query, State};
use axum::http::{StatusCode, header};
use axum::response::IntoResponse;
use axum::{Router, routing::get};
use image::codecs::jpeg::JpegEncoder;
use image::{ImageReader, Limits};
use reqwest::Client;
use serde::Deserialize;
use tokio::sync::Semaphore;

use crate::net;
use crate::state::AppState;

/// How many images are decoded at the same time, at most
static DECODING: Semaphore = Semaphore::const_new(3);

/// Longest side of a thumbnail, in pixels: sharp in the app's frames on a 3x iPhone screen.
const SIZE: u32 = 400;

pub fn router() -> Router<AppState> {
    Router::new().route("/thumb", get(thumb))
}

#[derive(Deserialize)]
struct Params {
    url: String,
}

/// GET /thumb?url=…: an article's image shrunk to a small JPEG (feeds link originals of
/// up to 300 KB), made once and then kept in memory until the article leaves the feeds.
/// Only images of stored articles are served, so this can't fetch anything else.
async fn thumb(
    State(state): State<AppState>,
    Query(Params { url }): Query<Params>,
) -> Result<impl IntoResponse, StatusCode> {
    let db = state.db.clone();
    let lookup = url.clone();
    let known = tokio::task::spawn_blocking(move || db.has_image(&lookup))
        .await
        .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?
        .map_err(|e| {
            tracing::error!("thumbnail lookup: {e:#}");
            StatusCode::INTERNAL_SERVER_ERROR
        })?;
    if !known {
        return Err(StatusCode::NOT_FOUND);
    }

    let cached = state.thumbs.lock().unwrap().get(&url).cloned();
    let jpeg = match cached {
        Some(jpeg) => jpeg,
        None => {
            let jpeg = make_thumbnail(&state.client, &url).await.map_err(|e| {
                tracing::warn!("thumbnail for {url}: {e:#}");
                StatusCode::BAD_GATEWAY
            })?;
            state.thumbs.lock().unwrap().insert(url, jpeg.clone());
            jpeg
        }
    };

    Ok((
        [
            (header::CONTENT_TYPE, "image/jpeg"),
            // The URL names the original image, so the result never changes
            (header::CACHE_CONTROL, "public, max-age=604800, immutable"),
        ],
        jpeg,
    ))
}

async fn make_thumbnail(client: &Client, url: &str) -> anyhow::Result<Bytes> {
    let response = net::get(client, url)?.send().await?.error_for_status()?;
    // Stops reading at 15 MB, so a huge "image" can't fill the container's memory
    let original = net::read_limited(response, 15 * 1024 * 1024).await?;

    // Decoding and resizing is CPU work: keep it off the threads that serve requests.
    // A few at a time: a large photo takes up to 100 MB while it's decoded, and the
    // container has 256 MB (a desktop window asks for 30 thumbnails at once).
    let _slot = DECODING.acquire().await?;
    tokio::task::spawn_blocking(move || shrink(&original)).await?
}

/// Any JPEG, PNG, WebP or GIF to a JPEG of at most SIZE × SIZE pixels, same proportions.
fn shrink(original: &[u8]) -> anyhow::Result<Bytes> {
    let mut reader = ImageReader::new(Cursor::new(original)).with_guessed_format()?;
    let mut limits = Limits::default();
    limits.max_alloc = Some(100 * 1024 * 1024); // the container has 256 MB
    reader.limits(limits);

    let small = reader.decode()?.thumbnail(SIZE, SIZE).into_rgb8();
    let mut jpeg = Vec::new();
    JpegEncoder::new_with_quality(&mut jpeg, 75).encode_image(&small)?;
    Ok(Bytes::from(jpeg))
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{ImageFormat, RgbImage};

    fn png(width: u32, height: u32) -> Vec<u8> {
        let mut out = Cursor::new(Vec::new());
        RgbImage::from_pixel(width, height, image::Rgb([200, 30, 30]))
            .write_to(&mut out, ImageFormat::Png)
            .unwrap();
        out.into_inner()
    }

    #[test]
    fn a_large_image_becomes_a_small_jpeg_with_the_same_proportions() {
        let jpeg = shrink(&png(1200, 800)).unwrap();
        assert_eq!(image::guess_format(&jpeg).unwrap(), ImageFormat::Jpeg);
        let small = image::load_from_memory(&jpeg).unwrap();
        assert_eq!((small.width(), small.height()), (400, 267));
    }

    #[test]
    fn a_small_image_is_not_enlarged_beyond_size() {
        let small = image::load_from_memory(&shrink(&png(240, 134)).unwrap()).unwrap();
        assert!(small.width() <= SIZE && small.height() <= SIZE);
    }

    #[test]
    fn something_that_is_not_an_image_is_an_error() {
        assert!(shrink(b"<html>not an image</html>").is_err());
    }
}
