use super::Progress;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWrite, AsyncWriteExt};

/// Each HTTP range owns an independent cursor. A peer retry closes the old
/// channel, so unverified bytes from different attempts are never spliced.
pub async fn stream_range(
    mut progress: Progress,
    sink: &mut (impl AsyncWrite + Unpin),
    mut start: u64,
    end: u64,
) -> Result<(), String> {
    let mut file = None;
    let mut buf = vec![0; 64 * 1024];
    while start <= end {
        let state = progress.borrow_and_update().clone();
        if !state.verified && progress.has_changed().is_err() {
            return Err("Stream failed before verification".into());
        }
        if state.bytes <= start {
            if state.verified {
                return Err("Range exceeds audio length".into());
            }
            progress.changed().await.map_err(|_| "Transfer stopped")?;
            continue;
        }
        if file.is_none() {
            match tokio::fs::File::open(&state.path).await {
                Ok(mut f) => {
                    f.seek(std::io::SeekFrom::Start(start))
                        .await
                        .map_err(|e| e.to_string())?;
                    file = Some(f);
                }
                Err(_) if !state.verified => {
                    // Atomic rename may race an HTTP seek.
                    progress.changed().await.map_err(|_| "Transfer stopped")?;
                    continue;
                }
                Err(e) => return Err(e.to_string()),
            }
        }
        let count = (state.bytes - start)
            .min(end - start + 1)
            .min(buf.len() as u64) as usize;
        file.as_mut()
            .unwrap()
            .read_exact(&mut buf[..count])
            .await
            .map_err(|e| e.to_string())?;
        sink.write_all(&buf[..count])
            .await
            .map_err(|e| e.to_string())?;
        start += count as u64;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::downloads::Buffer;
    #[tokio::test]
    async fn a_failed_transfer_never_finishes_a_pending_range() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("audio.part");
        std::fs::write(&path, b"abcdef").unwrap();
        let (tx, rx) = tokio::sync::watch::channel(Buffer {
            path,
            bytes: 3,
            verified: false,
        });
        let (mut out, mut input) = tokio::io::duplex(16);
        let task = tokio::spawn(async move { stream_range(rx, &mut out, 0, 5).await });
        let mut first = [0; 3];
        input.read_exact(&mut first).await.unwrap();
        assert_eq!(&first, b"abc");
        drop(tx);
        assert!(task.await.unwrap().is_err());
        assert_eq!(input.read(&mut first).await.unwrap(), 0);
    }

    #[tokio::test]
    async fn reads_before_completion_and_seeks_after_rename() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("audio.part");
        std::fs::write(&path, b"abcdef").unwrap();
        let (tx, rx) = tokio::sync::watch::channel(Buffer {
            path: path.clone(),
            bytes: 3,
            verified: false,
        });
        let (mut out, mut input) = tokio::io::duplex(16);
        let live = rx.clone();
        let task = tokio::spawn(async move { stream_range(live, &mut out, 1, 5).await });
        let mut first = [0; 2];
        input.read_exact(&mut first).await.unwrap();
        assert_eq!(&first, b"bc");
        assert!(!task.is_finished());
        let final_path = dir.path().join("audio.wav");
        std::fs::rename(path, &final_path).unwrap();
        tx.send_replace(Buffer {
            path: final_path,
            bytes: 6,
            verified: true,
        });
        drop(tx);
        task.await.unwrap().unwrap();
        let mut rest = Vec::new();
        input.read_to_end(&mut rest).await.unwrap();
        assert_eq!(rest, b"def");
        let mut seek = Vec::new();
        stream_range(rx, &mut seek, 4, 5).await.unwrap();
        assert_eq!(seek, b"ef");
    }
}
