//! The thumbnails /thumb made, kept on disk (next to the database) so a restart or a
//! deploy doesn't have every image fetched and shrunk again.
//!
//! `<dir>/<hash of the image URL>.jpg`, about 20 KB each. A thumbnail goes when its
//! article has left the database, or after `MAX_AGE` (made again if it's asked for).

use std::collections::{HashMap, HashSet};
use std::future::Future;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use axum::body::Bytes;

/// Thumbnails older than this are deleted: older articles are rarely looked at again
pub const MAX_AGE: Duration = Duration::from_secs(30 * 24 * 60 * 60);

pub struct ThumbStore {
    dir: PathBuf,
    /// Images being made right now, by URL: a second request for one waits for the
    /// first and reads its file, instead of fetching and decoding the image again
    making: Mutex<HashMap<String, Arc<tokio::sync::Mutex<()>>>>,
}

impl ThumbStore {
    pub fn open(dir: PathBuf) -> anyhow::Result<ThumbStore> {
        std::fs::create_dir_all(&dir)?;
        Ok(ThumbStore { dir, making: Mutex::default() })
    }

    /// The stored thumbnail for `url`, or the one `make` makes (then stored)
    pub async fn get_or_make(
        &self,
        url: &str,
        make: impl Future<Output = anyhow::Result<Bytes>>,
    ) -> anyhow::Result<Bytes> {
        let path = self.path(url);
        if let Ok(stored) = tokio::fs::read(&path).await {
            return Ok(stored.into());
        }

        let turn = self.making.lock().unwrap().entry(url.to_string()).or_default().clone();
        let result = async {
            let _turn = turn.lock().await;
            // Made meanwhile by the request this one waited for
            if let Ok(stored) = tokio::fs::read(&path).await {
                return Ok(stored.into());
            }
            let jpeg = make.await?;
            if let Err(e) = write_whole(&path, &jpeg).await {
                tracing::warn!("storing thumbnail {}: {e:#}", path.display());
            }
            Ok(jpeg)
        }
        .await;

        // Forgotten once no other request is waiting for it (they clone it only while
        // holding this lock, so the count is exact)
        let mut making = self.making.lock().unwrap();
        if Arc::strong_count(&turn) == 2 {
            making.remove(url);
        }
        result
    }

    /// Deletes thumbnails of images no article has any more (`images`: every article's
    /// image URL), those older than `MAX_AGE`, and leftovers of interrupted writes.
    /// Returns how many were deleted.
    pub fn prune(&self, images: &[String], now: SystemTime) -> anyhow::Result<usize> {
        let keep: HashSet<String> = images.iter().map(|url| file_name(url)).collect();
        let mut deleted = 0;
        for entry in std::fs::read_dir(&self.dir)? {
            let entry = entry?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let old = entry
                .metadata()
                .and_then(|m| m.modified())
                .is_ok_and(|made| now.duration_since(made).is_ok_and(|age| age > MAX_AGE));
            if old || !keep.contains(&name) {
                std::fs::remove_file(entry.path())?;
                deleted += 1;
            }
        }
        Ok(deleted)
    }

    fn path(&self, url: &str) -> PathBuf {
        self.dir.join(file_name(url))
    }
}

fn file_name(url: &str) -> String {
    format!("{:032x}.jpg", fnv1a_128(url.as_bytes()))
}

/// The whole file or none of it: written beside, then renamed into place
async fn write_whole(path: &Path, data: &[u8]) -> std::io::Result<()> {
    let temp = path.with_extension("tmp");
    tokio::fs::write(&temp, data).await?;
    tokio::fs::rename(&temp, path).await
}

/// FNV-1a, 128 bits: the same on every machine and Rust version (unlike std's hasher),
/// so names stay valid across updates, and far too wide for two URLs to collide
fn fnv1a_128(data: &[u8]) -> u128 {
    const OFFSET: u128 = 0x6c62272e07bb014262b821756295c58d;
    const PRIME: u128 = 0x0000000001000000000000000000013b;
    data.iter().fold(OFFSET, |hash, &byte| (hash ^ u128::from(byte)).wrapping_mul(PRIME))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};

    #[test]
    fn fnv1a_128_matches_the_reference() {
        assert_eq!(fnv1a_128(b""), 0x6c62272e07bb014262b821756295c58d);
        assert_eq!(fnv1a_128(b"a"), 0xd228cb696f1a8caf78912b704e4a8964);
    }

    #[tokio::test]
    async fn made_once_then_read_from_disk_also_after_a_restart() {
        let dir = tempfile::tempdir().unwrap();
        let made = Arc::new(AtomicUsize::new(0));
        let make = || {
            let made = made.clone();
            async move {
                made.fetch_add(1, Ordering::SeqCst);
                tokio::time::sleep(Duration::from_millis(50)).await;
                Ok(Bytes::from_static(b"jpeg"))
            }
        };

        let store = ThumbStore::open(dir.path().join("thumbs")).unwrap();
        // Two requests at the same time: one makes it, the other waits and reads it
        let (a, b) = tokio::join!(store.get_or_make("https://x/1.jpg", make()), store.get_or_make("https://x/1.jpg", make()));
        assert_eq!((a.unwrap(), b.unwrap()), (Bytes::from_static(b"jpeg"), Bytes::from_static(b"jpeg")));
        assert_eq!(made.load(Ordering::SeqCst), 1);
        assert!(store.making.lock().unwrap().is_empty());

        let restarted = ThumbStore::open(dir.path().join("thumbs")).unwrap();
        assert_eq!(restarted.get_or_make("https://x/1.jpg", make()).await.unwrap(), Bytes::from_static(b"jpeg"));
        assert_eq!(made.load(Ordering::SeqCst), 1);
    }

    #[tokio::test]
    async fn a_failure_is_not_stored() {
        let dir = tempfile::tempdir().unwrap();
        let store = ThumbStore::open(dir.path().to_path_buf()).unwrap();
        let failed = store.get_or_make("https://x/1.jpg", async { anyhow::bail!("not an image") }).await;
        assert!(failed.is_err());
        let again = store.get_or_make("https://x/1.jpg", async { Ok(Bytes::from_static(b"jpeg")) }).await;
        assert_eq!(again.unwrap(), Bytes::from_static(b"jpeg"));
    }

    #[tokio::test]
    async fn prune_keeps_recent_thumbnails_of_current_articles() {
        let dir = tempfile::tempdir().unwrap();
        let store = ThumbStore::open(dir.path().to_path_buf()).unwrap();
        for url in ["https://x/kept.jpg", "https://x/gone.jpg", "https://x/old.jpg"] {
            store.get_or_make(url, async { Ok(Bytes::from_static(b"jpeg")) }).await.unwrap();
        }
        std::fs::write(dir.path().join("leftover.tmp"), "half").unwrap();
        let month_ago = SystemTime::now() - MAX_AGE - Duration::from_secs(60);
        std::fs::File::options()
            .write(true)
            .open(store.path("https://x/old.jpg"))
            .unwrap()
            .set_modified(month_ago)
            .unwrap();

        let images = ["https://x/kept.jpg".to_string(), "https://x/old.jpg".to_string()];
        assert_eq!(store.prune(&images, SystemTime::now()).unwrap(), 3);
        let left: Vec<String> =
            std::fs::read_dir(dir.path()).unwrap().map(|e| e.unwrap().file_name().to_string_lossy().into_owned()).collect();
        assert_eq!(left, [file_name("https://x/kept.jpg")]);
    }
}
