use super::*;
use nostr_relay_builder::{LocalRelay, RelayBuilder};
use tokio::{net::TcpListener, process::Command, time::sleep};

// The only contact with the public network is Tor. Both Nostr peers and the
// signed test catalogue live on a temporary loopback relay.
#[tokio::test]
#[ignore = "requires Linux Tor expert bundle and internet"]
async fn onion_round_trip() {
    let tmp = tempfile::tempdir().unwrap();
    let data = tmp.path();
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let bin = Path::new("../src-tauri/resources/tor/linux/tor")
        .canonicalize()
        .unwrap();
    let mut tor = Command::new(bin.join("tor"))
        .env("LD_LIBRARY_PATH", &bin)
        .arg("--DataDirectory")
        .arg(data.join("tor"))
        .args(["--SocksPort", "0", "--HiddenServiceDir"])
        .arg(data.join("service"))
        .arg("--HiddenServicePort")
        .arg(format!("80 {}", listener.local_addr().unwrap()))
        .kill_on_drop(true)
        .spawn()
        .unwrap();
    let relay = LocalRelay::new(RelayBuilder::default());
    relay.run().await.unwrap();
    let url = relay.url().await.to_string();
    fs::create_dir_all(data.join("seed/music")).unwrap();
    let mut wav = library::test_wav();
    let len = 1024 * 1024u32;
    wav.resize(len as usize + 44, 0);
    wav[4..8].copy_from_slice(&(len + 36).to_le_bytes());
    wav[40..44].copy_from_slice(&len.to_le_bytes());
    fs::write(data.join("seed/music/fixture.wav"), &wav).unwrap();
    let mut seed = Node::open(data.join("seed")).await.unwrap();
    seed.relays = vec![url.clone()];
    seed.discover().await.unwrap();
    network::connect(&seed.client, seed.key, &seed.relays)
        .await
        .unwrap();
    let server = Arc::new(server::Server::new(
        seed.library.clone(),
        data.join("seed/music"),
        data.join("seed"),
    ));
    tokio::spawn(server.clone().listen(listener));
    let mut phone = Node::open(data.join("phone")).await.unwrap();
    phone.relays = vec![url];
    tokio::spawn(network::publisher(
        seed.client.clone(),
        seed.library.clone(),
        data.join("published"),
    ));
    tokio::spawn(network::heartbeat(
        seed.client.clone(),
        seed.library.clone(),
    ));
    phone.tor.client().await.unwrap();
    let host = fs::read_to_string(data.join("service/hostname")).unwrap();
    tokio::spawn(network::inbox(
        seed.client.clone(),
        seed.key,
        Some((server, host.trim().into())),
        seed.downloads.clone(),
    ));
    let rows = phone.search("").await.unwrap();
    assert_eq!(rows.len(), 1);
    let track = &rows[0];
    let (_, _, rx) = phone
        .stream(track.file_id.clone(), vec![seed.key.to_hex()])
        .await
        .unwrap();
    let rx = rx.expect("expected audio while transfer is active");
    let mut head = Vec::new();
    stream_range(rx.clone(), &mut head, 0, 1023).await.unwrap();
    assert_eq!(head, wav[..1024]);
    assert!(!rx.borrow().verified);
    assert!(phone.saved_ids().await.is_empty());
    let mut tail = Vec::new();
    stream_range(rx, &mut tail, 1024, wav.len() as u64 - 1)
        .await
        .unwrap();
    assert_eq!(tail, wav[1024..]);
    for _ in 0..150 {
        sleep(Duration::from_secs(1)).await;
        let status = phone.transfers().await.unwrap().remove(0).status;
        if status == "Complete" {
            break;
        }
        assert!(!status.starts_with("Failed"), "{status}");
    }
    let (_, path) = phone.playback(&track.file_id).await.unwrap();
    assert_eq!(fs::read(path).unwrap(), wav);
    assert!(phone.saved_ids().await.is_empty());
    phone
        .download(track.file_id.clone(), vec![], None)
        .await
        .unwrap();
    assert_eq!(phone.saved_ids().await, vec![track.file_id.clone()]);
    tor.kill().await.unwrap();
}
