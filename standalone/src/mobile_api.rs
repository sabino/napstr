//! UI-independent synchronous JSON boundary. Call from background threads only.
//! The host owns playback. Only progressive streams need a loopback URL.
use super::*;
use serde_json::{json, Value};
use std::{
    ffi::{c_char, CStr, CString},
    sync::OnceLock,
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
    runtime::Runtime,
};

struct Core {
    node: Node,
    current: Arc<RwLock<Option<(String, RemoteTrack, Progress)>>>,
    port: u16,
}
static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static CORE: OnceCell<Core> = OnceCell::const_new();

impl Core {
    async fn open(root: PathBuf) -> Result<Self, String> {
        let node = Node::open(root).await?;
        let listener = TcpListener::bind(("127.0.0.1", 0))
            .await
            .map_err(|e| e.to_string())?;
        let port = listener.local_addr().map_err(|e| e.to_string())?.port();
        let current = Arc::new(RwLock::new(None::<(String, RemoteTrack, Progress)>));
        let entry = current.clone();
        tokio::spawn(async move {
            let slots = Arc::new(tokio::sync::Semaphore::new(8));
            while let Ok((stream, _)) = listener.accept().await {
                let Ok(slot) = slots.clone().try_acquire_owned() else {
                    continue;
                };
                let Some((key, track, rx)) = entry.read().await.clone() else {
                    continue;
                };
                tokio::spawn(async move {
                    let _guard = slot;
                    let _ = serve(stream, &key, &track, rx).await;
                });
            }
        });
        Ok(Self {
            node,
            current,
            port,
        })
    }

