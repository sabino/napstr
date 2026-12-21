//! Client-only Napstr node. Compile the same protocol, queue and catalogue
//! code as napstrd, but never start a publisher, listener or seeding service.
#[path = "../../src-tauri/src/audio.rs"]
mod audio;
#[path = "../../daemon/src/downloads.rs"]
mod downloads;
#[path = "../../daemon/src/library.rs"]
mod library;
#[allow(dead_code)]
#[path = "../../daemon/src/network.rs"]
mod network;
#[path = "../../src-tauri/src/protocol.rs"]
mod protocol;
#[allow(dead_code)]
#[path = "../../daemon/src/server.rs"]
mod server;
mod tor;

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

    pub fn revision(&self) -> u64 {
        self.downloads.revision.load(Ordering::SeqCst)
    }
    pub async fn library(&self, query: &str) -> Vec<RemoteTrack> {
        self.library
            .read()
            .await
            .values()
            .map(mobile::local)
            .filter(|t| mobile::matches_query(query, t))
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
    pub async fn download(
        &self,
        id: String,
        sources: Vec<String>,
        folder: Option<String>,
    ) -> Result<String, String> {
        self.start_inbox().await?;
        let tor = self.tor.clone();
        tokio::spawn(async move {
            let _ = tor.client().await;
        });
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
