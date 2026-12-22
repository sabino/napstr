use arti_client::{config::TorClientConfigBuilder, TorClient};
use std::{path::PathBuf, sync::Arc};
use tokio::sync::OnceCell;
use tokio_util::{compat::FuturesAsyncReadCompatExt, sync::CancellationToken};
use tor_rtcompat::PreferredRuntime;

include!("../../src-tauri/src/onion.rs");

pub struct TorManager {
    data: PathBuf,
    failure: std::sync::atomic::AtomicBool,
    client: OnceCell<Arc<TorClient<PreferredRuntime>>>,
}

impl TorManager {
    pub fn new(data: PathBuf, _resources: PathBuf) -> Self {
        Self {
            data,
            failure: false.into(),
            client: OnceCell::new(),
        }
    }

    pub(crate) async fn client(&self) -> Result<&Arc<TorClient<PreferredRuntime>>, String> {
        use std::sync::atomic::Ordering;
        self.failure.store(false, Ordering::Relaxed);
        let client = self
            .client
            .get_or_try_init(|| async {
                let config = TorClientConfigBuilder::from_directories(
                    self.data.join("tor-state"),
                    self.data.join("tor-cache"),
                )
                .build()
                .map_err(|e| e.to_string())?;
                TorClient::builder()
                    .config(config)
                    .create_unbootstrapped_async()
                    .await
                    .map_err(|e| format!("Tor bootstrap failed: {e}"))
            })
            .await
            .inspect_err(|_: &String| self.failure.store(true, Ordering::Relaxed))?;
        client.bootstrap().await.map_err(|e| {
            self.failure.store(true, Ordering::Relaxed);
            format!("Tor bootstrap failed: {e}")
        })?;
        Ok(client)
    }

    pub fn status(&self) -> (&'static str, u8) {
        let failed = self.failure.load(std::sync::atomic::Ordering::Relaxed);
        let Some(client) = self.client.get() else {
            return (if failed { "failed" } else { "idle" }, 0);
        };
        let status = client.bootstrap_status();
        let phase = if status.ready_for_traffic() {
            "ready"
        } else if failed {
            "failed"
        } else {
            "connecting"
        };
        (phase, (status.as_frac() * 100.).round() as u8)
    }

    pub async fn connect_onion_with_retry(
        &self,
        host: &str,
        port: u16,
        cancel: &CancellationToken,
    ) -> Result<impl tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin, String> {
        if !is_v3_onion(host) || port == 0 {
            return Err("Invalid onion destination".into());
        }
        tokio::select! {
            _ = cancel.cancelled() => Err("Cancelled".into()),
            result = async {
                let client = self.client().await?;
                for attempt in 0..3 {
                    match client.connect((host, port)).await {
                        Ok(stream) => return Ok(stream.compat()),
                        Err(e) if attempt == 2 => return Err(format!("Tor connection failed: {e}")),
                        Err(_) => tokio::time::sleep(std::time::Duration::from_secs(2)).await,
                    }
                }
                unreachable!()
            } => result,
        }
    }
}
