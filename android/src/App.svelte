<script lang="ts">
  import { t, locale, message as msg, initializeLocale, type Message } from '@napstr/i18n/svelte';
  import LanguageSelect from '@napstr/i18n/LanguageSelect.svelte';
  import { readStoredPreference } from '@napstr/i18n';
  import { locale as osLocale } from '@tauri-apps/plugin-os';
  import '@napstr/i18n/styles.css';
  import { onMount, tick, untrack } from 'svelte';
  import { invoke } from '@tauri-apps/api/core';
  import {
    Format,
    checkPermissions,
    openAppSettings,
    requestPermissions,
    scan
  } from '@tauri-apps/plugin-barcode-scanner';
  import TrackArtwork from './lib/TrackArtwork.svelte';
  import SeekIcon from './lib/SeekIcon.svelte';
  import { durationMonitor, rateLimitedTask, validDuration, safePosition } from './lib/playback';
  import appIcon from '../src-tauri/icons/icon.png';
  import type { AudiobookLibraryPage, CachedAudio, CompanionStatus, LibraryPage, PodcastDownload, PodcastEpisode, PodcastFeed, RemoteAudiobook, RemoteAudiobookSummary, RemoteTrack, RemoteTransfer } from './lib/types';

  import ChevronDown from '@lucide/svelte/icons/chevron-down';
  import ChevronRight from '@lucide/svelte/icons/chevron-right';
  import EllipsisVertical from '@lucide/svelte/icons/ellipsis-vertical';
  import CircleCheck from '@lucide/svelte/icons/circle-check';
  import CirclePlus from '@lucide/svelte/icons/circle-plus';
  import Shuffle from '@lucide/svelte/icons/shuffle';
  import SkipBack from '@lucide/svelte/icons/skip-back';
  import LoaderCircle from '@lucide/svelte/icons/loader-circle';
  import Pause from '@lucide/svelte/icons/pause';
  import Play from '@lucide/svelte/icons/play';
  import SkipForward from '@lucide/svelte/icons/skip-forward';
  import Repeat1 from '@lucide/svelte/icons/repeat-1';
  import Repeat from '@lucide/svelte/icons/repeat';
  import ListPlus from '@lucide/svelte/icons/list-plus';
  import ListMusic from '@lucide/svelte/icons/list-music';
  import CircleArrowDown from '@lucide/svelte/icons/circle-arrow-down';
  import UserRound from '@lucide/svelte/icons/user-round';
  import Disc3 from '@lucide/svelte/icons/disc-3';
  import Clock3 from '@lucide/svelte/icons/clock-3';
  import X from '@lucide/svelte/icons/x';
  import Search from '@lucide/svelte/icons/search';
  import Settings from '@lucide/svelte/icons/settings';
  import Heart from '@lucide/svelte/icons/heart';
  import Podcast from '@lucide/svelte/icons/podcast';
  import BookOpen from '@lucide/svelte/icons/book-open';
  import Menu from '@lucide/svelte/icons/menu';
  import { artistInfo } from './lib/artwork';
  let options: HTMLDialogElement;
  let artistPanel: HTMLDialogElement;
  let queuePanel: HTMLDialogElement;
  let profilePanel: HTMLDialogElement;
  let choice = $state<RemoteTrack|null>(null);
  let featured = $state<RemoteTrack|null>(null);
  let bio = $state<Awaited<ReturnType<typeof artistInfo>>>(null);
  let saved = $state(new Set<string>());
  let chart = $state<{name:string;artistName:string;artworkUrl100:string;genres:{name:string}[]}[]>([]);
  type Recording = {track_name:string;artist_name:string;listen_count:number;caa_release_mbid?:string};
  let weekly=$state<Recording[]>([]);
  let weekLabel=$state('');
  let retryTrack=$state(false);

  async function loadWeekly() {
    const key='napstr-weekly';
    let previous;
    try { previous=JSON.parse(localStorage.getItem(key)||'null'); } catch {}
    try {
      if (!previous || Date.now()-previous.at>3600000) {
        const {payload}=await invoke<{payload:{recordings:Recording[];from_ts:number;to_ts:number}}>('music_chart',{country:'global'});
        if (!Array.isArray(payload.recordings)) return;
        previous={payload,at:Date.now()};
        try {localStorage.setItem(key,JSON.stringify(previous));}catch{}
      }
    } catch { if (!previous) return; }
    if (!previous?.payload?.recordings) return;
    weekly=previous.payload.recordings.filter((r:Recording)=>r.artist_name && r.track_name && Number.isFinite(r.listen_count));
    const short=(ts:number)=>new Date(ts*1000).toLocaleDateString($locale,{month:'short',day:'numeric',timeZone:'UTC'});
    weekLabel=short(previous.payload.from_ts)+' – '+short(previous.payload.to_ts-1);
  }
  let chartDate = $state('');
  let chartBusy = $state(false);
  const countries = {br:'Brasil',us:'United States',gb:'United Kingdom',pt:'Portugal',ar:'Argentina',mx:'México',ca:'Canada',au:'Australia',fr:'France',de:'Deutschland',es:'España',in:'India',jp:'日本',kr:'한국'};
  let region = $state('br');
  let chartVersion = 0;
  let playVersion = 0;
  let sleepTimer: number | undefined;
  let sleepUntil = $state(0);
  let origin = $state('');
  let repeatOne = $state(false);
  const popularArtists = $derived.by(() => {
    const map = new Map<string,RemoteTrack>();
    for (const item of discovery) if (item.artist && !map.has(item.artist)) map.set(item.artist,item);
    return [...map.values()].slice(0,12);
  });
  const artistTracks = $derived.by(()=>[...new Map([...discovery,...tracks,...recent].filter(t=>t.artist && t.artist===featured?.artist).map(t=>[t.fileId,t])).values()]);
  async function refreshSaved(remove?:string) {
    saved = new Set(await invoke<string[]>('saved_tracks',{remove:remove||null}));
  }
  async function toggleDownload(item:RemoteTrack) {
    options.close();
    try {
      if (saved.has(item.fileId)) {
        await refreshSaved(item.fileId);
      } else {
        if (pending.has(item.fileId)) return;
        pending = new Map(pending).set(item.fileId,item.filename);
        try {
          await invoke('remote_download',{fileId:item.fileId,sourcePubkeys:item.sources.map(s=>s.pubkey),destinationFolder:null});
          await refreshSaved();
          if (saved.has(item.fileId)) clearPendingDownload(item.fileId);
          else await refreshTransfers();
        } catch(e) {clearPendingDownload(item.fileId);throw e;}
      }
      if (page!=='Search' && !showingLikedMusic && !playlist) await loadLibrary();
    } catch(e) {error=String(e);}
  }
  async function loadChart(code:string) {
    const version=++chartVersion;
    region=code;
    const key='napstr-chart-'+code;
    chart=[];chartBusy=true;chartDate='';
    try {
      let cached;
      try {localStorage.setItem('napstr-region',code);cached=JSON.parse(localStorage.getItem(key)||'null');}catch{}
      if (cached?.feed && Date.now()-cached.at<3600000) {
        chart=cached.feed.results;chartDate=cached.feed.updated;return;
      }
      const {feed}=await invoke<{feed:{results:typeof chart;updated:string}}>('music_chart',{country:code});
      if (version!==chartVersion || !Array.isArray(feed.results)) return;
      chart=feed.results.filter(s=>s.name && s.artistName && /^https:\/\/[a-z0-9-]+\.mzstatic\.com\//.test(s.artworkUrl100));
      chartDate=feed.updated;
      try {localStorage.setItem(key,JSON.stringify({feed:{results:chart,updated:chartDate},at:Date.now()}));}catch{}
    } catch { /* The local catalogue stays usable offline. */ }
    finally {if (version===chartVersion) chartBusy=false;}
  }
  function showOptions(t:RemoteTrack) {
    choice=t;
    options.showModal();
  }
  function addToList(t:RemoteTrack) {
    options.close();
    playlistTrack=t;newName='';playlistDialog.showModal();
  }
  async function showArtist(t:RemoteTrack) {
    options.close();
    featured=t;
    bio=null;
    artistPanel.showModal();
    const details=await artistInfo(t.artist).catch(()=>null);
    if (featured?.artist===t.artist) bio=details;
  }
  function queueNext(t:RemoteTrack) {
    options.close();
    if (!current) {void activateTrack(t,[t]);return;}
    playerQueue.splice(playerIndex+1,0,t);
    if (playMode==='random') playMode='all';
    resetRandomOrder();
    notice=msg('Queue');
  }
  function setSleep(minutes:number) {
    clearTimeout(sleepTimer);
    sleepUntil=minutes ? Date.now()+minutes*60000 : 0;
    if (minutes) sleepTimer=window.setTimeout(()=>{playVersion++; caching=false; audio.pause();sleepUntil=0;}, minutes*60000);
    options.close();
  }
  function shuffle() {
    playMode = playMode==='random'?'all':'random';
    localStorage.setItem('napstrfy-play-mode',playMode);
    resetRandomOrder(); syncSystemMedia();
  }
  function seekQueue(index:number) {
    queuePanel.close();
    playerIndex=index;
    resetRandomOrder();
    void playTrack(playerQueue[index]);
  }

  const musicChips = ['Rock', 'Soundtrack', 'Punk', 'Folk', 'Upbeat'];
  const podcastGenres = ['Comedy', 'News', 'True Crime', 'Society & Culture', 'Technology', 'History', 'Business', 'Science', 'Arts', 'Sports', 'Education', 'Music'];
  const likedMusicKey = 'napstrfy-liked-music';
  const likedPodcastsKey = 'napstrfy-liked-podcasts';
  type AppTab = 'music' | 'podcasts' | 'audiobooks';
  type PlayMode = 'all' | 'random' | 'repeat' | 'once';
  const playModes: Array<{ value: PlayMode; icon: string; label: string }> = [
    { value: 'all', icon: '↻A', label: 'Play all' },
    { value: 'random', icon: '⤨', label: 'Play random' },
    { value: 'repeat', icon: '↻1', label: 'Repeat track' },
    { value: 'once', icon: '▶1', label: 'Play once' }
  ];
  let activeTab = $state<AppTab>('music');
  let platform = $state('');
  const mobile = $derived(platform === 'android' || platform === 'ios');
  let manualPairOpen = $state(true);
  $effect(() => { manualPairOpen = !mobile; });
  let pairingDialog: HTMLDialogElement;
  let status = $state<CompanionStatus>({ streamOnly: false, paired: false, connected: false, desktopName: '', endpointId: '', libraryRevision: 0, error: '' });
  const standalone = $derived(status.endpointId === 'standalone');
  type Page = 'Home' | 'Search' | 'Your Library';
  let page = $state<Page>('Home');
  let pairScreen = $state(false);
  let expanded = $state(false);
  let discovery = $state<RemoteTrack[]>([]);
  let discovering = $state(false);
  let discoveryError = $state('');
  let recent = $state<RemoteTrack[]>([]);

  let playlist = $state('');
  let playlistDialog: HTMLDialogElement;
  let playlistTrack = $state<RemoteTrack | null>(null);
  let newName = $state('');
  type Playlist = {name:string; items:RemoteTrack[]};
  let lists = $state<Playlist[]>([]);
  const picks = $derived.by(() => {
    const artists = new Set([...likedMusic, ...recent].map(t => t.artist.toLowerCase()).filter(Boolean));
    return discovery.filter(t => !t.local && artists.has(t.artist.toLowerCase()));
  });

  async function discover() {
    if (discovering) return;
    discovering = true;
    discoveryError = '';
    try { discovery = await invoke<RemoteTrack[]>('remote_search', {query:''}); }
    catch (e) { discoveryError = String(e); }
    finally { discovering = false; }
  }

  async function navigate(to: Page, term = '') {
    expanded=false;
    activeTab = 'music';
    page = to;
    playlist = '';
    query = term;
    showingLikedMusic = false;
    window.scrollTo(0,0);
    if (to === 'Search' && !term) {
      musicViewVersion++;
      tracks = [];
      total = 0;
      loading = loadingMore = searchingNetwork = false;
      await tick();
      document.querySelector<HTMLInputElement>('.search-area input')?.focus();
    } else if (term) await searchTracks(term);
    else await loadLibrary();
  }

  function openList(list: Playlist) {
    musicViewVersion++;
    playlist = list.name;
    showingLikedMusic = loading = loadingMore = searchingNetwork = false;
    tracks = [...list.items];
    total = tracks.length;
    void refreshTrackAvailability(tracks);
  }

  function changeList(name: string) {
    if (!playlistTrack || !name) return;
    const track = playlistTrack;
    let list = lists.find(l => l.name === name);
    if (!list) {
      list = {name,items:[track]};
      lists = [...lists,list];
    } else if (list.items.some(t => t.fileId === track.fileId)) {
      list.items = list.items.filter(t => t.fileId !== track.fileId);
    } else list.items.push(track);
    saveLikes('napstr-lists',lists);
    if (playlist === name) openList(list);
    playlistDialog.close();
  }

  let statusLoading = $state(true);
  let statusPending = $state(false);
  let pairingCode = $state('');
  let pairing = $state(false);
  let scanning = $state(false);
  let cameraPermissionDenied = $state(false);
  let error = $state<string | Message>('');
  let notice = $state<string | Message>('');
  $effect(() => {
    if (!notice) return;
    const timer = window.setTimeout(() => { notice = ''; }, 10_000);
    return () => window.clearTimeout(timer);
  });
  $effect(() => {
    // Pairing errors can contain a camera-permission action; keep those visible.
    if (!error || (!status.paired && activeTab !== 'podcasts')) return;
    const timer = window.setTimeout(() => { error = ''; }, 10_000);
    return () => window.clearTimeout(timer);
  });
  let query = $state('');
  let tracks = $state<RemoteTrack[]>([]);
  let likedMusic = $state<RemoteTrack[]>([]);
  let showingLikedMusic = $state(false);
  let total = $state(0);
  let loading = $state(false);
  let loadingMore = $state(false);
  let searchingNetwork = $state(false);
  let musicViewVersion = 0;
  let loadedLibraryRevision = 0;
  let silentLibraryRefresh = false;
  let cacheReconciliationKey = '';
  let cacheReconciliationPending = false;
  let selected = $state<RemoteTrack | null>(null);
  let current = $state<RemoteTrack | null>(null);
  let playerQueue = $state<RemoteTrack[]>([]);
  let playerQueueLibraryVisible = true;
  let playerIndex = $state(-1);
  let playMode = $state<PlayMode>('all');
  let randomHistory = $state<number[]>([]);
  let randomHistoryIndex = $state(-1);
  let randomUpcoming = $state(-1);
  let playing = $state(false);
  let caching = $state(false);
  let currentTime = $state(0);
  let duration = $state(0);
  let durationHint = $state(0);
  const displayedDuration = $derived(duration || durationHint);
  const canSeek = $derived(duration > 0 && !caching);
  let volume = $state(0.85);
  let pending = $state(new Map<string, string>());
  let pendingAudiobooks = $state(new Map<string, string>());
  let transfers = $state<RemoteTransfer[]>([]);
  let audiobookQuery = $state('');
  let audiobooks = $state<RemoteAudiobookSummary[]>([]);
  let audiobookTotal = $state(0);
  let selectedAudiobook = $state<RemoteAudiobook | null>(null);
  let audiobookLoading = $state(false);
  let podcastQuery = $state('');
  let podcastFeeds = $state<PodcastFeed[]>([]);
  let likedPodcasts = $state<PodcastFeed[]>([]);
  let showingLikedPodcasts = $state(false);
  let podcastGenre = $state('');
  let selectedPodcast = $state<PodcastFeed | null>(null);
  let podcastEpisodes = $state<PodcastEpisode[]>([]);
  let podcastHistory = $state<PodcastEpisode[]>([]);
  let podcastDownloads = $state<PodcastDownload[]>([]);
  let podcastLoading = $state(false);
  let podcastViewVersion = 0;
  let currentPodcast = $state<PodcastEpisode | null>(null);
  let currentPodcastFeed = $state<PodcastFeed | null>(null);
  let activeMedia = $state<'music' | 'podcast'>('music');
  const playerLiked = $derived(activeMedia === 'music'
    ? Boolean(current && isTrackLiked(current))
    : Boolean(currentPodcastFeed && isPodcastLiked(currentPodcastFeed)));
  const playerLikeTitle = $derived(activeMedia === 'music' ? current && title(current) : currentPodcastFeed?.title);
  let audio: HTMLAudioElement;
  let playbackSource = '';
  let lastSystemMetadata = '';
  let lastSystemPosition = '';
  let lastSystemState = '';
  let lastAndroidState = '';
  const mediaUpdates = rateLimitedTask(publishSystemMedia);
  const timing = durationMonitor((value) => {
    // This callback only changes UI state. System publishing runs independently.
    duration = value;
  });

  function resetPlaybackTiming() {
    timing.stop();
    playbackSource = '';
    duration = 0;
    durationHint = 0;
    currentTime = 0;
  }

  function setPlaybackSource(url: string, hint = 0) {
    resetPlaybackTiming();
    durationHint = validDuration(hint);
    audio.src = url;
    playbackSource = audio.src;
    const source = playbackSource;
    timing.start(() => audio.currentSrc === source ? audio.duration : 0);
  }

  function updatePlaybackPosition() {
    if (!playbackSource || audio.currentSrc !== playbackSource) return;
    currentTime = safePosition(audio.currentTime);
    syncSystemMedia();
  }
  let currentArtwork = $state('');
  const playerArtwork = $derived(activeMedia === 'podcast' ? currentPodcast?.image || '' : current ? currentArtwork : '');

  type AndroidMediaBridge = {
    update(payload: string): void;
    clear(): void;
  };

  function androidMediaBridge(): AndroidMediaBridge | undefined {
    return (window as Window & { NapstrfyMedia?: AndroidMediaBridge }).NapstrfyMedia;
  }

  function title(track: RemoteTrack) {
    return track.title || track.filename;
  }

  function artist(track: RemoteTrack) {
    return track.artist || $t('Unknown artist');
  }

  function isStoredTrack(value: unknown): value is RemoteTrack {
    if (!value || typeof value !== 'object') return false;
    const item = value as Partial<RemoteTrack>;
    return typeof item.fileId === 'string' && item.fileId.length <= 128 &&
      typeof item.filename === 'string' && item.filename.length <= 500 &&
      typeof item.title === 'string' && typeof item.artist === 'string' &&
      typeof item.album === 'string' && typeof item.format === 'string' &&
      typeof item.mime === 'string' && typeof item.size === 'number' &&
      typeof item.tags === 'string' && typeof item.local === 'boolean' &&
      Array.isArray(item.sources);
  }

  function isStoredPodcast(value: unknown): value is PodcastFeed {
    if (!value || typeof value !== 'object') return false;
    const item = value as Partial<PodcastFeed>;
    return typeof item.id === 'number' && Number.isFinite(item.id) &&
      typeof item.title === 'string' && item.title.length <= 500 &&
      typeof item.author === 'string' && typeof item.description === 'string' &&
      typeof item.feedUrl === 'string' && typeof item.image === 'string' &&
      typeof item.language === 'string' && typeof item.episodeCount === 'number';
  }

  function saveLikes(key: string, value: unknown) {
    try {
      window.localStorage.setItem(key, JSON.stringify(value));
    } catch {
      error = msg("Napstrfy could not save that favourite on this device.");
    }
  }

  function isTrackLiked(track: RemoteTrack) {
    return likedMusic.some((item) => item.fileId === track.fileId);
  }

  function toggleTrackLike(track: RemoteTrack) {
    likedMusic = isTrackLiked(track)
      ? likedMusic.filter((item) => item.fileId !== track.fileId)
      : [track, ...likedMusic.filter((item) => item.fileId !== track.fileId)].slice(0, 1000);
    saveLikes(likedMusicKey, likedMusic);
    if (showingLikedMusic) {
      tracks = [...likedMusic];
      total = tracks.length;
      if (!tracks.some((item) => item.fileId === selected?.fileId)) selected = tracks[0] ?? null;
    }
  }

  function isPodcastLiked(feed: PodcastFeed) {
    return likedPodcasts.some((item) => item.id === feed.id);
  }

  function togglePodcastLike(feed: PodcastFeed) {
    likedPodcasts = isPodcastLiked(feed)
      ? likedPodcasts.filter((item) => item.id !== feed.id)
      : [feed, ...likedPodcasts.filter((item) => item.id !== feed.id)].slice(0, 500);
    saveLikes(likedPodcastsKey, likedPodcasts);
    if (showingLikedPodcasts) podcastFeeds = [...likedPodcasts];
  }

  function usePodcastArtwork(event: Event, fallback: string) {
    const image = event.currentTarget as HTMLImageElement;
    if (fallback && image.getAttribute('src') !== fallback) {
      image.src = fallback;
    } else {
      image.remove();
    }
  }

  function showLikedTracks() {
    musicViewVersion += 1;
    searchingNetwork = false;
    showingLikedMusic = !showingLikedMusic;
    if (!showingLikedMusic) {
      void searchTracks(query);
      return;
    }
    loading = false;
    loadingMore = false;
    tracks = [...likedMusic];
    total = tracks.length;
    selected = tracks[0] ?? null;
  }

  function playModeDetails() {
    return playModes.find((mode) => mode.value === playMode) ?? playModes[0];
  }

  function randomIndexExcept(currentIndex: number) {
    if (playerQueue.length < 2) return -1;
    const candidate = Math.floor(Math.random() * (playerQueue.length - 1));
    return candidate >= currentIndex ? candidate + 1 : candidate;
  }

  function resetRandomOrder() {
    randomHistory = playerIndex >= 0 ? [playerIndex] : [];
    randomHistoryIndex = randomHistory.length - 1;
    randomUpcoming = randomIndexExcept(playerIndex);
  }

  function cyclePlayMode() {
    const index = playModes.findIndex((mode) => mode.value === playMode);
    playMode = playModes[(index + 1) % playModes.length].value;
    window.localStorage.setItem('napstrfy-play-mode', playMode);
    if (playMode === 'random') resetRandomOrder();
    syncSystemMedia();
  }

  function readableSize(size: number) {
    if (size < 1024 * 1024) return `${Math.max(1, Math.round(size / 1024))} KB`;
    return `${(size / 1024 / 1024).toFixed(size >= 10 * 1024 * 1024 ? 0 : 1)} MB`;
  }

  function clock(seconds: number) {
    if (!Number.isFinite(seconds)) return '0:00';
    const whole = Math.max(0, Math.floor(seconds));
    return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, '0')}`;
  }

  async function refreshStatus(showError = false, syncLibrary = true) {
    if (statusPending) return;
    statusPending = true;
    try {
      const wasConnected = status.connected;
      status = await invoke<CompanionStatus>('companion_status');
      if (showError && status.error) error = status.error;
      if (status.connected) {
        void reconcileAudioCache();
        if (syncLibrary && (!wasConnected || (status.libraryRevision > 0
          && loadedLibraryRevision > 0 && status.libraryRevision !== loadedLibraryRevision))) {
          void refreshLibrarySilently(status.libraryRevision);
        }
      }
    } catch (nextError) {
      if (showError) error = String(nextError);
    } finally {
      statusLoading = false;
      statusPending = false;
    }
  }

  async function loadCachedLibrary() {
    try {
      const offline = await invoke<LibraryPage & { paired: boolean; desktopName: string; streamOnly: boolean }>('cached_library');
      if (offline.paired) {
        status = { ...status, paired: true, desktopName: offline.desktopName, streamOnly: offline.streamOnly };
      }
      tracks = offline.tracks;
      total = offline.total;
      if (!selected || !tracks.some((track) => track.fileId === selected?.fileId)) selected = tracks[0] ?? null;
    } catch {
      // A damaged cache must never prevent pairing or normal online use.
    }
  }

  async function reconcileAudioCache() {
    if (!status.connected || cacheReconciliationPending) return;
    const key = `${status.endpointId}:${status.libraryRevision}`;
    if (cacheReconciliationKey === key) return;
    cacheReconciliationPending = true;
    try {
      const complete = await invoke<boolean>('reconcile_audio_cache', {
        protectedFileIds: playing && activeMedia === 'music' && current ? [current.fileId] : []
      });
      if (complete) cacheReconciliationKey = key;
    } catch (nextError) {
      // Older Napstr versions do not implement cache reconciliation. Preserve
      // every offline file and avoid repeatedly asking during this session.
      if (/invalid Napstrfy request|unexpected response/i.test(String(nextError))) {
        cacheReconciliationKey = key;
      }
    } finally {
      cacheReconciliationPending = false;
    }
  }

  async function reconnect() {
    await refreshStatus(true, false);
    if (status.connected) await loadLibrary();
  }

  async function pair(code = pairingCode) {
    if (!code.trim() || pairing) return;
    pairing = true;
    error = '';
    try {
      const device = ({ android: 'Android', ios: 'iPhone or iPad', windows: 'Windows', macos: 'Mac', linux: 'Linux' } as Record<string, string>)[platform] || 'this device';
      const desktop = await invoke<string>('pair_desktop', { code: code.trim(), deviceName: `Napstrfy on ${device}` });
      if (standalone) { location.reload(); return; }
      pairingCode = '';
      notice = msg("Connected to {p0}", { p0: desktop });
      await refreshStatus();
      await loadLibrary();
    } catch (nextError) {
      error = String(nextError);
    } finally {
      pairing = false;
    }
  }

  async function scanCode() {
    if (!mobile || scanning || pairing) return;
    error = '';
    cameraPermissionDenied = false;
    scanning = true;
    try {
      let permission = await checkPermissions();
      if (permission !== 'granted') permission = await requestPermissions();
      if (permission !== 'granted') {
        cameraPermissionDenied = true;
        error = msg("Camera access is required to scan the Napstr pairing code.");
        return;
      }

      const result = await scan({
        cameraDirection: 'back',
        formats: [Format.QRCode],
        windowed: false
      });
      pairingCode = result.content;
      await pair(result.content);
    } catch (nextError) {
      const message = String(nextError);
      if (!/cancel/i.test(message)) {
        cameraPermissionDenied = /permission/i.test(message);
        error = cameraPermissionDenied
          ? msg("Camera access is required to scan the Napstr pairing code.")
          : msg("Could not open the QR scanner: {p0}", { p0: message });
      }
    } finally {
      scanning = false;
    }
  }

  async function showCameraSettings() {
    try {
      await openAppSettings();
    } catch (nextError) {
      error = msg("Could not open app settings: {p0}", { p0: String(nextError) });
    }
  }

  async function forgetDesktop() {
    try {
      await invoke('forget_desktop');
      musicViewVersion += 1;
      loading = loadingMore = searchingNetwork = false;
      audio?.pause();
      resetPlaybackTiming();
      mediaUpdates.cancel();
      lastSystemMetadata = lastSystemPosition = lastSystemState = lastAndroidState = '';
      status = { streamOnly: false, paired: false, connected: false, desktopName: '', endpointId: '', libraryRevision: 0, error: '' };
      tracks = [];
      current = null;
      currentPodcast = null;
      playerQueue = [];
      activeTab = 'music';
      androidMediaBridge()?.clear();
      if ('mediaSession' in navigator) {
        navigator.mediaSession.metadata = null;
        navigator.mediaSession.playbackState = 'none';
      }
      pairingDialog.close();
      if (platform === 'android') location.reload();
    } catch (nextError) {
      pairingDialog.close();
      error = String(nextError);
    }
  }

  function showPairing() {
    if (!standalone && !status.paired) { activeTab = 'music'; return; }
    pairingDialog.showModal();
  }

  async function loadLibrary(append = false) {
    if ((!standalone && !status.paired) || (append && (loading || loadingMore))) return;
    const viewVersion = ++musicViewVersion;
    searchingNetwork = false;
    if (!append) loadingMore = false;
    showingLikedMusic = false;
    append ? (loadingMore = true) : (loading = true);
    error = '';
    try {
      const page = await invoke<LibraryPage>('remote_library', {
        query: query.trim(),
        offset: append ? tracks.length : 0,
        limit: 100
      });
      if (viewVersion !== musicViewVersion) return;
      tracks = append ? [...tracks, ...page.tracks] : page.tracks;
      total = page.total;
      loadedLibraryRevision = status.libraryRevision;
      if (!selected || !tracks.some((track) => track.fileId === selected?.fileId)) selected = tracks[0] ?? null;
    } catch (nextError) {
      if (viewVersion === musicViewVersion) error = String(nextError);
    } finally {
      if (viewVersion === musicViewVersion) {
        loading = false;
        loadingMore = false;
      }
    }
  }

  async function refreshLibrarySilently(revision: number) {
    if (silentLibraryRefresh || loading || loadingMore || !status.connected) return;
    silentLibraryRefresh = true;
    const viewVersion = musicViewVersion;
    try {
      if (showingLikedMusic || playlist || query.trim() || (standalone && page === 'Search')) {
        await refreshTrackAvailability(tracks);
        if (viewVersion === musicViewVersion) loadedLibraryRevision = revision;
        return;
      }
      const result = await invoke<LibraryPage>('remote_library', { query: '', offset: 0, limit: 100 });
      if (viewVersion !== musicViewVersion) return;
      tracks = result.tracks;
      total = result.total;
      loadedLibraryRevision = revision;
      if (!selected || !tracks.some((track) => track.fileId === selected?.fileId)) selected = tracks[0] ?? null;
    } catch {
      // Keep the current list visible and retry after the next status check.
    } finally {
      silentLibraryRefresh = false;
    }
  }

  async function searchTracks(nextQuery = query) {
    query = nextQuery;
    showingLikedMusic = false;
    if (!query.trim()) return standalone && page === 'Search' ? navigate('Search') : loadLibrary();
    const viewVersion = ++musicViewVersion;
    const searchQuery = query.trim();
    loading = true;
    loadingMore = false;
    searchingNetwork = !status.streamOnly;
    tracks = [];
    total = 0;
    selected = null;
    error = '';
    const mergeResults = (results: RemoteTrack[]) => {
      if (viewVersion !== musicViewVersion) return;
      const merged = new Map(tracks.map((track) => [track.fileId, track]));
      for (const track of results) {
        // A network response must not downgrade a track already on the host.
        if (!merged.get(track.fileId)?.local || track.local) merged.set(track.fileId, track);
      }
      tracks = [...merged.values()].sort((left, right) => Number(right.local) - Number(left.local));
      total = tracks.length;
      selected = tracks.find((track) => track.fileId === selected?.fileId) ?? tracks[0] ?? null;
    };
    const failed = (nextError: unknown) => {
      if (viewVersion === musicViewVersion) error = String(nextError);
    };
    // Separate Iroh requests let host-library results arrive without waiting
    // for Nostr. Both use existing endpoints, including on older hosts.
    const localSearch = invoke<LibraryPage>('remote_library', { query: searchQuery, offset: 0, limit: 200 })
      .then((page) => mergeResults(page.tracks))
      .catch(failed)
      .finally(() => { if (viewVersion === musicViewVersion) loading = false; });
    const networkSearch = searchingNetwork
      ? invoke<RemoteTrack[]>('remote_search', { query: searchQuery })
        .then(async (results) => {
          mergeResults(results);
          if (viewVersion === musicViewVersion) {
            // A host download can finish after the search began. Check hashes,
            // since the publisher's title/filename may differ from local tags.
            await refreshTrackAvailability(results).catch(() => {});
          }
        })
        .catch(failed)
        .finally(() => { if (viewVersion === musicViewVersion) searchingNetwork = false; })
      : Promise.resolve();
    await Promise.all([localSearch, networkSearch]);
  }

  async function showAudiobooks() {
    activeTab = 'audiobooks';
    if (audiobooks.length === 0) await loadAudiobooks();
  }

  async function loadAudiobooks() {
    if (!status.connected || audiobookLoading) return;
    audiobookLoading = true;
    selectedAudiobook = null;
    error = '';
    try {
      const page = await invoke<AudiobookLibraryPage>('remote_audiobook_library', {
        query: audiobookQuery.trim(), offset: 0, limit: 100
      });
      audiobooks = page.audiobooks;
      audiobookTotal = page.total;
    } catch (nextError) {
      error = String(nextError);
    } finally {
      audiobookLoading = false;
    }
  }

  async function openAudiobook(book: RemoteAudiobookSummary) {
    if (audiobookLoading) return;
    audiobookLoading = true;
    error = '';
    try {
      selectedAudiobook = await invoke<RemoteAudiobook>('remote_audiobook', { audiobookId: book.audiobookId });
    } catch (nextError) {
      error = String(nextError);
    } finally {
      audiobookLoading = false;
    }
  }

  async function activateAudiobookChapter(book: RemoteAudiobook, track: RemoteTrack) {
    activeMedia = 'music';
    selected = track;
    if (!track.local) {
      await requestDownload(track, audiobookDestinationFolder(book), book.audiobookId);
      return;
    }
    playerQueue = book.chapters.filter((chapter) => chapter.local);
    playerQueueLibraryVisible = false;
    playerIndex = playerQueue.findIndex((chapter) => chapter.fileId === track.fileId);
    resetRandomOrder();
    await playTrack(track);
  }

  async function activateTrack(track: RemoteTrack, queueSource = tracks) {
    origin=playlist || (showingLikedMusic ? $t('Liked music') : query || $t(page));
    activeMedia = 'music';
    selected = track;
    if (!standalone && !track.local) {
      await requestDownload(track);
      return;
    }
    const queue = queueSource.filter((item) => standalone || item.local);
    if (!queue.some(t => t.fileId === track.fileId)) queue.unshift(track);
    playerQueue = queue;
    playerQueueLibraryVisible = true;
    playerIndex = queue.findIndex((item) => item.fileId === track.fileId);
    resetRandomOrder();
    await playTrack(track);
  }

  async function playTrack(track: RemoteTrack, libraryVisible = playerQueueLibraryVisible) {
    if (caching && !standalone) return;
    const version=++playVersion;
    retryTrack=false;
    caching = true;
    resetPlaybackTiming();
    error = '';
    current = track;
    activeMedia = 'music';
    try {
      audio?.pause();
      const cached = await invoke<CachedAudio>('cache_remote_audio', { track, libraryVisible });
      if (version!==playVersion) return;
      current = cached.track;
      await tick();
      if (version!==playVersion) return;
      setPlaybackSource(cached.url);
      audio.volume = volume;
      await audio.play();
      if (version!==playVersion) return;
      playing = true;
      if (standalone) {
        recent = [cached.track,...recent.filter(t => t.fileId !== cached.track.fileId)].slice(0,20);
        saveLikes('napstr-recent', recent);
      }
      const nextIndex = playMode === 'random'
        ? randomUpcoming
        : playerQueue.length > 1
          ? (playerIndex + 1) % playerQueue.length
          : -1;
      const next = nextIndex >= 0 ? playerQueue[nextIndex] : undefined;
      if (!standalone && next?.local) {
        void invoke('prefetch_remote_audio', {
          afterFileId: cached.track.fileId,
          track: next,
          libraryVisible
        });
      }
    } catch (nextError) {
      if (version!==playVersion) return;
      retryTrack=true;
      playing = false;
      error = msg("Could not play {p0}: {p1}", { p0: title(track), p1: String(nextError) });
    } finally {
      if (version===playVersion) {caching = false; syncSystemMedia();}
    }
  }

  function audiobookDestinationFolder(book: RemoteAudiobook) {
    const title = book.title
      .replace(/[\x00-\x1f/\\:*?"<>|]/g, '_')
      .replace(/^[.\s]+|[.\s]+$/g, '')
      .slice(0, 86) || 'Audiobook';
    return `${title} [${book.audiobookId.slice(0, 8)}]`;
  }

  async function refreshTrackAvailability(candidates: RemoteTrack[]) {
    const viewVersion = musicViewVersion;
    const endpointId = status.endpointId;
    const ids = [...new Set(candidates.filter((track) => !track.local).map((track) => track.fileId))];
    const available = new Set<string>();
    for (let offset = 0; offset < ids.length; offset += 200) {
      const batch = ids.slice(offset, offset + 200);
      const confirmed = await invoke<string[]>('remote_available', { fileIds: batch });
      for (const fileId of confirmed) if (batch.includes(fileId)) available.add(fileId);
    }
    if (viewVersion !== musicViewVersion || endpointId !== status.endpointId) return new Set<string>();
    const promote = (track: RemoteTrack) => available.has(track.fileId) ? { ...track, local: true } : track;
    tracks = tracks.map(promote);
    if (selected) selected = promote(selected);
    if (selectedAudiobook) selectedAudiobook = { ...selectedAudiobook, chapters: selectedAudiobook.chapters.map(promote) };
    if (likedMusic.some((track) => !track.local && available.has(track.fileId))) {
      likedMusic = likedMusic.map(promote);
      saveLikes(likedMusicKey, likedMusic);
    }
    return available;
  }

  function clearPendingDownload(fileId: string) {
    const next = new Map(pending);
    next.delete(fileId);
    pending = next;
    const nextAudiobooks = new Map(pendingAudiobooks);
    nextAudiobooks.delete(fileId);
    pendingAudiobooks = nextAudiobooks;
  }

  async function playIfAvailable(track: RemoteTrack, audiobookId: string | null) {
    const available = await refreshTrackAvailability([track]).catch(() => new Set<string>());
    if (!available.has(track.fileId)) return false;
    clearPendingDownload(track.fileId);
    if (activeMedia === 'music' && selected?.fileId === track.fileId) {
      const local = { ...track, local: true };
      if (audiobookId && selectedAudiobook?.audiobookId === audiobookId) {
        await activateAudiobookChapter(selectedAudiobook, local);
      } else if (!audiobookId) {
        await activateTrack(local);
      }
    }
    return true;
  }

  async function requestDownload(
    track: RemoteTrack,
    destinationFolder: string | null = null,
    audiobookId: string | null = null
  ) {
    if (status.streamOnly) {
      error = msg("This pairing is read only. It cannot ask Napstr to download songs.");
      return;
    }
    if (pending.has(track.fileId)) return;
    pending = new Map(pending).set(track.fileId, track.filename);
    if (audiobookId) pendingAudiobooks = new Map(pendingAudiobooks).set(track.fileId, audiobookId);
    error = '';
    try {
      if (await playIfAvailable(track, audiobookId)) return;
      await invoke<string>('remote_download', {
        fileId: track.fileId,
        sourcePubkeys: track.sources.map((source) => source.pubkey),
        destinationFolder
      });
      notice = msg("Napstr is downloading {p0} over Tor", { p0: title(track) });
      await refreshTransfers();
    } catch (nextError) {
      // Close the race where the host finished between our check and request.
      if (await playIfAvailable(track, audiobookId)) return;
      clearPendingDownload(track.fileId);
      error = String(nextError);
    }
  }

  let polling = false;
  async function refreshTransfers() {
    if (!status.connected || status.streamOnly || pending.size === 0 || polling) return;
    polling = true;
    try {
      transfers = await invoke<RemoteTransfer[]>('remote_transfers');
      for (const fileId of [...pending]) {
        const [pendingFileId, pendingFilename] = fileId;
        const transfer = transfers.find((item) => item.fileId === pendingFileId);
        if (transfer && /failed|cancel/i.test(transfer.status)) {
          const next = new Map(pending);
          next.delete(pendingFileId);
          pending = next;
          const nextAudiobooks = new Map(pendingAudiobooks);
          nextAudiobooks.delete(pendingFileId);
          pendingAudiobooks = nextAudiobooks;
          error = msg("{p0}: {p1}", { p0: transfer.filename, p1: transfer.status });
          continue;
        }
        if (standalone && transfer?.status !== 'Complete') continue;
        if (transfer && transfer.progress < 100 && !/complete|verified/i.test(transfer.status)) continue;
        const original = tracks.find((item) => item.fileId === pendingFileId)
          ?? selectedAudiobook?.chapters.find((item) => item.fileId === pendingFileId);
        const audiobookId = pendingAudiobooks.get(pendingFileId);
        let local: RemoteTrack | undefined;
        if (standalone && transfer?.status === 'Complete') {
          await refreshSaved();
          const page = await invoke<LibraryPage>('remote_library', {query: '',offset:0,limit:200});
          local = page.tracks.find(t => t.fileId === pendingFileId);
          if (!local) {
            for (let offset = 200; !local && offset < page.total; offset += 200) {
              const found = await invoke<LibraryPage>('remote_library', {query: '',offset,limit:200});
              local = found.tracks.find(t => t.fileId === pendingFileId);
            }
          }
          if (local) {
            const completed = local;
            const update = (t: RemoteTrack) => t.fileId === pendingFileId ? completed : t;
            discovery = discovery.map(update);
            lists = lists.map(l => ({...l, items:l.items.map(update)}));
            saveLikes('napstr-lists',lists);
          }
          if (page.tracks.length && !playlist && !query && !showingLikedMusic && activeTab === 'music') {
            tracks = page.tracks;
            total = page.total;
          }
        } else if (audiobookId) {
          const refreshed = await invoke<RemoteAudiobook>('remote_audiobook', { audiobookId });
          local = refreshed.chapters.find((item) => item.fileId === pendingFileId && item.local);
          if (selectedAudiobook?.audiobookId === audiobookId) selectedAudiobook = refreshed;
        } else {
          const available = original ? await refreshTrackAvailability([original]).catch(() => null) : null;
          if (original && (original.local || available?.has(pendingFileId))) {
            local = { ...original, local: true };
          } else if (!available) {
            // Retain compatibility with hosts predating hash availability.
            const page = await invoke<LibraryPage>('remote_library', { query: original?.filename || transfer?.filename || pendingFilename, offset: 0, limit: 20 });
            local = page.tracks.find((item) => item.fileId === pendingFileId);
          }
        }
        if (!local) continue;
        tracks = tracks.map((item) => item.fileId === pendingFileId ? local : item);
        if (selectedAudiobook) selectedAudiobook = {
          ...selectedAudiobook,
          chapters: selectedAudiobook.chapters.map((chapter) => chapter.fileId === pendingFileId ? local : chapter)
        };
        if (likedMusic.some((item) => item.fileId === pendingFileId)) {
          likedMusic = likedMusic.map((item) => item.fileId === pendingFileId ? local : item);
          saveLikes(likedMusicKey, likedMusic);
        }
        if (selected?.fileId === pendingFileId) selected = local;
        const next = new Map(pending);
        next.delete(pendingFileId);
        pending = next;
        const nextAudiobooks = new Map(pendingAudiobooks);
        nextAudiobooks.delete(pendingFileId);
        pendingAudiobooks = nextAudiobooks;
        notice = msg("{p0} is ready to play", { p0: title(local) });

      }
    } catch { /* the next foreground poll retries */ } finally { polling = false; }
  }

  function togglePlayer() {
    if (standalone && retryTrack && current && activeMedia==='music' && !caching) {
      void playTrack(current);return;
    }
    if (standalone && caching && current && activeMedia==='music') {
      playVersion++; caching=false; audio.pause();current=null;expanded=false;syncSystemMedia();return;
    }
    if ((!current && !currentPodcast) || caching) return;
    if (audio.paused) audio.play().catch((nextError) => (error = String(nextError)));
    else audio.pause();
  }

  function syncSystemMedia() {
    mediaUpdates.request();
  }

  function publishSystemMedia() {
    const bridge = androidMediaBridge();
    const media = activeMedia === 'podcast' ? currentPodcast : current;
    if (!media || caching) return;
    const metadata = {
      title: activeMedia === 'podcast' ? currentPodcast?.title : current ? title(current) : '',
      artist: activeMedia === 'podcast' ? currentPodcast?.feedTitle : current ? artist(current) : '',
      labels: { previous: $t('Previous track'), rewind: $t('Back 15 seconds'), play: $t('Play'), pause: $t('Pause'), forward: $t('Forward 15 seconds'), next: $t('Next track'), channel: $t('Media playback') },
      canSeek,
      playing,
      position: safePosition(currentTime, duration || undefined),
      duration: validDuration(duration),
      canPrevious: activeMedia === 'music' && playerQueue.length > 1 && (playMode !== 'random' || randomHistoryIndex > 0),
      canNext: activeMedia === 'music' && playerQueue.length > 1
    };
    if (bridge) {
      const payload = JSON.stringify(metadata);
      if (payload !== lastAndroidState) {
        lastAndroidState = payload;
        bridge.update(payload);
      }
    } else if ('mediaSession' in navigator) {
      const session = navigator.mediaSession;
      try {
        // An estimate is for display only. Do not publish unknown or invalid
        // timing through WebKit's native desktop media conversions.
        if (!metadata.duration) {
          if (lastSystemPosition) {
            lastSystemPosition = '';
            lastSystemMetadata = '';
            lastSystemState = '';
            session.setPositionState();
            session.metadata = null;
            session.playbackState = 'none';
          }
          return;
        }
        const position = { duration: metadata.duration, playbackRate: 1, position: metadata.position };
        const positionKey = JSON.stringify(position);
        if (positionKey !== lastSystemPosition) {
          session.setPositionState(position);
          lastSystemPosition = positionKey;
        }
        const key = JSON.stringify([activeMedia, playbackSource, metadata.title, metadata.artist]);
        if (key !== lastSystemMetadata && 'MediaMetadata' in window) {
          session.metadata = new MediaMetadata({ title: metadata.title, artist: metadata.artist });
          lastSystemMetadata = key;
        }
        const state = playing ? 'playing' : 'paused';
        if (state !== lastSystemState) {
          session.playbackState = state;
          lastSystemState = state;
        }
      } catch { /* Some webviews expose only part of Media Session. */ }
    }
  }

  function setupMediaSession() {
    if (androidMediaBridge() || !('mediaSession' in navigator)) return () => {};
    const handlers: Array<[MediaSessionAction, MediaSessionActionHandler]> = [
      ['play', () => { if (audio?.paused) togglePlayer(); }],
      ['pause', () => audio?.pause()],
      ['previoustrack', () => { void moveTrack(-1); }],
      ['nexttrack', () => { void moveTrack(1); }],
      ['seekto', (event) => { if (event.seekTime !== undefined) seek(event.seekTime); }],
      ['seekbackward', (event) => skipSeconds(-(event.seekOffset ?? 15))],
      ['seekforward', (event) => skipSeconds(event.seekOffset ?? 15)]
    ];
    const registered: MediaSessionAction[] = [];
    for (const [action, handler] of handlers) {
      try {
        navigator.mediaSession.setActionHandler(action, handler);
        registered.push(action);
      } catch { /* Unsupported actions must not prevent playback. */ }
    }
    return () => {
      for (const action of registered) navigator.mediaSession.setActionHandler(action, null);
    };
  }

  function handleKeyboard(event: KeyboardEvent) {
    if (event.defaultPrevented || event.isComposing || pairingDialog?.open) return;
    if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'f') {
      const search = document.querySelector<HTMLInputElement>('.search-area input');
      if (search) { event.preventDefault(); search.focus(); search.select(); }
      return;
    }
    if (event.ctrlKey || event.metaKey || event.altKey || event.shiftKey || event.repeat) return;
    if (event.target instanceof HTMLElement && event.target.closest('input, textarea, select, button, a, summary, [contenteditable="true"]')) return;
    if (!current && !currentPodcast) return;
    if (event.code === 'Space') { event.preventDefault(); togglePlayer(); }
    else if (event.key === 'ArrowLeft') { event.preventDefault(); skipSeconds(-15); }
    else if (event.key === 'ArrowRight') { event.preventDefault(); skipSeconds(15); }
  }

  function handleSystemMediaAction(event: Event) {
    const action = (event as CustomEvent<string>).detail;
    if (!audio) return;
    if (action === 'play') {
      if (audio.paused) audio.play().catch((nextError) => (error = String(nextError)));
    } else if (action === 'pause') {
      if (!audio.paused) audio.pause();
    } else if (action === 'previous') {
      void moveTrack(-1);
    } else if (action === 'next') {
      void moveTrack(1);
    } else if (action === 'rewind') {
      skipSeconds(-15);
    } else if (action === 'forward') {
      skipSeconds(15);
    } else if (action.startsWith('seek:')) {
      const milliseconds = Number(action.slice(5));
      if (Number.isFinite(milliseconds)) seek(milliseconds / 1000);
    }
  }

  function seek(value: number) {
    if (!audio || !canSeek || !playbackSource || audio.currentSrc !== playbackSource || !Number.isFinite(value)) return;
    const target = safePosition(value, duration);
    audio.currentTime = target;
    currentTime = target;
    syncSystemMedia();
  }

  function skipSeconds(offset: number) {
    if (audio) seek(audio.currentTime + offset);
  }

  function setVolume(value: number) {
    volume = value;
    if (audio) audio.volume = value;
  }

  async function moveTrack(direction: -1 | 1) {
    if (activeMedia !== 'music' || playerQueue.length < 2) return;
    let next: number;
    if (playMode === 'random') {
      if (direction === -1) {
        if (randomHistoryIndex <= 0) return;
        randomHistoryIndex -= 1;
        next = randomHistory[randomHistoryIndex];
        randomUpcoming = randomHistory[randomHistoryIndex + 1] ?? randomIndexExcept(next);
      } else if (randomHistoryIndex + 1 < randomHistory.length) {
        randomHistoryIndex += 1;
        next = randomHistory[randomHistoryIndex];
        randomUpcoming = randomHistory[randomHistoryIndex + 1] ?? randomIndexExcept(next);
      } else {
        next = randomUpcoming >= 0 ? randomUpcoming : randomIndexExcept(playerIndex);
        if (next < 0) return;
        randomHistory = [...randomHistory.slice(0, randomHistoryIndex + 1), next].slice(-100);
        randomHistoryIndex = randomHistory.length - 1;
        randomUpcoming = randomIndexExcept(next);
      }
    } else {
      next = (playerIndex + direction + playerQueue.length) % playerQueue.length;
    }
    playerIndex = next;
    selected = playerQueue[next];
    await playTrack(playerQueue[next]);
  }

  function handleTrackEnded() {
    playing = false;
    syncSystemMedia();
    if (activeMedia !== 'music') return;
    if (!standalone && playMode === 'once') return;
    if (standalone ? repeatOne : playMode === 'repeat') {
      audio.currentTime = 0;
      audio.play().catch((nextError) => (error = String(nextError)));
      return;
    }
    void moveTrack(1);
  }

  function selectChip(chip: string) {
    void searchTracks(query.toLocaleLowerCase() === chip.toLocaleLowerCase() ? '' : chip);
  }

  function normalizeGenre(value: string) {
    return value.toLocaleLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
  }

  function feedMatchesGenre(feed: PodcastFeed, genre: string) {
    const wanted = normalizeGenre(genre);
    return feed.genres.some((value) => {
      const candidate = normalizeGenre(value);
      return candidate === wanted || candidate.includes(wanted) || wanted.includes(candidate);
    });
  }

  function podcastDate(timestamp: number) {
    if (!timestamp) return '';
    return new Intl.DateTimeFormat($locale, { day: 'numeric', month: 'short', year: 'numeric' })
      .format(new Date(timestamp * 1000));
  }

  function podcastDownloadFor(episodeId: number) {
    return podcastDownloads.find((download) => download.episode.id === episodeId);
  }

  async function invokePodcast<T>(command: string, args?: Record<string, unknown>): Promise<T> {
    let timeout = 0;
    try {
      return await Promise.race([
        invoke<T>(command, args),
        new Promise<T>((_, reject) => {
          timeout = window.setTimeout(
            () => reject(new Error($t('The podcast service did not respond. Check your connection and retry.'))),
            20_000
          );
        })
      ]);
    } finally {
      window.clearTimeout(timeout);
    }
  }

  async function fetchPodcastDirectory(
    path: 'search' | 'lookup',
    parameters: Record<string, string>,
    maximumBytes: number
  ): Promise<string> {
    const url = new URL(`https://itunes.apple.com/${path}`);
    for (const [name, value] of Object.entries(parameters)) url.searchParams.set(name, value);
    const controller = new AbortController();
    const timeout = window.setTimeout(() => controller.abort(), 15_000);
    try {
      const response = await fetch(url, {
        headers: { Accept: 'application/json' },
        signal: controller.signal
      });
      if (!response.ok) throw new Error($t("Podcast directory returned {p0}.", { p0: response.status }));
      const advertisedLength = Number(response.headers.get('content-length') || 0);
      if (advertisedLength > maximumBytes) throw new Error($t('Podcast directory response is too large.'));
      const payload = await response.text();
      if (new TextEncoder().encode(payload).byteLength > maximumBytes) {
        throw new Error($t('Podcast directory response is too large.'));
      }
      return payload;
    } catch (nextError) {
      if (controller.signal.aborted) {
        throw new Error($t('The podcast directory did not respond. Check your connection and retry.'));
      }
      throw nextError;
    } finally {
      window.clearTimeout(timeout);
    }
  }

  async function searchPodcastDirectory(searchTerm: string, limit: number): Promise<PodcastFeed[]> {
    const query = searchTerm.trim();
    if (!query || query.length > 120) throw new Error($t('Search for between 1 and 120 characters.'));
    const boundedLimit = Math.min(50, Math.max(1, limit));
    const payload = await fetchPodcastDirectory('search', {
      term: query,
      media: 'podcast',
      entity: 'podcast',
      limit: String(boundedLimit)
    }, 4 * 1024 * 1024);
    return invokePodcast<PodcastFeed[]>('podcast_parse_search', {
      payload,
      limit: boundedLimit
    });
  }

  async function showPodcasts() {
    activeTab = 'podcasts';
    error = '';
    if (podcastFeeds.length === 0 && !selectedPodcast) await loadTrendingPodcasts();
  }

  async function loadTrendingPodcasts() {
    if (podcastLoading) return;
    const viewVersion = ++podcastViewVersion;
    podcastLoading = true;
    showingLikedPodcasts = false;
    podcastGenre = '';
    error = '';
    selectedPodcast = null;
    podcastEpisodes = [];
    try {
      const results = await searchPodcastDirectory('podcast', 30);
      if (viewVersion === podcastViewVersion) podcastFeeds = results;
    } catch (nextError) {
      if (viewVersion === podcastViewVersion) {
        error = String(nextError);
        podcastFeeds = [];
      }
    } finally {
      if (viewVersion === podcastViewVersion) podcastLoading = false;
    }
  }

  async function searchPodcasts() {
    const query = podcastQuery.trim();
    if (!query) return loadTrendingPodcasts();
    if (podcastLoading) return;
    const viewVersion = ++podcastViewVersion;
    podcastLoading = true;
    showingLikedPodcasts = false;
    podcastGenre = '';
    error = '';
    selectedPodcast = null;
    podcastEpisodes = [];
    try {
      const results = await searchPodcastDirectory(query, 50);
      if (viewVersion === podcastViewVersion) podcastFeeds = results;
    } catch (nextError) {
      if (viewVersion === podcastViewVersion) {
        error = String(nextError);
        podcastFeeds = [];
      }
    } finally {
      if (viewVersion === podcastViewVersion) podcastLoading = false;
    }
  }

  function showLikedPodcastList() {
    podcastViewVersion += 1;
    podcastLoading = false;
    showingLikedPodcasts = !showingLikedPodcasts;
    selectedPodcast = null;
    podcastEpisodes = [];
    podcastGenre = '';
    podcastQuery = '';
    if (showingLikedPodcasts) {
      podcastFeeds = [...likedPodcasts];
    } else {
      void loadTrendingPodcasts();
    }
  }

  async function selectPodcastGenre(genre: string) {
    if (podcastLoading) return;
    if (podcastGenre === genre && !showingLikedPodcasts) {
      await loadTrendingPodcasts();
      return;
    }
    const viewVersion = ++podcastViewVersion;
    podcastLoading = true;
    showingLikedPodcasts = false;
    podcastGenre = genre;
    podcastQuery = '';
    selectedPodcast = null;
    podcastEpisodes = [];
    error = '';
    try {
      const results = await searchPodcastDirectory(genre, 50);
      if (viewVersion !== podcastViewVersion) return;
      const categoryMatches = results.filter((feed) => feedMatchesGenre(feed, genre));
      podcastFeeds = categoryMatches.length > 0 ? categoryMatches : results;
    } catch (nextError) {
      if (viewVersion === podcastViewVersion) {
        error = String(nextError);
        podcastFeeds = [];
      }
    } finally {
      if (viewVersion === podcastViewVersion) podcastLoading = false;
    }
  }

  async function openPodcast(feed: PodcastFeed) {
    if (podcastLoading) return;
    selectedPodcast = feed;
    podcastLoading = true;
    error = '';
    try {
      const directoryPayload = await fetchPodcastDirectory('lookup', {
        id: String(feed.id),
        media: 'podcast',
        entity: 'podcastEpisode',
        limit: '50'
      }, 8 * 1024 * 1024);
      podcastEpisodes = await invokePodcast<PodcastEpisode[]>('podcast_episodes', {
        feed,
        directoryPayload
      });
    } catch (nextError) {
      error = String(nextError);
      podcastEpisodes = [];
    } finally {
      podcastLoading = false;
    }
  }

  function rememberPodcast(episode: PodcastEpisode) {
    podcastHistory = [episode, ...podcastHistory.filter((item) => item.id !== episode.id)].slice(0, 10);
    window.localStorage.setItem('napstrfy-podcast-history', JSON.stringify(podcastHistory));
  }

  async function playPodcast(episode: PodcastEpisode) {
    if (standalone && activeMedia==='music') {playVersion++;caching=false;}
    if (caching) return;
    caching = true;
    resetPlaybackTiming();
    error = '';
    try {
      audio?.pause();
      const source = await invoke<{ url: string; downloaded: boolean }>('podcast_playback_url', { episode });
      activeMedia = 'podcast';
      currentPodcast = episode;
      currentPodcastFeed = [selectedPodcast, currentPodcastFeed, ...likedPodcasts, ...podcastFeeds]
        .find((feed) => feed?.id === episode.feedId) ?? null;
      setPlaybackSource(source.url, episode.duration);
      audio.volume = volume;
      await audio.play();
      rememberPodcast(episode);
    } catch (nextError) {
      playing = false;
      error = msg("Could not play {p0}: {p1}", { p0: episode.title, p1: String(nextError) });
    } finally {
      caching = false;
      syncSystemMedia();
    }
  }

  async function downloadPodcast(episode: PodcastEpisode) {
    const existing = podcastDownloadFor(episode.id);
    if (existing?.ready || existing?.status === 'Downloading') return;
    error = '';
    try {
      await invoke('podcast_download', { episode });
      // The worker has started. Keep polling even if this first refresh fails.
      podcastDownloads = [
        ...podcastDownloads.filter((download) => download.episode.id !== episode.id),
        { episode, progress: 0, status: 'Downloading', ready: false }
      ];
      await refreshPodcastDownloads();
      if (podcastDownloadFor(episode.id)?.status === 'Downloading') {
        notice = msg("{p0} is downloading for offline listening", { p0: episode.title });
      }
    } catch (nextError) {
      error = msg("Could not download {p0}: {p1}", { p0: episode.title, p1: String(nextError) });
    }
  }

  async function refreshPodcastDownloads() {
    try {
      const downloads = await invoke<PodcastDownload[]>('podcast_downloads');
      const failed = downloads.find((download) => download.status.startsWith('Failed:')
        && podcastDownloadFor(download.episode.id)?.status !== download.status);
      podcastDownloads = downloads;
      if (failed) {
        notice = '';
        error = msg("Could not download {p0}: {p1}", {
          p0: failed.episode.title, p1: failed.status.slice('Failed:'.length).trim()
        });
      }
    } catch { /* the next foreground poll retries */ }
  }

  function hasActivePodcastDownload() {
    return podcastDownloads.some((download) => !download.ready && /downloading/i.test(download.status));
  }

  onMount(() => initializeLocale(() => osLocale()));
  $effect(() => { $locale; untrack(() => syncSystemMedia()); });
  $effect(() => { duration; canSeek; untrack(() => syncSystemMedia()); });

  onMount(() => {
    void invoke<string>('client_platform').then((value) => { platform = value; }).catch(() => {});
    const clearMediaSession = setupMediaSession();
    const savedPlayMode = readStoredPreference('napstrfy-play-mode');
    if (playModes.some((mode) => mode.value === savedPlayMode)) playMode = savedPlayMode as PlayMode;
    try {
      const saved = JSON.parse(window.localStorage.getItem(likedMusicKey) || '[]') as unknown;
      if (Array.isArray(saved)) likedMusic = saved.filter(isStoredTrack).slice(0, 1000);
    } catch { likedMusic = []; }
    try {
      const saved = JSON.parse(window.localStorage.getItem(likedPodcastsKey) || '[]') as unknown;
      if (Array.isArray(saved)) {
        likedPodcasts = saved.filter(isStoredPodcast).slice(0, 500).map((feed) => ({
          ...feed,
          genres: Array.isArray(feed.genres) ? feed.genres.filter((genre) => typeof genre === 'string').slice(0, 12) : []
        }));
      }
    } catch { likedPodcasts = []; }
    try {
      const saved = JSON.parse(window.localStorage.getItem('napstrfy-podcast-history') || window.localStorage.getItem('nostrfy-podcast-history') || '[]');
      if (Array.isArray(saved)) podcastHistory = saved.slice(0, 10);
    } catch { podcastHistory = []; }
    try {
      recent = JSON.parse(localStorage.getItem('napstr-recent') || '[]').filter(isStoredTrack);
      lists = JSON.parse(localStorage.getItem('napstr-lists') || '[]');
    } catch { lists = []; recent = []; }
    void loadCachedLibrary()
      .then(() => refreshStatus(true, false))
      .then(() => {
        if (status.connected) void loadLibrary();
        if (standalone) {
          void refreshSaved().catch(e=>error=String(e));
          const country=readStoredPreference('napstr-region')||'br';
          void loadWeekly();
          void loadChart(Object.prototype.hasOwnProperty.call(countries,country)?country:'br');
          void discover();
          void invoke<RemoteTransfer[]>('remote_transfers').then(jobs => {
            const restored = new Map(pending);
            for (const job of jobs) {
              if (!/failed|cancel|complete/i.test(job.status)) restored.set(job.fileId, job.filename);
            }
            pending = restored;
          }).catch(e => {error = String(e);});
        }
      });
    void refreshPodcastDownloads();
    const statusTimer = window.setInterval(() => {
      if (!document.hidden) void refreshStatus();
    }, 15000);
    const transferTimer = window.setInterval(() => {
      if (!document.hidden && pending.size > 0) void refreshTransfers();
    }, 3000);
    const podcastTimer = window.setInterval(() => {
      if (!document.hidden && hasActivePodcastDownload()) void refreshPodcastDownloads();
    }, 2500);
    const foreground = () => {
      if (document.hidden) return;
      void refreshStatus();
      void refreshTransfers();
      void refreshPodcastDownloads();
    };
    document.addEventListener('visibilitychange', foreground);
    window.addEventListener('napstrfy-media-action', handleSystemMediaAction);
    window.addEventListener('keydown', handleKeyboard);
    return () => {
      window.clearInterval(statusTimer);
      window.clearInterval(transferTimer);
      window.clearInterval(podcastTimer);
      document.removeEventListener('visibilitychange', foreground);
      window.removeEventListener('napstrfy-media-action', handleSystemMediaAction);
      window.removeEventListener('keydown', handleKeyboard);
      timing.stop();
      mediaUpdates.cancel();
      clearMediaSession();
      androidMediaBridge()?.clear();
    };
  });
