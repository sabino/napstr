# Napstr native Android

The Android player uses Kotlin views, RecyclerView, AndroidX Media3 and the
portable Rust library in [standalone](../standalone). The APK does not embed
a browser, JavaScript runtime, Tauri, a web server for UI, or a desktop agent.
The original companion under `android/` is maintained separately.

## Build

Linux x86-64, Rust stable (1.92+), JDK 17, Android SDK 36, Build Tools 35 and
NDK r28c. Set `JAVA_HOME`, `ANDROID_HOME` and `NDK_HOME`. From this directory:

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./build-core.sh aarch64 x86_64
./gradlew assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. On a clean checkout
`./build-core.sh aarch64` builds only the phone ABI. The [Actions workflow](../.github/workflows/android-player.yml)
uses a fresh debug key, checks the embedded library and signature, and saves the
APK and SHA-256 in a workflow artifact. Use the locally signed APK for updates
to an existing installation with that same key. Never uninstall before backing
up music and app data.

## Using the player

- Menu and the palette button open four persistent themes. Home, Search,
  Library and Player are separate destinations. The network strip opens stats.
- Search uses Nostr and checks signed Napstr catalogue records against recent
  availability. Relay traffic is direct. Cold Tor bootstrap, peer negotiation,
  available bandwidth and format all affect time to first audio. No seeding.
- The status strip reports actual relay counts and Tor bootstrap state.
  A ready Tor client does not imply a peer has responded. Speed is sampled
  from per-file bytes received. Buffer measures playable time ahead from
  Media3. Startup measures selection to first playback. Codec details appear
  when available. None of these require publishing a profile.
- Media3 owns playback and queue progression in a foreground service.
  Home, screen lock, pause, seeking and hardware buttons work through the
  media session. Removing the app from Recents stops the service.
- Streams start before complete verification. Only a hash-checked, format-
  validated track becomes a reusable file. Download retains it offline.
  Remove download returns it to temporary storage. Playback trims older
  unpinned items toward 512 MiB.
- The native app uses the same application ID and private Rust storage as
  0.2.0. Existing downloaded tracks and Nostr identity can be reused. Native
  preferences, playlists and likes start separately from WebView local storage.
  Desktop pairing remains available in the legacy client only.
- Weekly tracks and counts use ListenBrainz. Regional charts and podcast
  discovery use Apple feeds. Artist details use MusicBrainz. Covers may
  request artist and title metadata via iTunes or use Cover Art Archive.
  Chart rows search Napstr and may have no peer match. Icons use Lucide
  under the bundled license.

## Platform boundary

The core exposes the same JSON operations to Kotlin via JNI and to native
hosts through [napstr.h](napstr.h). The C entry point takes the private data
directory and UTF-8 request. Call it on a background thread. The result is
a JSON object with either `data` or `error`. Free it with `napstr_free`.
The first call selects the data directory for the process. A future SwiftUI
app can use an iOS static build of this library and AVPlayer. An iOS app,
signing and device testing are separate work.

A stream operation returns either an app-private file path or a random
loopback media URL. HTTP byte ranges wait for buffered data, including
seeks ahead of reception. The final bytes are withheld until verification.
Keep loopback URLs private. Android permits cleartext only for 127.0.0.1.

## Themes

Open **☰ → Themes**. See the [offline editor and file format](themes/README.md) to build and exchange custom themes. The Winamp player includes ten PCM equalizer bands, a preamp and presets. The equalizer is off by default. When enabled it stays active across themes until switched off.

## Browsing and responsive layouts in 0.5

The shared section bar stays in the same position when switching between
Downloads, Liked, Playlists, Recent, Podcasts and Audiobooks. Home (Media
Guide in the Media Player layout) returns to discovery. Search results and
in-flight requests survive rotation. The system Back action returns from a
show or book to its listing.

Podcasts opens the selected country's Apple Podcasts directory. Search within
the directory is optional. Audiobooks combines active Napstr books with a
separate LibriVox catalogue. Public episodes and LibriVox chapters stream
directly over HTTPS, not over the peer network. They can be liked and added to
playlists. Offline Download is for Napstr tracks.

The Media Player layout keeps navigation, status, seeking and playback on
screen while changing views. The wide layout also keeps the queue alongside
the current page. Narrow screens put the queue beside Now Playing and expose
it from the navigation rail elsewhere. Compact landscape views center and
bound menus. Theme files can adjust the rail width and playlist share.
