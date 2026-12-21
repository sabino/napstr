pub(crate) fn matches_query(query: &str, track: &RemoteTrack) -> bool {
    let text = format!(
        "{} {} {} {} {}",
        track.filename, track.title, track.artist, track.album, track.tags
    )
    .to_lowercase();
    query
        .split_whitespace()
        .all(|word| text.contains(&word.to_lowercase()))
}
pub(crate) fn matches_book(query: &str, book: &RemoteAudiobook) -> bool {
    let text = format!(
        "{} {} {} {}",
        book.title,
        book.author,
        book.narrator,
        book.chapters
            .iter()
            .map(|c| format!("{} {}", c.filename, c.title))
            .collect::<Vec<_>>()
            .join(" ")
    )
    .to_lowercase();
    query
        .split_whitespace()
        .all(|word| text.contains(&word.to_lowercase()))
}
fn remote_track(file: &SharedFile) -> RemoteTrack {
    RemoteTrack {
        file_id: file.file_id.clone(),
        filename: file.filename.clone(),
        title: file.title.clone(),
        artist: file.artist.clone(),
        album: file.album.clone(),
        format: file.format.clone(),
        mime: file.mime.clone(),
        size: file.size,
        tags: file.tags.into(),
        local: true,
        sources: Vec::new(),
    }
}
