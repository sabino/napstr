//! Client-only Napstr node. Compile the same protocol, queue and catalogue
//! code as napstrd, but never start a publisher, listener or seeding service.
#[path = "../../src-tauri/src/audio.rs"]
mod audio;
#[path = "../../daemon/src/downloads.rs"]
mod downloads;
pub use downloads::Progress;
#[path = "../../daemon/src/library.rs"]
mod library;
#[allow(dead_code)]
#[path = "../../daemon/src/network.rs"]
mod network;
#[path = "../../src-tauri/src/protocol.rs"]
mod protocol;
mod range;
#[allow(dead_code)]
#[path = "../../daemon/src/server.rs"]
mod server;
mod tor;
pub use range::stream_range;

mod mobile {
    use crate::library::SharedFile;
    use napstr_remote_protocol::{RemoteAudiobook, RemoteTrack};
    include!("../../daemon/src/catalogue.rs");
    pub fn local(file: &SharedFile) -> RemoteTrack {
        remote_track(file)
    }
}

use napstr_remote_protocol::{RemoteAudiobook, RemoteTrack, RemoteTransfer};
use nostr_sdk::prelude::*;
use std::{
    fs,
    io::Write,
    path::{Path, PathBuf},
    sync::{atomic::Ordering, Arc},
    time::Duration,
};
use tokio::sync::{OnceCell, RwLock};

const RELAYS: &[&str] = &[
    "wss://relay.damus.io",
    "wss://nos.lol",
    "wss://relay.nostr.com",
    "wss://relay.primal.net",
    "wss://relay.snort.social",
    "wss://nostr.mom",
    "wss://relay.nostr.band",
];

fn identity(data: &Path) -> Result<Keys, String> {
    let path = data.join("identity");
    match fs::read(&path) {
        Ok(bytes) => SecretKey::from_slice(&bytes)
            .map(Keys::new)
            .map_err(|_| "Invalid device identity".into()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            let keys = Keys::generate();
            let mut file = tempfile::NamedTempFile::new_in(data).map_err(|e| e.to_string())?;
            file.write_all(keys.secret_key().as_secret_bytes())
                .map_err(|e| e.to_string())?;
            file.as_file().sync_all().map_err(|e| e.to_string())?;
            file.persist_noclobber(path)
                .map_err(|_| "Cannot save device identity")?;
            Ok(keys)
        }
        Err(e) => Err(e.to_string()),
    }
}

pub struct Node {
    relays: Vec<String>,
    client: Client,
    key: PublicKey,
    library: Arc<RwLock<library::Library>>,
    downloads: Arc<downloads::Downloads>,
    discovery: OnceCell<()>,
    inbox: OnceCell<()>,
    tor: Arc<tor::TorManager>,
    catalogue: RwLock<Vec<(std::time::Instant, RemoteTrack)>>,
    cache: PathBuf,
    retention: tokio::sync::Mutex<()>,
}

impl Node {
    pub async fn open(data: PathBuf) -> Result<Self, String> {
        let root = data.join("music");
        fs::create_dir_all(&root).map_err(|e| e.to_string())?;
        // Android processes may inherit a permissive umask. Secure both
        // directories before creating the identity or starting Arti.
        #[cfg(unix)]
        for dir in [&data, &root] {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(dir, fs::Permissions::from_mode(0o700))
                .map_err(|e| e.to_string())?;
        }
        let root = root.canonicalize().map_err(|e| e.to_string())?;
        let folder = root.clone();
        let files = tokio::task::spawn_blocking(move || library::Scanner::default().scan(&folder))
            .await
            .map_err(|e| e.to_string())??;
        let library = Arc::new(RwLock::new(files));
        let cache = data.join("temporary");
        fs::create_dir_all(&cache).map_err(|e| e.to_string())?;
        let keys = identity(&data)?;
        let key = keys.public_key();
        let client = Client::builder()
            .signer(keys)
            .database(MemoryDatabase::with_opts(MemoryDatabaseOptions {
                events: true,
                max_events: Some(4096),
            }))
            .build();
        let tor = Arc::new(tor::TorManager::new(data.clone(), data.clone()));
        let downloads =
            downloads::Downloads::new(client.clone(), tor.clone(), root, &data, library.clone())?;
        Ok(Self {
            relays: RELAYS.iter().map(|s| s.to_string()).collect(),
            catalogue: RwLock::new(Vec::new()),
            cache,
            retention: tokio::sync::Mutex::new(()),
            client,
            key,
            library,
            downloads,
            tor,
            discovery: OnceCell::new(),
            inbox: OnceCell::new(),
        })
    }

