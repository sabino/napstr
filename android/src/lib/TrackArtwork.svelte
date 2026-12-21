<script lang="ts">
  import { ARTWORK_RETRY_MS, artworkFor, artworkHue, invalidateArtwork } from './artwork';
  import type { RemoteTrack } from './types';

  let { track, lookup = true, large = false, onartworkchange }: { track: RemoteTrack; lookup?: boolean; large?: boolean; onartworkchange?: (url: string) => void } = $props();
  let image = $state('');
  let failed = $state(false);
  let visible = $state(false);
  let retry = $state(0);
  let retryTimer: ReturnType<typeof setTimeout> | undefined;
  let hue = $derived(artworkHue(track.fileId));

  // A local, repeatable sleeve for tracks without a matching cover.
  const seed = $derived(parseInt(track.fileId.slice(-6), 16) || 0);
  const angle = $derived((seed % 100) - 50);

  function observe(node: HTMLElement) {
    const observer = new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting)) {
        visible = true;
        observer.disconnect();
      }
    }, { rootMargin: '150px' });
    observer.observe(node);
    return { destroy: () => observer.disconnect() };
  }

  function retryLater() {
    clearTimeout(retryTimer);
    if (retry < 2) retryTimer = setTimeout(() => { retry += 1; }, ARTWORK_RETRY_MS);
  }

  function imageFailed() {
    invalidateArtwork(track, image);
    failed = true;
    retryLater();
  }

  $effect(() => { track; retry = 0; });
  $effect(() => { onartworkchange?.(image && !failed ? image : ''); });

  $effect(() => {
    let alive = true;
    retry;
    image = '';
    failed = false;
    if (lookup && (large || visible)) artworkFor(track, large).then((url) => {
      if (!alive) return;
      image = url;
      if (!url) retryLater();
    });
    return () => { alive = false; clearTimeout(retryTimer); };
  });
</script>

<div use:observe class:large class="artwork" style={`--cover-hue:${hue}`}>
  {#if image && !failed}<img src={image} alt="" onerror={imageFailed} />{:else}
    <svg class="sleeve" viewBox="0 0 100 100" aria-hidden="true">
      <g transform={`rotate(${angle} 50 50)`} fill="none" stroke="currentColor">
        {#each Array(16) as _, i}
          {#if seed % 3 === 0}
            <circle cx={20 + seed % 60} cy="30" r={8 + 4*i} stroke-width={0.5 + i/8}/>
          {:else if seed % 3 === 1}
            <path d={`M-20 ${15+i*5} Q30 ${-55+i*6} 55 ${25+i*5} T130 ${18+i*3}`} stroke-width="2"/>
          {:else}
            <rect x={-15 + i*4} y={-15 + i*4} width={130-i*8} height={130-i*8} transform={`rotate(${i*3} 50 50)`} stroke-width="1.4"/>
          {/if}
        {/each}
      </g>
    </svg>
    <img class="fallback" src="/napstr-logo-small.png" alt="" />
  {/if}
</div>
