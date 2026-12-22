import { test, expect } from '@playwright/test';
import { mockNative, serveAudio } from './helpers/native.mjs';

test.use({ viewport: {width: 390, height: 844} });

test('Android opens without pairing, downloads, plays and saves a playlist', async ({page}) => {
  await mockNative(page, {platform:'android',paired:false});
  await page.route('**/fixture.wav',serveAudio);
  await page.addInitScript(() => {
    const original = window.__TAURI_INTERNALS__.invoke;
    let local = false;
    const track = {fileId:'a'.repeat(64), filename:'fixture.wav', title:'Demo track',artist:'Artist',album:'',format:'WAV',mime:'audio/wav',size:48000,tags:'',local:false,sources:[{pubkey:'b'.repeat(64),displayName:'Seed'}]};
    window.__TAURI_INTERNALS__.invoke = async (cmd,args) => {
      if (cmd==='saved_tracks') { if(args.remove) local=false; return local?[track.fileId]:[]; }
      if (cmd==='music_chart' && args.country==='global') return {payload:{from_ts:1796601600,to_ts:1797206400,recordings:[{artist_name:'Weekly artist',track_name:'Weekly track',listen_count:222}]}};
      if (cmd==='music_chart') return {feed:{updated:'2026-12-21', results:[{name:'Chart hit '+args.country,artistName:'Public artist',artworkUrl100:'https://is1-ssl.mzstatic.com/image/sample',genres:[{name:'Jazz'}]}]}};
      if (cmd==='companion_status') return {...await original(cmd,args),connected:true,endpointId:'standalone'};
      if (cmd==='remote_library') return {tracks:local?[{...track,local}]:[],total:Number(local)};
      if (cmd==='remote_search') return [{...track,local}];
      if (cmd==='remote_download') { local = true; return 'job'; }
      if (cmd==='remote_transfers') return [{...track,status:'Complete',progress:100}];
      return original(cmd,args);
    };
  });
  await page.goto('http://127.0.0.1:15174');
  await expect(page.locator('.standalone')).toBeVisible();
  await expect(page.locator('.shelf button').first()).toBeVisible();
  await expect(page.locator('.weekly')).toContainText('Listens: 222');
  await expect(page.locator('.chart-rail')).toContainText('Chart hit br');
  await page.getByLabel('Region').selectOption('jp');
  await expect(page.locator('.chart-rail')).toContainText('Chart hit jp');
  await page.locator('.shelf button').first().click();
  await expect.poll(()=>page.locator('audio').evaluate(a=>a.paused)).toBe(false);
  await page.locator('.expand').click();
  const heading = page.locator('.deck header strong');
  await expect(heading).toHaveText('Home');
  await expect.poll(() => heading.evaluate(el => el.clientWidth > 150)).toBe(true);
  await expect(page.locator('.deck').getByLabel('Download',{exact:true})).toBeVisible();
  await page.locator('.deck').getByLabel('Queue').click();
  await expect(page.locator('.queue')).toContainText('Demo track');
  await page.locator('.queue').getByLabel('Done').click();
  await page.locator('.deck').getByLabel('Play random').click();
  await page.locator('.deck').getByLabel('Repeat track').click();
  await expect(page.locator('.deck [aria-pressed=true]')).toHaveCount(2);
  await page.locator('.deck').getByLabel('More options').click();
  await page.locator('dialog[open]').getByRole('button',{name:'Download',exact:true}).click();
  await expect(page.locator('.deck').getByLabel('Remove download')).toBeVisible();
  await page.locator('.collapse').click();
  await page.getByRole('button',{name:'Your Library'}).click();
  await page.locator('.track-row').getByLabel('More options').click();
  await page.getByRole('button',{name:'Add to playlist'}).click();
  await page.getByPlaceholder('New playlist').fill('Road trip');
  await page.getByRole('button',{name:'Create'}).click();
  await page.getByRole('button',{name:'Road trip'}).click();
  await expect(page.locator('.track-row')).toContainText('Demo track');
  await page.locator('.app-nav button').nth(1).click();
  await page.getByRole('textbox',{name:'Search tracks'}).fill('Demo');
  await page.getByRole('textbox',{name:'Search tracks'}).press('Enter');
  await expect(page.locator('.track-row')).toHaveCount(1);
  await expect(page.locator('.track-row.remote')).toHaveCount(0);
  await page.getByLabel('Menu',{exact:true}).click();
  await page.locator('dialog[open]').getByRole('button',{name:'Settings'}).click();
  await page.getByRole('button',{name:'Connect with a pairing code'}).click();
  await expect(page.locator('.pair-screen')).toBeVisible();
});