</script>

<svelte:head><title>{standalone?'Napstr':'Napstrfy'}</title></svelte:head>

{#if statusLoading && !status.paired}
  <main class="pair-screen"><img width="180" src="/napstr-logo-small.png" alt="Napstr" /></main>
{:else if !status.paired && (!standalone || pairScreen) && activeTab !== 'podcasts'}
  <main class="pair-screen">
    <div class="pair-glow"></div>
    <div class="pair-logo" aria-label="Napstrfy"><img src={appIcon} alt="" /><span>napstrfy</span></div>
    <p class="eyebrow">{$t("NAPSTR COMPANION")}</p>
    <h1>{$t("Your music.")}<br />{$t("Wherever you are.")}</h1>
    <p class="pair-copy">{$t("Connect to the computer running Napstr. Browse its library and listen here, with your music sent over an encrypted connection.")}</p>
    {#if error}
      <div class="error-card">
        <span>{$t(error)}</span>
        {#if cameraPermissionDenied}<button onclick={showCameraSettings}>{$t("Open app settings")}</button>{/if}
      </div>
    {/if}
    {#if mobile}
      <button class="scan-button" onclick={scanCode} disabled={scanning || pairing || statusLoading}><span>▦</span>{scanning ? $t("Opening camera…") : pairing ? $t("Pairing…") : $t("Scan Napstr QR")}</button>
    {/if}
    <details class="manual-pair" class:desktop-pair={!mobile} bind:open={manualPairOpen}>
      <summary>{mobile ? $t("Enter a pairing code instead") : $t("Connect with a pairing code")}</summary>
      <p>{$t("On the computer running Napstr, open")} <strong>{$t("Napstrfy → Pair without a camera")}</strong>{$t(". Copy the code and paste it here within five minutes.")}</p>
      <form onsubmit={(event) => { event.preventDefault(); void pair(); }}>
        <textarea bind:value={pairingCode} aria-label={$t("Napstr pairing code")} placeholder="napstrfy://pair/…" spellcheck="false" autocapitalize="off" autocomplete="off"></textarea>
        <button type="submit" disabled={!pairingCode.trim() || pairing || statusLoading}>{pairing ? $t("Connecting…") : $t("Connect to Napstr")}</button>
      </form>
    </details>
    {#if standalone}<button class="browse-podcasts" onclick={() => pairScreen=false}>← {$t("Home")}</button>{/if}
    <button class="browse-podcasts" onclick={showPodcasts}>{$t("Listen to podcasts without pairing")}</button>
    <LanguageSelect />
    <small class="pair-security">{$t("One-use pairing · no Nostr keys leave your computer")}</small>
  </main>
{:else}
  <main class="app-shell" class:standalone class:desktop={!mobile && platform !== ''}>
    <header class="app-header">
      {#if standalone}
        <button class="profile-button" aria-label={$t("Menu")} onclick={()=>profilePanel.showModal()}><Menu/></button>
        <img class="wordmark" src="/napstr-logo-small.png" alt="Napstr" />
        <button class="settings-icon" aria-label={$t("Settings")} onclick={showPairing}><svg viewBox="0 0 24 24" width="25" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 6h5m4 0h9M3 18h9m4 0h5M3 12h11m4 0h3"/><circle cx="10" cy="6" r="2"/><circle cx="16" cy="12" r="2"/><circle cx="14" cy="18" r="2"/></svg></button>
      {:else}
      <div class="brand"><img src={appIcon} alt="" /><b>napstrfy</b></div>
      {#if status.paired}
        <button class="desktop-status" class:offline={!status.connected} onclick={reconnect}><i></i><span>{statusPending ? $t("Connecting…") : status.connected ? status.desktopName || $t("Napstr connected") : $t("Reconnect")}{status.streamOnly ? $t(" · Read only") : ''}</span></button>
      {:else}
        <button class="desktop-status offline" onclick={() => (activeTab = 'music')}><i></i><span>{$t("Pair Napstr for music")}</span></button>
      {/if}
    {/if}
    </header>

    <div class="app-content">
    {#if error}<button class="error-banner" onclick={() => (error = '')}>{$t(error)}<span>×</span></button>{/if}
    {#if notice}<button class="notice-banner" onclick={() => (notice = '')}>{$t(notice)}<span>×</span></button>{/if}

    {#if standalone && pending.size}
      <div class="progress-note" role="status">{#each pending as [id, name]}
        {@const transfer = transfers.find(t=>t.fileId===id)}
        <div><span>{name}</span><b>{transfer?.status || $t('Searching')} {transfer?.progress ? Math.floor(transfer.progress)+'%' : ''}</b></div>
      {/each}</div>
    {/if}
    {#if standalone && activeTab === 'music' && page === 'Home'}
      <section class="home">
        <div class="chips"><button class="active" onclick={discover}>{$t("Music")}</button><button onclick={showPodcasts}>{$t("Podcasts")}</button><button onclick={showAudiobooks}>{$t("Audiobooks")}</button></div>
        <div class="shortcuts">
          <button onclick={() => { void navigate('Your Library'); showLikedTracks(); }}><i><Heart fill="currentColor"/></i>{$t("Liked music")}</button>
          <button onclick={() => navigate('Your Library')}><i><CircleArrowDown/></i>{$t("Downloads")}</button>
          {#each recent.slice(0,4) as track}
            <button onclick={() => activateTrack(track,recent)}><TrackArtwork {track} /><span>{title(track)}</span></button>
          {/each}
        </div>
        {#snippet shelf(heading:string, items:RemoteTrack[])}
          <h2>{$t(heading)}</h2>
          <div class="shelf">
            {#each items.slice(0,15) as track (track.fileId)}
              <div class="tile"><button oncontextmenu={e=>{e.preventDefault();showOptions(track);}} onclick={() => activateTrack(track,items)}>
                <TrackArtwork {track} />
                <strong>{title(track)}</strong><small>{artist(track)}</small>
              </button><button class="tile-menu" aria-label={$t("More options")} onclick={()=>showOptions(track)}><EllipsisVertical size={19}/></button></div>
            {/each}
          </div>
        {/snippet}
        {#if recent.length}{@render shelf('Recently played',recent)}{/if}
        {#if picks.length}{@render shelf('More from your artists',picks)}{/if}
        {#if discovery.length}
          {@render shelf('Popular on Napstr',discovery)}
        {:else}
          <h2>{$t("Popular on Napstr")}</h2>
          {#if discovering}<div class="shelf placeholders" aria-label={$t("Loading…")}><i></i><i></i><i></i></div>
          {:else}<button class="retry" onclick={discover}>{discoveryError || $t('No tracks found')} {$t('Reconnect')} ↻</button>{/if}
        {/if}
        {#if weekly.length}
          <h2>{$t("Global top tracks")}</h2>
          <p class="chart-source">{'ListenBrainz'} · {weekLabel}</p>
          <div class="shelf weekly">
            {#each weekly as recording,index}
              <button onclick={()=>navigate('Search',recording.track_name.split(' (')[0])}>
                <div class="rank-cover" style:--rank-hue={220+index*27}>
                  {#if recording.caa_release_mbid && /^[a-f0-9-]{36}$/.test(recording.caa_release_mbid)}
                    <img loading="lazy" alt="" src={`https://coverartarchive.org/release/${recording.caa_release_mbid}/front-250`} onerror={e=>e.currentTarget.setAttribute("hidden","")}/>
                  {/if}
                  <b>#{index+1}</b>
                </div>
                <strong>{recording.track_name}</strong><small>{recording.artist_name}</small>
                <small class="lit">{$t("Listens: {count}",{count:recording.listen_count})}</small>
              </button>
            {/each}
          </div>
        {/if}
        <div class="chart-title"><h2>{$t("Top songs")}</h2>
          <select aria-label={$t("Region")} value={region} onchange={e=>loadChart(e.currentTarget.value)}>
            {#each Object.entries(countries) as [code,label]}<option value={code}>{label}</option>{/each}
          </select>
        </div>
        <p class="chart-source">{'Apple Music'} {chartDate ? ' · '+new Date(chartDate).toLocaleDateString() : ''}</p>
        {#if chart.length}
          <div class="chart-rail">
            {#each chart as row,index}
              <button onclick={()=>navigate('Search',row.name.split(' (')[0])}>
                <img loading="lazy" src={row.artworkUrl100} alt=""/><b>{index+1}</b>
                <span><strong>{row.name}</strong><small>{row.artistName} · {row.genres?.[0]?.name || $t("Music")}</small></span><Search size={18}/>
              </button>
            {/each}
          </div>
        {:else if chartBusy}<p class="chart-source">{$t("Loading…")}</p>
        {:else}<button class="retry" onclick={()=>loadChart(region)}>{$t("Reconnect")} · {'Apple Music'}</button>{/if}
        {#if popularArtists.length}
          <h2>{$t("Artists")}</h2>
          <div class="shelf artists">{#each popularArtists as person}
            <button onclick={()=>showArtist(person)}><TrackArtwork track={person}/><strong>{person.artist}</strong></button>
          {/each}</div>
        {/if}
        <h2>{$t("Explore genres")}</h2>
        <div class="genres">{#each ['Rock','Jazz','Electronic','Folk','Soundtrack','Punk'] as term}
          <button onclick={() => navigate('Search', term)}>{$t(term)}<i></i></button>
        {/each}</div>
        {#if tracks.length}{@render shelf('On this device',tracks)}{/if}
      </section>
    {:else if activeTab === 'music'}
      {#if standalone}<h1 class="page-title">{$t(page)}</h1>{/if}
      {#if !standalone || page === 'Search'}
      <section class="search-area">
        <form onsubmit={(event) => { event.preventDefault(); event.currentTarget.querySelector('input')?.blur(); void searchTracks(); }}>
          <span>⌕</span><input bind:value={query} placeholder={status.streamOnly ? $t("Search Napstr’s music") : $t("Search your music and Nostr")} aria-label={$t("Search tracks")} />
          {#if query}<button type="button" class="clear-search" onclick={() => searchTracks('')}>×</button>{/if}
        </form>
        <div class="chips"><button class:active={showingLikedMusic} onclick={showLikedTracks}>{$t("♥ Liked")}</button>{#each musicChips as chip}<button class:active={!showingLikedMusic && query.toLocaleLowerCase() === chip.toLocaleLowerCase()} onclick={() => selectChip(chip)}>{$t(chip)}</button>{/each}</div>
      </section>

      {:else}
        <div class="chips collections">
          <button class:active={!playlist && !showingLikedMusic} onclick={() => navigate('Your Library')}>{$t("Downloads")}</button>
          <button class:active={showingLikedMusic} onclick={() => {playlist='';showLikedTracks();}}>{$t("♥ Liked")}</button>
          {#each lists as list}<button class:active={playlist===list.name} onclick={()=>openList(list)}>{list.name}</button>{/each}
        </div>
      {/if}
      <section class="library-heading">
        {#if standalone}
        <div><h1>{playlist || (showingLikedMusic ? $t('Liked music') : query || (page === 'Search' ? $t('Search the Napstr network') : $t('Downloads')))}</h1></div>
        {:else}<div><p>{showingLikedMusic ? $t("FAVOURITES") : query ? $t("SEARCH RESULTS") : $t("YOUR NAPSTR")}</p><h1>{showingLikedMusic ? $t("Liked music") : query ? query : $t("Your music")}</h1></div>{/if}
        <span>{$t("Tracks: {count}", { count: total })}</span>
      </section>

      <section class="track-list" aria-busy={loading || searchingNetwork}>
        {#if loading && tracks.length === 0}<div class="loading-list"><i></i><span>{$t("Asking Napstr…")}</span></div>{/if}
        {#if standalone && !loading && !searchingNetwork && !tracks.length && !query && !showingLikedMusic}
          {#if page === 'Search'}
            <div class="genres">{#each ['Jazz','Pop','Metal','Electronic','Classical','Ambient'] as term}<button onclick={()=>searchTracks(term)}>{$t(term)}<i></i></button>{/each}</div>
          {:else}<div class="empty-library"><h2>{playlist ? $t('Empty playlist') : $t('No downloads yet')}</h2><p>{playlist ? $t('Use + beside a track to add it here.') : $t('Choose a song to download it over Tor and play it offline.')}</p><button class="retry" onclick={() => navigate('Search')}>{$t("Search")}</button></div>{/if}
        {:else if !loading && !searchingNetwork && tracks.length === 0}<div class="empty-library"><img src={appIcon} alt="" /><h2>{showingLikedMusic ? $t("No liked tracks yet") : $t("No tracks found")}</h2><p>{showingLikedMusic ? $t("Tap the heart beside a song to keep it here.") : query ? $t("Try different words or clear the search.") : $t("Add music to your Napstr folder on the computer.")}</p></div>{/if}
        {#each tracks as track (track.fileId)}
          <div class:selected={selected?.fileId === track.fileId} class:remote={!track.local} class="track-row">
            <button class="track-open" oncontextmenu={(event)=>{if(standalone){event.preventDefault();showOptions(track);}}} disabled={status.streamOnly && !track.local} onclick={() => activateTrack(track)}>
              <TrackArtwork {track} />
              <span class="track-copy">
                <strong>{title(track)}</strong>
                <small>{artist(track)}{track.album ? ` · ${track.album}` : ''}</small>
                <span class="track-meta">{readableSize(track.size)}{#if !track.local} · {track.sources.length} {track.sources.length === 1 ? $t("seeder") : $t("seeders")}{/if}</span>
              </span>
              {#if standalone}
                <span class="saved-icon">{#if saved.has(track.fileId)}<CircleArrowDown size={18}/>{:else if pending.has(track.fileId)}<LoaderCircle size={18} class="spinning"/>{/if}</span>
              {:else}
              <span class="track-action">{pending.has(track.fileId) ? '···' : track.local ? (standalone ? '▶' : '⋮') : status.streamOnly ? $t("Unavailable") : '⇩'}</span>
              {/if}
            </button>
            {#if standalone}
              <button class="like-button" onclick={()=>toggleTrackLike(track)} aria-label={$t(isTrackLiked(track)?'Unlike {p0}':'Like {p0}',{p0:title(track)})}>
                {#if isTrackLiked(track)}<CircleCheck class="lit" size={22}/>{:else}<CirclePlus size={22}/>{/if}
              </button>
              <button class="like-button" aria-label={$t("More options")} onclick={()=>showOptions(track)}><EllipsisVertical size={21}/></button>
            {:else}
            <button class:liked={isTrackLiked(track)} class="like-button" onclick={() => toggleTrackLike(track)} aria-label={$t(isTrackLiked(track) ? 'Unlike {p0}' : 'Like {p0}', { p0: title(track) })}>{isTrackLiked(track) ? '♥' : '♡'}</button>
            {/if}
          </div>
        {/each}
        {#if searchingNetwork && (!loading || tracks.length > 0)}<div class="loading-list network-search-status" role="status"><i></i><span>{$t("Searching")}…</span></div>{/if}
        {#if !showingLikedMusic && tracks.length < total}<button class="load-more" onclick={() => loadLibrary(true)} disabled={loadingMore}>{loadingMore ? $t("Loading…") : $t("Load more · {p0} of {p1}", { p0: tracks.length, p1: total })}</button>{/if}
      </section>
    {:else if activeTab === 'podcasts'}
      <section class="search-area podcast-search">
        <form onsubmit={(event) => { event.preventDefault(); event.currentTarget.querySelector('input')?.blur(); void searchPodcasts(); }}>
          <span>⌕</span><input bind:value={podcastQuery} placeholder={$t("Search podcasts")} aria-label={$t("Search podcasts")} />
          {#if podcastQuery}<button type="button" class="clear-search" onclick={() => { podcastQuery = ''; void loadTrendingPodcasts(); }}>×</button>{/if}
        </form>
        <div class="chips podcast-genres"><button class:active={showingLikedPodcasts} onclick={showLikedPodcastList}>{$t("♥ Liked")}</button>{#each podcastGenres as genre}<button class:active={!showingLikedPodcasts && podcastGenre === genre} onclick={() => selectPodcastGenre(genre)}>{$t(genre)}</button>{/each}</div>
      </section>

      {#if selectedPodcast}
        <section class="podcast-show-heading">
          <button class="podcast-back" onclick={() => { selectedPodcast = null; podcastEpisodes = []; }}>‹</button>
          {#if selectedPodcast.image}<img src={selectedPodcast.image} alt="" />{:else}<div class="podcast-art-fallback">◉</div>{/if}
          <div><p>{$t("PODCAST")}</p><h1>{selectedPodcast.title}</h1><small>{selectedPodcast.author || $t("Independent podcast")}</small></div>
          <button class:liked={isPodcastLiked(selectedPodcast)} class="like-button podcast-heading-like" onclick={() => togglePodcastLike(selectedPodcast!)} aria-label={$t(isPodcastLiked(selectedPodcast) ? 'Unlike {p0}' : 'Like {p0}', { p0: selectedPodcast.title })}>{isPodcastLiked(selectedPodcast) ? '♥' : '♡'}</button>
        </section>
        <section class="episode-list" aria-busy={podcastLoading}>
          {#if podcastLoading}<div class="loading-list"><i></i><span>{$t("Loading episodes…")}</span></div>{/if}
          {#each podcastEpisodes as episode (episode.id)}
            {@const download = podcastDownloadFor(episode.id)}
            {@const episodeImage = episode.image || selectedPodcast.image}
            {@const downloadProgress = Math.max(0, Math.min(100, Math.round(download?.progress || 0)))}
            <article class="episode-row">
              <button class="episode-art" onclick={() => playPodcast(episode)} aria-label={$t("Play {p0}", { p0: episode.title })}>
                <span class="podcast-art-fallback">◉</span>
                {#if episodeImage}<img src={episodeImage} alt="" onerror={(event) => usePodcastArtwork(event, selectedPodcast!.image)} />{/if}
                <i aria-hidden="true">▶</i>
              </button>
              <button class="episode-copy" onclick={() => playPodcast(episode)}>
                <strong>{episode.title}</strong>
                {#if episode.description}<span>{episode.description}</span>{/if}
                <small>{podcastDate(episode.datePublished)}{episode.duration ? ` · ${clock(episode.duration)}` : ''}</small>
              </button>
              {#if download?.status === 'Downloading' && !download.ready}
                <div class="episode-download downloading" role="progressbar" aria-label={$t("Download {p0}", { p0: episode.title })} aria-valuemin="0" aria-valuemax="100" aria-valuenow={downloadProgress} aria-valuetext={`${$t("Downloading…")} ${downloadProgress}%`}>
                  <svg class="episode-download-ring" viewBox="0 0 36 36" aria-hidden="true">
                    <circle class="episode-download-track" cx="18" cy="18" r="15" />
                    <circle class="episode-download-progress" cx="18" cy="18" r="15" pathLength="100" stroke-dasharray="100" stroke-dashoffset={100 - downloadProgress} transform="rotate(-90 18 18)" />
                  </svg>
                  <span class="episode-download-label" aria-hidden="true">{downloadProgress}%</span>
                </div>
              {:else}
                <button class:ready={download?.ready} class="episode-download" onclick={() => downloadPodcast(episode)} aria-label={download?.ready ? `${$t("Ready to play")}: ${episode.title}` : $t("Download {p0}", { p0: episode.title })} title={download?.status || $t("Download for offline listening")}>
                  {#if download?.ready}<span class="episode-download-complete" aria-hidden="true">✓</span>{:else}⇩{/if}
                </button>
              {/if}
              {#if download?.status.startsWith('Failed:')}
                <p class="episode-download-error" role="alert">{$t(msg("Could not download {p0}: {p1}", { p0: episode.title, p1: download.status.slice('Failed:'.length).trim() }))}</p>
              {/if}
            </article>
          {/each}
          {#if !podcastLoading && podcastEpisodes.length === 0}<div class="empty-library"><h2>{$t("No playable episodes")}</h2><p>{$t("This feed may not currently expose supported HTTPS audio.")}</p></div>{/if}
        </section>
      {:else}
        {#if podcastHistory.length > 0 && !podcastQuery && !podcastGenre && !showingLikedPodcasts}
          <section class="podcast-history"><div class="section-label"><b>{$t("Recently played")}</b><span>{$t("Last 10")}</span></div><div class="history-scroller">{#each podcastHistory as episode (episode.id)}<button onclick={() => playPodcast(episode)}>{#if episode.image}<img src={episode.image} alt="" />{:else}<span>◉</span>{/if}<strong>{episode.title}</strong><small>{episode.feedTitle}</small></button>{/each}</div></section>
        {/if}
        <section class="library-heading">
          <div><p>{showingLikedPodcasts ? $t("FAVOURITES") : $t("POWERED BY PODCAST INDEX")}</p><h1>{showingLikedPodcasts ? $t("Liked podcasts") : podcastGenre ? podcastGenre : podcastQuery ? $t("Results for “{p0}”", { p0: podcastQuery }) : $t("Discover podcasts")}</h1></div>
          <span>{podcastFeeds.length} {$t("shows")}</span>
        </section>
        <section class="podcast-grid" aria-busy={podcastLoading}>
          {#if podcastLoading}<div class="loading-list"><i></i><span>{$t("Searching podcasts…")}</span></div>{/if}
          {#each podcastFeeds as feed (feed.id)}
            <article class="podcast-card">
              <button class="podcast-open" onclick={() => openPodcast(feed)}>
                {#if feed.image}<img src={feed.image} alt="" />{:else}<div class="podcast-art-fallback">◉</div>{/if}
                <span><strong>{feed.title}</strong><small>{feed.author || $t("Independent podcast")}</small></span>
              </button>
              <button class:liked={isPodcastLiked(feed)} class="like-button podcast-like" onclick={() => togglePodcastLike(feed)} aria-label={$t(isPodcastLiked(feed) ? 'Unlike {p0}' : 'Like {p0}', { p0: feed.title })}>{isPodcastLiked(feed) ? '♥' : '♡'}</button>
            </article>
          {/each}
          {#if !podcastLoading && podcastFeeds.length === 0}<div class="empty-library"><h2>{showingLikedPodcasts ? $t("No liked podcasts yet") : $t("Search podcasts")}</h2><p>{showingLikedPodcasts ? $t("Use the heart beside a podcast to keep it here.") : $t("Napstrfy searches podcasts directly over this device’s internet connection.")}</p></div>{/if}
        </section>
      {/if}
    {:else}
      <section class="search-area audiobook-search">
        <form onsubmit={(event) => { event.preventDefault(); event.currentTarget.querySelector('input')?.blur(); void loadAudiobooks(); }}>
          <span>⌕</span><input bind:value={audiobookQuery} placeholder={$t("Search audiobooks")} aria-label={$t("Search audiobooks")} />
          {#if audiobookQuery}<button type="button" class="clear-search" onclick={() => { audiobookQuery = ''; void loadAudiobooks(); }}>×</button>{/if}
        </form>
      </section>

      {#if selectedAudiobook}
        <section class="audiobook-show-heading">
          <button class="podcast-back" onclick={() => (selectedAudiobook = null)}>‹</button>
          <div class="audiobook-cover">▥</div>
          <div><p>{$t("AUDIOBOOK")}</p><h1>{selectedAudiobook.title}</h1><small>{selectedAudiobook.author || $t("Unknown author")}{selectedAudiobook.narrator ? $t(" · Read by {p0}", { p0: selectedAudiobook.narrator }) : ''}</small></div>
        </section>
        <section class="audiobook-chapter-list" aria-busy={audiobookLoading}>
          {#each selectedAudiobook.chapters as chapter, index (chapter.fileId)}
            <button class="audiobook-chapter" disabled={status.streamOnly && !chapter.local} onclick={() => activateAudiobookChapter(selectedAudiobook!, chapter)}>
              <span>{chapter.local ? '▶' : status.streamOnly ? '—' : '⇩'}</span>
              <span><strong>{chapter.title || chapter.filename}</strong><small>{$t("Chapter")} {index + 1} · {readableSize(chapter.size)}</small></span>
            </button>
          {/each}
        </section>
      {:else}
        <section class="library-heading">
          <div><p>{$t("YOUR NAPSTR")}</p><h1>{$t("Audiobooks")}</h1></div>
          <span>{$t("Audiobooks: {count}", { count: audiobookTotal })}</span>
        </section>
        <section class="audiobook-list" aria-busy={audiobookLoading}>
          {#if audiobookLoading}<div class="loading-list"><i></i><span>{$t("Asking Napstr…")}</span></div>{/if}
          {#each audiobooks as book (book.audiobookId)}
            <button class="audiobook-card" onclick={() => openAudiobook(book)}>
              <span class="audiobook-cover">▥</span>
              <span><strong>{book.title}</strong><small>{book.author || $t("Unknown author")}</small><i>{book.chapterCount} {book.chapterCount === 1 ? $t("file") : $t("chapters")} · {readableSize(book.totalSize)}</i></span>
              <b>›</b>
            </button>
          {/each}
          {#if !audiobookLoading && audiobooks.length === 0}<div class="empty-library"><h2>{$t("No audiobooks found")}</h2><p>{$t("Group a chapter folder in Napstr, or add the tag “audiobook” to a complete one-file book.")}</p></div>{/if}
        </section>
      {/if}
    {/if}

    </div>

    <nav class="app-nav" aria-label={$t("Napstrfy navigation")}>
      {#if standalone}
        {#each ['Home','Search','Your Library'] as label,index}
          {@const active = activeTab==='music' && page===label}
          <button class:active aria-current={active?'page':undefined} onclick={() => navigate(label as Page)}>
            <svg width="25" height="25" viewBox="0 0 24 24" fill={active && !index ? 'currentColor' : 'none'} stroke="currentColor" stroke-width={active?2.5:2} stroke-linecap="round" stroke-linejoin="round">
              {#if !index}<path d="M3 10 12 3 21 10V21H15V14H9V21H3Z"/>
              {:else if index===1}<circle cx="10.5" cy="10.5" r="7.5"/><path d="m16 16 5 5"/>
              {:else}<path d="M4 4v16M9 4v16M14 5l6 14"/>{/if}
            </svg>{$t(label)}
          </button>
        {/each}
      {:else}
      <button class:active={activeTab === 'music'} aria-current={activeTab === 'music' ? 'page' : undefined} onclick={() => (activeTab = 'music')}><span aria-hidden="true">♫</span>{$t("Music")}</button>
      <button class:active={activeTab === 'podcasts'} aria-current={activeTab === 'podcasts' ? 'page' : undefined} onclick={showPodcasts}><span aria-hidden="true">◉</span>{$t("Podcasts")}</button>
      <button class:active={activeTab === 'audiobooks'} aria-current={activeTab === 'audiobooks' ? 'page' : undefined} onclick={showAudiobooks}><span aria-hidden="true">▥</span>{$t("Audiobooks")}</button>
      <button onclick={showPairing}><span aria-hidden="true">⚙</span>{$t("Settings")}</button>
      {/if}
    </nav>

    {#if standalone && activeMedia==='music' && current}
      {@const song = current}
      {@const downloaded = saved.has(song.fileId)}
      <section class="deck" class:open={expanded} style:--tone={parseInt(song.fileId.slice(0,6),16)%360}>
        {#if expanded}
          <header>
            <button class="collapse" aria-label={$t("Now playing")} onclick={()=>expanded=false}><ChevronDown size={30}/></button>
            <div><small>{$t("Now playing")}</small><strong>{origin || 'Napstr'}</strong></div>
            <button aria-label={$t("More options")} onclick={()=>showOptions(song)}><EllipsisVertical/></button>
          </header>
        {/if}
        <div class="cover"><TrackArtwork track={song} large onartworkchange={(url)=>currentArtwork=url}/></div>
        <div class="caption">
          <div><strong>{title(song)}</strong>
            {#if expanded && song.artist}<button onclick={()=>showArtist(song)}>{artist(song)}</button>{:else}<span>{artist(song)}</span>{/if}
          </div>
          <button class:lit={playerLiked} aria-label={$t(playerLiked?'Unlike {p0}':'Like {p0}',{p0:title(song)})} onclick={()=>toggleTrackLike(song)}>
            {#if playerLiked}<CircleCheck size={expanded?30:23}/>{:else}<CirclePlus size={expanded?30:23}/>{/if}
          </button>
        </div>
        {#if !expanded}<button class="expand" aria-label={$t("Open player")} onclick={()=>expanded=true}></button>{/if}
        <div class="scrub" style:--played={`${displayedDuration?100*currentTime/displayedDuration:0}%`}>
          {#if expanded}
            <input aria-label={$t("Playback position")} type="range" min="0" max={displayedDuration||0} step="0.1" value={currentTime} disabled={!canSeek} oninput={e=>seek(Number(e.currentTarget.value))}/>
            <div><span>{clock(currentTime)}</span><span>{displayedDuration?clock(displayedDuration):'–:––'}</span></div>
          {:else}<i></i>{/if}
        </div>
        <div class="transport">
          {#if expanded}
            <button class:lit={playMode==='random'} aria-pressed={playMode==='random'} aria-label={$t("Play random")} onclick={shuffle}><Shuffle/></button>
            <button aria-label={$t("Previous track")} onclick={()=>currentTime>3?seek(0):moveTrack(-1)}><SkipBack fill="currentColor" size={32}/></button>
          {/if}
          <button class="main-control" aria-label={$t(caching?'Loading audio':playing?'Pause':'Play')} onclick={togglePlayer}>
            {#if caching}<LoaderCircle class="spinning"/>{:else if playing}<Pause fill="currentColor" size={expanded?32:24}/>{:else}<Play fill="currentColor" size={expanded?32:24}/>{/if}
          </button>
          {#if expanded}
            <button aria-label={$t("Next track")} disabled={playerQueue.length<2} onclick={()=>moveTrack(1)}><SkipForward fill="currentColor" size={32}/></button>
            <button class:lit={repeatOne} aria-pressed={repeatOne} aria-label={$t("Repeat track")} onclick={()=>repeatOne=!repeatOne}>{#if repeatOne}<Repeat1/>{:else}<Repeat/>{/if}</button>
          {/if}
        </div>
        {#if expanded}
          <div class="utilities">
            <button class:lit={downloaded} aria-label={$t(downloaded?'Remove download':'Download')} onclick={()=>toggleDownload(song)}>{#if pending.has(song.fileId)}<LoaderCircle class="spinning"/>{:else if downloaded}<CircleCheck/>{:else}<CircleArrowDown/>{/if}</button>
            <span>{caching ? $t("Loading audio") : downloaded ? $t("Downloads") : song.format}</span>
            <button aria-label={$t("Add to playlist")} onclick={()=>addToList(song)}><ListPlus/></button>
            <button aria-label={$t("Queue")} onclick={()=>queuePanel.showModal()}><ListMusic/></button>
          </div>
          {#if error}<p class="stream-error" role="alert">{$t(error)}</p>{/if}
          {#if song.artist}
            <button class="artist-card" onclick={()=>showArtist(song)}>
              <TrackArtwork track={song}/><span><small>{$t("Go to artist")}</small><strong>{song.artist}</strong></span><ChevronRight/>
            </button>
          {/if}
        {/if}
      </section>
    {:else}
    <section class:expanded class:empty={activeMedia === 'music' ? !current : !currentPodcast} class="now-playing">
      <div class="player-backdrop" aria-hidden="true"><span style:background-image={playerArtwork ? `url(${JSON.stringify(playerArtwork)})` : undefined}></span></div>
      {#if standalone && expanded}<button class="collapse" onclick={()=>expanded=false}>⌄　{$t("Now playing")}</button>{/if}
      <div class="player-content">
      {#if activeMedia === 'podcast' && currentPodcast}
        {#if currentPodcast.image}<img class="podcast-player-art" src={currentPodcast.image} alt="" />{:else}<div class="empty-art">◉</div>{/if}
      {:else if current}<TrackArtwork track={current} large lookup onartworkchange={(url) => { currentArtwork = url; }} />{:else}<div class="empty-art">♪</div>{/if}
      {#if standalone && !expanded}<button class="expand" aria-label={$t("Open player")} onclick={()=>expanded=true}></button>{/if}
      <div class="now-copy"><strong>{activeMedia === 'podcast' && currentPodcast ? currentPodcast.title : current ? title(current) : $t("Choose something to play")}</strong><small>{activeMedia === 'podcast' && currentPodcast ? currentPodcast.feedTitle : current ? artist(current) : $t("Music and podcasts, wherever you are")}</small></div>
      <div class="timeline" style:--played={`${displayedDuration ? 100*currentTime/displayedDuration : 0}%`}><input aria-label={$t("Playback position")} type="range" tabindex={standalone && !expanded ? -1 : 0} min="0" max={displayedDuration || 0} step="0.1" value={currentTime} oninput={(event) => seek(Number(event.currentTarget.value))} disabled={!canSeek} /><span>{clock(currentTime)} / {displayedDuration ? `${duration ? '' : '≈ '}${clock(displayedDuration)}` : '—'}</span></div>
      <div class="player-buttons">
        <button onclick={() => moveTrack(-1)} disabled={activeMedia !== 'music' || playerQueue.length < 2 || (playMode === 'random' && randomHistoryIndex <= 0)} aria-label={$t("Previous track")}>|◀</button>
        <button class="seek-button" onclick={() => skipSeconds(-15)} disabled={!canSeek} aria-label={$t("Back 15 seconds")} title={$t("Back 15 seconds")}><SeekIcon /></button>
        <button class="play-main" onclick={togglePlayer} aria-label={caching ? $t("Loading audio") : playing ? $t("Pause") : $t("Play")} title={$t("Play / pause (Space)")} disabled={(!current && !currentPodcast) || caching}>{caching ? '···' : playing ? 'Ⅱ' : '▶'}</button>
        <button class="seek-button" onclick={() => skipSeconds(15)} disabled={!canSeek} aria-label={$t("Forward 15 seconds")} title={$t("Forward 15 seconds")}><SeekIcon forward /></button>
        <button onclick={() => moveTrack(1)} disabled={activeMedia !== 'music' || playerQueue.length < 2} aria-label={$t("Next track")}>▶|</button>
        <button class="like-button player-like" class:liked={playerLiked} disabled={!playerLikeTitle}
          onclick={() => { if (activeMedia === 'music' && current) toggleTrackLike(current); else if (currentPodcastFeed) togglePodcastLike(currentPodcastFeed); }}
          aria-pressed={playerLiked} aria-label={$t(playerLiked ? 'Unlike {p0}' : 'Like {p0}', { p0: playerLikeTitle || '' })}
          title={$t(playerLiked ? 'Unlike {p0}' : 'Like {p0}', { p0: playerLikeTitle || '' })}>{playerLiked ? '♥' : '♡'}</button>
        <button class="mode-button" class:active={activeMedia === 'music'} onclick={cyclePlayMode} disabled={activeMedia !== 'music'} aria-label={$t(playModeDetails().label)} title={$t(playModeDetails().label)}><span aria-hidden="true">{playModeDetails().icon}</span><span class="mode-label">{$t(playModeDetails().label)}</span></button>
      </div>
      {#if standalone && expanded && activeMedia==='music'}
        <div class="queue"><h2>{$t("Queue")}</h2>{#each playerQueue as item,i}
          <button class:active={playerIndex===i} onclick={()=>activateTrack(item,playerQueue)}>{title(item)} · {artist(item)}</button>
        {/each}</div>
      {/if}
      <label class="volume">{$t("Volume")} <input aria-label={$t("Volume")} type="range" min="0" max="1" step="0.02" value={volume} oninput={(event) => setVolume(Number(event.currentTarget.value))} /></label>
      </div>
    </section>
    {/if}
  </main>
{/if}

<dialog bind:this={options} class="sheet">
  {#if choice}
    {@const item=choice}
    <header><TrackArtwork track={item}/><div><strong>{title(item)}</strong><small>{artist(item)}</small></div><button aria-label={$t('Done')} onclick={()=>options.close()}><X/></button></header>
    <button onclick={()=>{toggleTrackLike(item);options.close();}}>{#if isTrackLiked(item)}<CircleCheck/>{:else}<CirclePlus/>{/if}{$t(isTrackLiked(item)?'Unlike {p0}':'Like {p0}',{p0:title(item)})}</button>
    <button onclick={()=>addToList(item)}><ListPlus/>{$t("Add to playlist")}</button>
    <button onclick={()=>queueNext(item)}><ListMusic/>{$t("Play next")}</button>
    <button disabled={pending.has(item.fileId)} onclick={()=>toggleDownload(item)}><CircleArrowDown/>{$t(saved.has(item.fileId)?'Remove download':'Download')}</button>
    {#if item.artist}<button onclick={()=>showArtist(item)}><UserRound/>{$t("Go to artist")}</button>{/if}
    {#if item.album}<button onclick={()=>{options.close();expanded=false;void navigate('Search', item.album);}}><Disc3/>{$t("Go to album")}</button>{/if}
    <div class="timer"><Clock3 size={21}/>{$t("Sleep timer")}
      {#if sleepUntil}<button onclick={()=>setSleep(0)}>{$t("Cancel")} {new Date(sleepUntil).toLocaleTimeString([],{hour:'2-digit',minute:'2-digit'})}</button>
      {:else}{#each [15,30,60] as mins}<button onclick={()=>setSleep(mins)}>{new Intl.NumberFormat($locale,{style:'unit',unit:'minute',unitDisplay:'narrow'}).format(mins)}</button>{/each}{/if}
    </div>
  {/if}
</dialog>
<dialog bind:this={queuePanel} class="sheet queue">
  <header><strong>{$t("Queue")}</strong><button aria-label={$t("Done")} onclick={()=>queuePanel.close()}><X/></button></header>
  {#each playerQueue as entry,i}
    <div class="queue-line">
      <button class:active={i===playerIndex} onclick={()=>seekQueue(i)}><TrackArtwork track={entry}/><span>{title(entry)}<small>{artist(entry)}</small></span></button>
      {#if i!==playerIndex}<button aria-label={$t("Remove")} onclick={()=>{playerQueue.splice(i,1);if(i<playerIndex)playerIndex--;resetRandomOrder();}}><X size={19}/></button>{/if}
    </div>
  {/each}
</dialog>
<dialog bind:this={artistPanel} class="sheet artist-view">
  {#if featured}
    {@const person=featured}
    <header><TrackArtwork track={person}/><div><strong>{person.artist}</strong><small>{bio?.area||person.album}</small></div><button aria-label={$t('Done')} onclick={()=>artistPanel.close()}><X/></button></header>
    {#if bio?.tags.length}<p>{'MusicBrainz'} · {bio.tags.join(' · ')}</p>{/if}
    <button onclick={()=>{artistPanel.close();expanded=false;void navigate('Search',person.artist);}}><Search/>{$t("Search the Napstr network")}</button>
    {#each artistTracks.slice(0,10) as item}<button onclick={()=>{artistPanel.close();void activateTrack(item,artistTracks);}}><TrackArtwork track={item}/>{title(item)}</button>{/each}
  {/if}
</dialog>
<dialog bind:this={profilePanel} class="sheet">
  <header><img width="124" src="/napstr-logo-small.png" alt="Napstr"/><button aria-label={$t("Done")} onclick={()=>profilePanel.close()}><X/></button></header>
  <button onclick={()=>{profilePanel.close();showPairing();}}><Settings/>{$t("Settings")}</button>
  <button onclick={()=>{profilePanel.close();void navigate('Your Library');}}><CircleArrowDown/>{$t("Downloads")}</button>
  <button onclick={()=>{profilePanel.close();void navigate('Your Library');showLikedTracks();}}><Heart/>{$t("Liked music")}</button>
  <button onclick={()=>{profilePanel.close();void showPodcasts();}}><Podcast/>{$t("Podcasts")}</button>
  <button onclick={()=>{profilePanel.close();void showAudiobooks();}}><BookOpen/>{$t("Audiobooks")}</button>
  {#if recent.length}<h3>{$t("Recently played")}</h3>
    {#each recent as item}<button onclick={()=>{profilePanel.close();void activateTrack(item,recent);}}><TrackArtwork track={item}/>{title(item)}</button>{/each}
  {/if}
</dialog>

<dialog bind:this={playlistDialog} class="pairing-dialog">
  <h2>{$t("Add to playlist")}</h2>
  {#each lists as list}<button class="list-option" onclick={()=>changeList(list.name)}>{list.items.some(t=>t.fileId===playlistTrack?.fileId)?'✓ ': '+ '}{list.name}</button>{/each}
  <form onsubmit={e=>{e.preventDefault();changeList(newName.trim());}}>
    <input aria-label={$t("Playlist name")} placeholder={$t("New playlist")} maxlength="48" bind:value={newName}/>
    <div class="dialog-actions"><button type="button" onclick={()=>playlistDialog.close()}>{$t("Cancel")}</button><button disabled={!newName.trim() || lists.some(l=>l.name===newName.trim())}>{$t("Create")}</button></div>
  </form>
</dialog>
<dialog bind:this={pairingDialog} class="pairing-dialog" aria-labelledby="pairing-heading">
  <h2 id="pairing-heading">{$t("Settings")}</h2>
  {#if standalone}
    <LanguageSelect />
    <h3>{$t("Standalone mode")}</h3>
    <p>{$t("Playback starts over Tor before verification. Download keeps a verified copy offline.")}</p>
    <button class="list-option" onclick={()=>{pairingDialog.close();activeTab='music';pairScreen=true;}}>{$t("Connect with a pairing code")}</button>
  {:else if status.paired}
  <LanguageSelect />
  <h3>{$t("Your Napstr connection")}</h3>
  <p class="connected-name">{status.desktopName || 'Napstr'}</p>
  <p>{status.connected ? $t("Connected") : $t("Offline")} · {status.streamOnly ? $t("Read-only access") : $t("Full access")}</p>
  <p>{$t("Napstr must stay running to browse and fetch audio. Cached music can play offline.")}</p>
  <p>{$t("Disconnecting will require a new pairing code to connect again.")}</p>
  {/if}
  <div class="dialog-actions">{#if status.paired}<button class="disconnect-button" onclick={forgetDesktop}>{$t("Disconnect")}</button>{/if}<button onclick={() => pairingDialog.close()}>{$t("Done")}</button></div>
</dialog>

<audio
  bind:this={audio}
  onplay={() => { playing = true; syncSystemMedia(); }}
  onpause={() => { playing = false; syncSystemMedia(); }}
  ontimeupdate={updatePlaybackPosition}
  onloadedmetadata={() => timing.request()}
  ondurationchange={() => timing.request()}
  onended={handleTrackEnded}
  onerror={() => {
    if (activeMedia === 'podcast' && currentPodcast) error = msg("This device could not play {p0}.", { p0: currentPodcast.title });
    else if (current) {
      retryTrack=true;
      error = msg("This device could not decode {p0} audio.", { p0: current.format });
    }
  }}
></audio>