    async fn call(&self, args: &Value) -> Result<Value, String> {
        let id = args["id"].as_str().unwrap_or("");
        let query = args["query"].as_str().unwrap_or("");
        let sources = || {
            args["sources"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(|v| v.as_str().map(str::to_owned))
                .take(10)
                .collect()
        };
        match args["op"].as_str().unwrap_or("") {
            "library" => Ok(json!(self.node.library(query).await)),
            "search" => Ok(json!(self.node.search(query).await?)),
            "books" => Ok(json!(self.node.books(query, None).await?)),
            "stats" => Ok(self.node.telemetry(id).await),
            "transfers" => Ok(json!(self.node.transfers().await?)),
            "save" => Ok(json!(self.node.download(id.into(), sources(), None).await?)),
            "remove" => {
                self.node.unpin(id).await?;
                Ok(Value::Null)
            }
            "stream" => {
                let (track, path, live) = self.node.stream(id.into(), sources()).await?;
                if let Some(rx) = live {
                    let key = format!(
                        "/{}.{}",
                        uuid::Uuid::new_v4(),
                        track.format.to_ascii_lowercase()
                    );
                    let url = format!("http://127.0.0.1:{}{}", self.port, key);
                    *self.current.write().await = Some((key, track, rx));
                    Ok(json!({"url":url}))
                } else {
                    Ok(json!({"file":path}))
                }
            }
            _ => Err("Unknown request".into()),
        }
    }
}

async fn serve(
    mut socket: TcpStream,
    key: &str,
    track: &RemoteTrack,
    rx: Progress,
) -> Result<(), String> {
    let mut buf = [0; 8192];
    let n = tokio::time::timeout(Duration::from_secs(5), async {
        let mut n = 0;
        while n < buf.len() {
            let len = socket
                .read(&mut buf[n..])
                .await
                .map_err(|e| e.to_string())?;
            if len == 0 {
                break;
            }
            n += len;
            if buf[..n].windows(4).any(|w| w == b"\r\n\r\n") {
                return Ok(n);
            }
        }
        Err("Incomplete request".to_string())
    })
    .await
    .map_err(|_| "Timeout")??;
    let mut lines = std::str::from_utf8(&buf[..n])
        .map_err(|_| "Invalid request")?
        .lines();
    let mut request = lines.next().unwrap_or_default().split_whitespace();
    let method = request.next().unwrap_or_default();
    if !matches!(method, "GET" | "HEAD") || request.next() != Some(key) {
        return Err("Not found".into());
    }
    let header = lines
        .filter_map(|line| line.split_once(':'))
        .find(|(k, _)| k.eq_ignore_ascii_case("range"));
    let size = track.size;
    let (first, last, status, range) = match requested_audio_range(
        header.map(|(_, v)| v.trim()),
        size,
    ) {
        Ok(Some((a, b))) => (
            a,
            b,
            "206 Partial Content",
            format!("Content-Range: bytes {a}-{b}/{size}\r\n"),
        ),
        Ok(None) => (0, size - 1, "200 OK", String::new()),
        Err(()) => {
            let _=socket.write_all(format!("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */{size}\r\nConnection: close\r\n\r\n").as_bytes()).await;
            return Ok(());
        }
    };
    let mime = match track.format.to_ascii_lowercase().as_str() {
        "wav" => "audio/wav",
        "flac" => "audio/flac",
        "ogg" | "opus" => "audio/ogg",
        "mp3" => "audio/mpeg",
        _ => return Err("Invalid audio".into()),
    };
    socket.write_all(format!("HTTP/1.1 {status}\r\n{range}Content-Type: {mime}\r\nAccept-Ranges: bytes\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",last-first+1).as_bytes()).await.map_err(|e|e.to_string())?;
    if method == "GET" {
        stream_range(rx, &mut socket, first, last).await?;
    }
    Ok(())
}

fn requested_audio_range(value: Option<&str>, len: u64) -> Result<Option<(u64, u64)>, ()> {
    let Some(value) = value else {
        return Ok(None);
    };
    let value = value.strip_prefix("bytes=").ok_or(())?;
    if value.contains(',') || len == 0 {
        return Err(());
    }
    let (start, end) = value.split_once('-').ok_or(())?;
    if start.is_empty() {
        let suffix = end.parse::<u64>().map_err(|_| ())?;
        if suffix == 0 {
            return Err(());
        }
        return Ok(Some((len.saturating_sub(suffix), len - 1)));
    }
    let start = start.parse::<u64>().map_err(|_| ())?;
    if start >= len {
        return Err(());
    }
    let end = if end.is_empty() {
        len - 1
    } else {
        end.parse::<u64>().map_err(|_| ())?.min(len - 1)
    };
    if end < start {
        return Err(());
    }
    Ok(Some((start, end)))
}

fn dispatch(root: &str, request: &str) -> String {
    let result = std::panic::catch_unwind(|| -> Result<Value, String> {
        let args: Value = serde_json::from_str(request).map_err(|_| "Invalid request")?;
        let runtime = RUNTIME.get_or_init(|| {
            let _ = rustls::crypto::ring::default_provider().install_default();
            tokio::runtime::Builder::new_multi_thread()
                .worker_threads(3)
                .enable_all()
                .build()
                .expect("runtime")
        });
        runtime.block_on(async {
            let core = CORE.get_or_try_init(|| Core::open(root.into())).await?;
            core.call(&args).await
        })
    })
    .unwrap_or_else(|_| Err("Playback engine error".into()));
    match result {
        Ok(value) => json!({"data":value}),
        Err(error) => json!({"error":error}),
    }
    .to_string()
}

/// # Safety
/// Both pointers must be valid NUL-terminated UTF-8 strings for the duration of the call.
#[no_mangle]
pub unsafe extern "C" fn napstr_call(root: *const c_char, request: *const c_char) -> *mut c_char {
    if root.is_null() || request.is_null() {
        return std::ptr::null_mut();
    }
    let output = dispatch(
        &CStr::from_ptr(root).to_string_lossy(),
        &CStr::from_ptr(request).to_string_lossy(),
    );
    CString::new(output)
        .map(CString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}
/// # Safety
/// Pass only the result of napstr_call, once.
#[no_mangle]
pub unsafe extern "C" fn napstr_free(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_pro_sabino_napstr_Core_call(
    mut env: jni::JNIEnv,
    _obj: jni::objects::JObject,
    root: jni::objects::JString,
    request: jni::objects::JString,
) -> jni::sys::jstring {
    let Ok(root) = env.get_string(&root).map(String::from) else {
        return std::ptr::null_mut();
    };
    let Ok(input) = env.get_string(&request).map(String::from) else {
        return std::ptr::null_mut();
    };
    env.new_string(dispatch(&root, &input))
        .map(|v| v.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