    async fn discover(&self) -> Result<(), String> {
        self.discovery
            .get_or_try_init(|| async {
                for relay in &self.relays {
                    self.client
                        .add_relay(relay.as_str())
                        .await
                        .map_err(|e| e.to_string())?;
                }
                self.client.connect().await;
                Ok::<(), String>(())
            })
            .await?;
        for _ in 0..60 {
            if self
                .client
                .relays()
                .await
                .values()
                .any(|r| r.is_connected())
            {
                return Ok(());
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
        Err("No Nostr relays connected. Check your connection and retry.".into())
    }

    /// Read state only. Viewing diagnostics must not bootstrap Tor or publish.
    pub async fn telemetry(&self, id: &str) -> serde_json::Value {
        let relays = self.client.relays().await;
        let connected = relays.values().filter(|r| r.is_connected()).count();
        let (tor, bootstrap) = self.tor.status();
        let local = self.library.read().await.get(id).map(|f| f.size);
        let (phase, received, size) = match local {
            Some(size) => (
                if self.cache.join(id).exists() {
                    "cache"
                } else {
                    "saved"
                }
                .to_string(),
                size,
                size,
            ),
            None => self.downloads.telemetry(id).unwrap_or_default(),
        };
        serde_json::json!({"connected":connected,"relays":relays.len(),"tor":tor,"bootstrap":bootstrap,
            "phase":phase,"received":received,"size":size})
    }

    pub fn revision(&self) -> u64 {
        self.downloads.revision.load(Ordering::SeqCst)
    }
    pub async fn library(&self, query: &str) -> Vec<RemoteTrack> {
        self.library
            .read()
            .await
            .values()
            .filter(|f| !self.cache.join(&f.file_id).exists())
            .map(mobile::local)
            .filter(|t| mobile::matches_query(query, t))
            .collect()
    }
    pub async fn saved_ids(&self) -> Vec<String> {
        self.library
            .read()
            .await
            .keys()
            .filter(|id| !self.cache.join(id).exists())
            .cloned()
            .collect()
    }

    pub async fn available(&self, ids: Vec<String>) -> Vec<String> {
        let files = self.library.read().await;
        ids.into_iter()
            .filter(|id| files.contains_key(id))
            .collect()
    }
    pub async fn playback(&self, id: &str) -> Result<(RemoteTrack, PathBuf), String> {
        let files = self.library.read().await;
        let file = files
            .get(id)
            .ok_or("Track is not downloaded on this phone")?;
        Ok((mobile::local(file), file.path.clone()))
    }
    pub async fn search(&self, query: &str) -> Result<Vec<RemoteTrack>, String> {
        if query.chars().count() > 120 {
            return Err("Search is limited to 120 characters".into());
        }
        self.discover().await?;
        let mut rows = self.downloads.search(query).await?;
        let files = self.library.read().await;
        for row in &mut rows {
            row.local = files.contains_key(&row.file_id);
        }
        rows.sort_by_key(|t| std::cmp::Reverse(t.sources.len()));
        // A recent, signature-checked hit saves a second relay round trip.
        let mut catalogue = self.catalogue.write().await;
        catalogue.retain(|(time, _)| time.elapsed() < Duration::from_secs(90));
        catalogue.extend(rows.iter().cloned().map(|t| (std::time::Instant::now(), t)));
        let excess = catalogue.len().saturating_sub(600);
        catalogue.drain(..excess);
        Ok(rows)
    }
    pub async fn books(
        &self,
        query: &str,
        id: Option<&str>,
    ) -> Result<Vec<RemoteAudiobook>, String> {
        self.discover().await?;
        let mut books = self.downloads.books(query, id).await?;
        let files = self.library.read().await;
        for book in &mut books {
            for chapter in &mut book.chapters {
                chapter.local = files.contains_key(&chapter.file_id);
            }
        }
        Ok(books)
    }
    pub async fn transfers(&self) -> Result<Vec<RemoteTransfer>, String> {
        let jobs = self.downloads.transfers()?;
        // Resume interrupted transfers only after the UI asks about the queue.
        if self.inbox.get().is_none() && jobs.iter().any(|job| job.status == "Queued") {
            self.start_inbox().await?;
        }
        Ok(jobs)
    }
    async fn start_inbox(&self) -> Result<(), String> {
        self.discover().await?;
        self.inbox
            .get_or_try_init(|| async {
                let relays = &self.relays;
                network::connect(&self.client, self.key, relays).await?;
                tokio::spawn(network::inbox(
                    self.client.clone(),
                    self.key,
                    None,
                    self.downloads.clone(),
                ));
                tokio::spawn(self.downloads.clone().run());
                Ok::<(), String>(())
            })
            .await?;
        Ok(())
    }
    // An absent marker means retained. Existing downloads stay pinned after upgrade.
    async fn mark(&self, id: &str, retain: bool) -> Result<(), String> {
        if id.len() != 64 || !id.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err("Invalid file ID".into());
        }
        let _guard = self.retention.lock().await;
        let marker = self.cache.join(id);
        if retain {
            match fs::remove_file(marker) {
                Ok(()) => {
                    self.downloads.revision.fetch_add(1, Ordering::SeqCst);
                }
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
                Err(e) => return Err(e.to_string()),
            }
        } else {
            fs::write(marker, []).map_err(|e| e.to_string())?;
        }
        Ok(())
    }

    pub async fn unpin(&self, id: &str) -> Result<(), String> {
        if !self.library.read().await.contains_key(id) {
            return Err("Track not available".into());
        }
        self.mark(id, false).await?;
        self.downloads.revision.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }

    pub async fn prune(&self, keep: &str, limit: u64) -> Result<(), String> {
        let _guard = self.retention.lock().await;
        let mut files = self.library.write().await;
        let mut temporary = Vec::new();
        let mut used = 0;
        for (id, file) in files.iter() {
            if let Ok(meta) = fs::metadata(self.cache.join(id)) {
                used += file.size;
                if id != keep {
                    temporary.push((meta.modified().ok(), id.clone()));
                }
            }
        }
        temporary.sort();
        for (_, id) in temporary {
            if used <= limit {
                break;
            }
            let file = &files[&id];
            fs::remove_file(&file.path).map_err(|e| e.to_string())?;
            used -= file.size;
            files.remove(&id);
            let _ = fs::remove_file(self.cache.join(&id));
        }
        Ok(())
    }

    pub async fn stream(
        &self,
        id: String,
        sources: Vec<String>,
    ) -> Result<(RemoteTrack, PathBuf, Option<Progress>), String> {
        self.prune(&id, 512 * 1024 * 1024).await?;
        if let Ok((track, path)) = self.playback(&id).await {
            if self.cache.join(&id).exists() {
                let _ = fs::File::options()
                    .write(true)
                    .open(self.cache.join(&id))
                    .and_then(|f| f.set_modified(std::time::SystemTime::now()));
            }
            return Ok((track, path, None));
        }
        if !self
            .downloads
            .transfers()?
            .iter()
            .any(|t| t.file_id == id && !t.status.starts_with("Failed:") && t.status != "Complete")
        {
            self.mark(&id, false).await?;
        }
        self.fetch(id.clone(), sources, None).await.or_else(|e| {
            if e.contains("already in the local library") {
                Ok(String::new())
            } else {
                Err(e)
            }
        })?;
        tokio::time::timeout(Duration::from_secs(240), async {
            loop {
                if let Ok((track, path)) = self.playback(&id).await {
                    return Ok((track, path, None));
                }
                if let Some((track, rx)) = self.downloads.stream(&id)? {
                    let path = rx.borrow().path.clone();
                    return Ok((track, path, Some(rx)));
                }
                tokio::time::sleep(Duration::from_millis(100)).await;
            }
        })
        .await
        .map_err(|_| "Stream timed out".to_string())?
    }

    pub async fn download(
        &self,
        id: String,
        sources: Vec<String>,
        folder: Option<String>,
    ) -> Result<String, String> {
        self.mark(&id, true).await?;
        if self.library.read().await.contains_key(&id) {
            return Ok(id);
        }
        self.fetch(id, sources, folder).await
    }

    async fn fetch(
        &self,
        id: String,
        sources: Vec<String>,
        folder: Option<String>,
    ) -> Result<String, String> {
        let tor = self.tor.clone();
        tokio::spawn(async move {
            let _ = tor.client().await;
        });
        self.start_inbox().await?;
        if folder.is_none() {
            if let Some((_, track)) = self
                .catalogue
                .read()
                .await
                .iter()
                .rev()
                .find(|(time, t)| t.file_id == id && time.elapsed() < Duration::from_secs(90))
            {
                let peers: Vec<_> = track
                    .sources
                    .iter()
                    .filter(|peer| sources.contains(&peer.pubkey))
                    .take(3)
                    .map(|peer| peer.pubkey.clone())
                    .collect();
                if !peers.is_empty() {
                    return self.downloads.enqueue(track.clone(), peers, None);
                }
            }
        }
        self.downloads.request(id, sources, folder).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn offline_restart() {
        let tmp = tempfile::tempdir().unwrap();
        let data = tmp.path().to_path_buf();
        let first = Node::open(data.clone()).await.unwrap();
        assert!(first.playback("../identity").await.is_err());
        let idle = first.telemetry("").await;
        assert_eq!(idle["tor"], "idle");
        assert_eq!(idle["connected"], 0);
        fs::write(data.join("music/example.wav"), library::test_wav()).unwrap();
        let second = Node::open(data).await.unwrap();
        assert_eq!(first.key, second.key);
        #[cfg(unix)]
        for entry in ["", "music", "identity"] {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(tmp.path().join(entry))
                .unwrap()
                .permissions()
                .mode();
            assert_eq!(mode & 0o077, 0);
        }
        let tracks = second.library("example").await;
        assert_eq!(tracks.len(), 1);
        assert!(tracks[0].local);
        assert!(second.playback(&tracks[0].file_id).await.is_ok());
        assert!(second.discovery.get().is_none());
    }
    #[tokio::test]
    async fn evicts_only_unpinned_streams() {
        let tmp = tempfile::tempdir().unwrap();
        let data = tmp.path().to_owned();
        fs::create_dir(data.join("music")).unwrap();
        fs::write(data.join("music/music.wav"), library::test_wav()).unwrap();
        let node = Node::open(data.clone()).await.unwrap();
        let id = node.saved_ids().await.pop().unwrap();
        node.unpin(&id).await.unwrap();
        assert!(node.library("").await.is_empty());
        assert!(node.stream(id.clone(), vec![]).await.is_ok());
        node.download(id.clone(), vec![], None).await.unwrap();
        node.prune("", 0).await.unwrap();
        assert!(node.playback(&id).await.is_ok());
        node.unpin(&id).await.unwrap();
        node.prune("", 0).await.unwrap();
        assert!(node.playback(&id).await.is_err());
    }

    #[tokio::test]
    #[ignore = "live read-only public catalogue"]
    async fn live_search() {
        let dir = tempfile::tempdir().unwrap();
        let node = Node::open(dir.path().to_owned()).await.unwrap();
        let tracks = node.search("").await.unwrap();
        eprintln!("{} tracks with active sources", tracks.len());
        assert!(!tracks.is_empty());
    }
    #[tokio::test]
    #[ignore = "live Tor directory bootstrap"]
    async fn live_tor() {
        let dir = tempfile::tempdir().unwrap();
        let node = Node::open(dir.path().to_owned()).await.unwrap();
        tokio::time::timeout(Duration::from_secs(90), node.tor.client())
            .await
            .unwrap()
            .unwrap();
    }
}

#[cfg(all(test, target_os = "linux"))]
mod integration;

#[cfg(feature="mobile")]
mod mobile_api;
