# Napstr for Android

This fork installs as **Napstr** (`pro.sabino.napstr`) alongside Napstrfy. On a
fresh install Home reads the public Napstr catalogue over Nostr. No computer,
QR code, Tor app or account is required. The first load can take several seconds.

- **Home** shows recent plays, familiar artists and a Napstr catalogue sample
  ranked by active seeders. Global top tracks and weekly listen counts come
  from ListenBrainz. Apple Music supplies the top songs for 14 selectable
  regions. Brazil is the initial selection. Changing the region does not use
  location permissions. Tapping a chart entry searches Napstr by title.
  Catalogue availability varies. External charts never supply audio.
- **Search** checks the offline library and the signed network catalogue.
  Tap a track to stream or use the three-dot menu for playlists, Play next,
  Download, artist and album discovery and a sleep timer. Artist details use
  exact unambiguous MusicBrainz name matches where available.
- **Now playing** opens from the mini player. The queue includes network
  tracks. Play starts once a peer delivers buffered audio over Tor. A cold
  Tor bootstrap or unavailable seeder can delay playback. Keep the app open
  while transferring. Early playback precedes full-file verification. The
  final byte and offline file are withheld until the hash and format pass.
  A failed transfer closes the stream and does not commit the partial file.
- **Your Library** contains downloads, likes and playlists. Streaming uses
  temporary storage. Each new play trims older unpinned files toward 512 MiB,
  excluding the selected track. Download pins a verified copy in app storage,
  reusing a cached file. Remove download returns it to the evictable cache.
  Existing 0.1.0 downloads stay pinned. Clearing app data removes all copies.
- **Settings** opens the optional desktop pairing flow. A saved pairing restores
  Napstrfy's companion interface and access rules. Disconnect to go back to
  standalone. Standalone downloads and paired cache files are kept separately.

## What runs on the phone

The [standalone crate](../standalone/src/lib.rs) compiles the daemon's signed
catalogue, negotiation, download and validation modules. It uses the Napstr
[protocol](../PROTOCOL.md) and embeds Arti for outbound v3 onion connections.
It never starts the seeder, publishes a music library or serves audio to peers.
The original token-protected loopback media server provides seeking and Android
media controls. Interrupted queue entries retry from the beginning. This version
does not provide a foreground service for background downloads.

Nostr relay connections are direct. Relays can see the connecting IP and public
queries. Download negotiation uses NIP-17 gift wraps and announces a DM inbox
relay list. The per-install signing key is a private file in Android app storage
with backups disabled. It is separate from pairing credentials and is not
hardware-backed. Clearing app data loses it and removes downloads. Cover lookups
use the upstream MusicBrainz and Cover Art Archive integration over HTTPS.
Charts use public HTTPS and cache results for an hour. Neither a Spotify
nor a Last.fm account or API key is needed. Podcast discovery and playback
use public HTTPS services. Tor is used for
peer audio. Only download content you are authorized to use.

## Build and verification

Use Rust 1.92 or newer, JDK 17, Android SDK 36, build tools 35 or newer and
an Android NDK. Set JAVA_HOME, ANDROID_HOME and NDK_HOME. From the repo root:

```sh
npm ci
npm --prefix android ci
npm --prefix android run android:init
npm --prefix android run check
npm --prefix android run android:build -- --debug --apk --ci --target aarch64 x86_64
```

The generated APK is under
`android/src-tauri/gen/android/app/build/outputs/apk/universal/debug/`.
Use a release signing key for distribution. The debug package is for testing.

```sh
npm run test:unit
npx playwright test standalone napstrfy-availability napstrfy-search
cargo test --manifest-path standalone/Cargo.toml
cargo test --manifest-path standalone/Cargo.toml live_ -- --ignored --nocapture
# Linux x86-64 only. Verifies a generated WAV via a private relay and real Tor.
node scripts/prepare-tor-bundle.mjs
cargo test --manifest-path standalone/Cargo.toml onion_round_trip -- --ignored --nocapture
```

The live search test needs at least one active seeder. The integration test
launches a temporary Tor onion service on the test machine. Its Nostr relay
and test identities are local, and the only shared audio is the test WAV.
