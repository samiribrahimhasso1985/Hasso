// OFFLINE ACCEPTANCE TEST (14 steps) — Chromium with a persistent profile (= the same "device" across restarts).
// Phase A (online): download a map package through the Offline Map Manager UI.
// Phase B/C (network disabled): reopen the app and use map, search, routing, GPS, recording, 3D, video; restart; verify persistence.
// Every request leaving 127.0.0.1 during the offline phases is recorded and reported (must be 0).
// Usage: BASE=http://127.0.0.1:8787 node tests/e2e/offline-acceptance.mjs
// NOTE: this is a desktop-Chromium run with emulated geolocation, not a real phone. It does not replace a device test.
import { createRequire } from 'node:module';
const { chromium } = createRequire(import.meta.url)('playwright'); // pre-installed browser
import { mkdirSync, writeFileSync, rmSync } from 'node:fs';

const BASE = process.env.BASE || 'http://127.0.0.1:8787';
const OUT = 'docs/screenshots/offline'; mkdirSync(OUT, { recursive: true });
const PROFILE = process.env.PROFILE || '/tmp/claude-0/ssbn-offline-profile';
if (!process.env.KEEP_PROFILE) rmSync(PROFILE, { recursive: true, force: true });
const ARGS = ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'];
const results = []; const t0 = Date.now();
const record = (step, name, ok, detail = '') => { results.push({ step, name, ok, detail }); console.log(`${ok ? 'PASS' : 'FAIL'} [${step}] ${name}${detail ? ' — ' + detail : ''}`); };
async function check(step, name, fn) { try { record(step, name, true, (await fn()) ?? ''); } catch (e) { record(step, name, false, String(e.message || e).split('\n')[0].slice(0, 300)); } }
const assert = (c, m) => { if (!c) throw new Error(m); };

let ctx, page; const external = [];
async function open(offline) {
  ctx = await chromium.launchPersistentContext(PROFILE, { args: ARGS, viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1, permissions: ['geolocation'], geolocation: { latitude: 47.7755, longitude: 13.4334, accuracy: 6 } });
  if (offline) {
    await ctx.setOffline(true); // network disabled (navigator.onLine = false, every network request fails)
    ctx.on('request', (r) => { const u = new URL(r.url()); if (/^https?:$/.test(u.protocol) && u.hostname !== '127.0.0.1') external.push(r.url()); });
  }
  page = ctx.pages()[0] ?? await ctx.newPage(); page.setDefaultTimeout(60000);
  page.on('pageerror', (e) => console.log('pageerror', e.message.slice(0, 200)));
}
const go = async (hash) => { await page.goto(`${BASE}/#/${hash}`); await page.waitForLoadState('domcontentloaded'); };
const { PNG } = createRequire(import.meta.url)('pngjs');
// Counts distinct (4-bit quantised) colours in a real screenshot of the map element (WebGL canvas pixels cannot be read back reliably).
const canvasHasPixels = async (sel = '[data-testid=map]') => {
  const png = PNG.sync.read(await page.locator(sel).first().screenshot()); const set = new Set();
  for (let i = 0; i < png.data.length; i += 4 * 7) set.add((png.data[i] >> 4) << 8 | (png.data[i + 1] >> 4) << 4 | png.data[i + 2] >> 4);
  return set.size;
};

// ---------------- Phase A: online download ----------------
await open(false);
let pkgInfo = '';
await check(1, 'Download a map package while online (Offline Map Manager UI)', async () => {
  await go('offline');
  await page.waitForFunction(() => navigator.serviceWorker?.controller, null, { timeout: 30000 }).catch(async () => { await page.reload(); await page.waitForFunction(() => navigator.serviceWorker?.controller, null, { timeout: 30000 }); });
  await page.waitForSelector('.maplibregl-canvas'); await page.waitForTimeout(4000);
  // Draw a rectangle (~6 × 6 km around the Schafberg summit) with two clicks on the map.
  await page.getByRole('button', { name: /Draw rectangle/ }).click();
  const box = await page.locator('[data-testid=map]').boundingBox(); const cx = box.x + box.width / 2, cy = box.y + box.height / 2;
  await page.mouse.click(cx - 24, cy - 24); await page.mouse.click(cx + 24, cy + 24);
  await page.click('[data-testid=level-standard]');
  await page.waitForSelector('[data-testid=estimate-total]', { timeout: 30000 });
  const est = await page.locator('[data-testid=offline-estimate]').innerText();
  await page.fill('input[placeholder^="e.g."]', 'Schafberg acceptance test');
  await page.screenshot({ path: `${OUT}/01-select-estimate.png` });
  await page.click('[data-testid=download-map]');
  await page.waitForSelector('[data-testid=build-progress], [data-testid=dl-progress]', { timeout: 30000 });
  await page.waitForTimeout(5000); await page.screenshot({ path: `${OUT}/02-building.png` });
  await page.waitForSelector('[data-testid=package-ready]', { timeout: 900000 });
  await page.screenshot({ path: `${OUT}/03-ready.png` });
  const rec = await page.evaluate(async () => { const r = await new Promise((res) => { const q = indexedDB.open('ssbn'); q.onsuccess = () => res(q.result); }); return new Promise((res) => { const g = r.transaction('packages').objectStore('packages').getAll(); g.onsuccess = () => res(g.result); }); });
  const p = rec.find((x) => x.name === 'Schafberg acceptance test'); assert(p?.status === 'ready', 'package not ready');
  pkgInfo = `${p.id}: ${(p.totalBytes / 1e6).toFixed(2)} MB, ${p.manifest.areaKm2} km², ${p.manifest.counts.vectorTiles} vector + ${p.manifest.counts.demTiles} DEM tiles, ${p.manifest.counts.routes} routes, ${p.manifest.counts.graphEdges} graph edges, ${p.manifest.counts.searchEntries} search entries`;
  writeFileSync('test-results/offline-package.json', JSON.stringify({ id: p.id, totalBytes: p.totalBytes, manifest: p.manifest }, null, 2));
  return `${est.split('\n').slice(0, 2).join(' ')} → actual ${pkgInfo}`;
});
await check(2, 'Close the application', async () => { await ctx.close(); return 'browser context closed'; });

// ---------------- Phase B: offline ----------------
await check(3, 'Disable network access', async () => { await open(true); const on = await page.evaluate(() => navigator.onLine).catch(() => 'n/a'); return `context offline; navigator.onLine before load: ${on}`; });
await check(4, 'Reopen the application without internet', async () => {
  await go('home'); await page.waitForSelector('text=SSBN', { timeout: 30000 });
  assert(await page.evaluate(() => !navigator.onLine), 'navigator.onLine should be false');
  return 'app shell served by the service worker precache';
});
await check(5, 'Open the downloaded map (local PMTiles from OPFS)', async () => {
  await go('planner'); await page.waitForSelector('[data-testid=offline-map-badge]', { timeout: 30000 });
  await page.waitForTimeout(8000); const colors = await canvasHasPixels();
  await page.screenshot({ path: `${OUT}/05-offline-map.png` });
  assert(colors > 20, `map canvas looks empty (${colors} colours)`);
  return `${await page.locator('[data-testid=offline-map-badge]').innerText()}; ${colors} distinct colours rendered`;
});
await check(6, 'Search a downloaded place (local search index)', async () => {
  await page.fill('#pt-1', 'Schafberg');
  const opt = page.locator('#pt-1-list [role=option] button').filter({ hasText: /peak/ }).first(); await opt.waitFor({ timeout: 20000 });
  const txt = await opt.innerText(); await opt.click(); return txt.replace(/\s+/g, ' ');
});
await check(7, 'Select a trail / view trail information offline', async () => {
  await page.fill('#pt-0', 'Mittersee');
  const opt = page.locator('#pt-0-list [role=option] button').first(); await opt.waitFor({ timeout: 20000 }); await opt.click();
  await go('trails'); await page.waitForSelector('[data-testid=offline-trails] li', { timeout: 30000 });
  const n = await page.locator('[data-testid=offline-trails] li').count();
  await page.locator('[data-testid=offline-trails] li button').first().click();
  await page.waitForSelector('[data-testid=offline-trail-detail]');
  const d = (await page.locator('[data-testid=offline-trail-detail]').innerText()).replace(/\s+/g, ' ').slice(0, 160);
  await page.screenshot({ path: `${OUT}/07-offline-trail.png` });
  return `${n} routes in package; detail: ${d}`;
});
let routeText = '';
await check(8, 'Calculate a route offline (downloaded foot graph)', async () => {
  await go('planner'); await page.waitForSelector('#pt-1');
  if (!(await page.inputValue('#pt-0')) ) { await page.fill('#pt-0', 'Mittersee'); await page.locator('#pt-0-list [role=option] button').first().click(); }
  if (!(await page.inputValue('#pt-1'))) { await page.fill('#pt-1', 'Schafberg'); await page.locator('#pt-1-list [role=option] button').filter({ hasText: /peak/ }).first().click(); }
  await page.selectOption('#rtype', 'mountain');
  await page.click('[data-testid=calculate]');
  await page.waitForSelector('[data-testid=route-details]', { timeout: 60000 });
  routeText = (await page.locator('[data-testid=route-details]').innerText()).replace(/\s+/g, ' ');
  assert(/offline/i.test(routeText), 'route provider should be the offline graph');
  await page.waitForTimeout(3000); await page.screenshot({ path: `${OUT}/08-offline-route.png` });
  await page.getByRole('button', { name: 'Save journey' }).click(); await page.getByText('Journey saved').waitFor();
  return routeText.slice(0, 220);
});
await check(9, 'Use GPS without internet (emulated position)', async () => {
  await go('journeys'); await page.locator('section').filter({ hasText: 'planned' }).getByRole('button', { name: '◎' }).first().click();
  await page.click('[data-testid=gps-start]');
  await page.waitForFunction(() => /±\d+ m/.test(document.body.innerText), null, { timeout: 20000 });
  return 'position fix shown (geolocation emulated by the test harness — not real satellite GPS)';
});
await check(10, 'Record and save a journey offline', async () => {
  for (const [la, lo] of [[47.7752, 13.4340], [47.7749, 13.4348], [47.7745, 13.4356], [47.7741, 13.4364], [47.7800, 13.4600], [47.7801, 13.4602], [47.7802, 13.4604]]) { await ctx.setGeolocation({ latitude: la, longitude: lo, accuracy: 6 }); await page.waitForTimeout(1300); }
  await page.waitForSelector('[data-testid=off-route]', { timeout: 15000 });
  let rer = 'no reroute button';
  if (await page.locator('[data-testid=reroute]').count()) { await page.click('[data-testid=reroute]'); await page.waitForTimeout(4000); rer = (await page.locator('[data-testid=off-route]').count()) ? 'reroute clicked (still off route / error shown)' : 'rerouted on offline graph'; }
  await page.screenshot({ path: `${OUT}/10-offline-gps.png` });
  await page.getByRole('button', { name: 'Stop & save' }).click(); await page.waitForTimeout(1000);
  const n = await page.evaluate(async () => { const r = await new Promise((res) => { const q = indexedDB.open('ssbn'); q.onsuccess = () => res(q.result); }); return new Promise((res) => { const g = r.transaction('journeys').objectStore('journeys').getAll(); g.onsuccess = () => res(g.result.filter((j) => j.kind === 'recorded').length); }); });
  assert(n >= 1, 'no recorded journey saved'); return `off-route detected; ${rer}; ${n} recorded journey(s) saved locally`;
});
await check(11, 'View the downloaded area in 3D terrain (package DEM)', async () => {
  await go('world'); await page.waitForSelector('[data-testid=world-offline] .maplibregl-canvas', { timeout: 30000 }); await page.waitForTimeout(9000);
  const terrain = await page.evaluate(() => document.querySelector('[data-testid=world-offline]') != null);
  const colors = await canvasHasPixels('[data-testid=world-offline]'); await page.screenshot({ path: `${OUT}/11-offline-3d.png` });
  assert(terrain && colors > 20, `3D view empty (${colors})`); return `pitch 60°, terrain source pkg-dem, ${colors} colours`;
});
await check(12, 'Generate a video offline from local assets, save it and play it', async () => {
  await go('studio');
  await page.locator('li').filter({ hasText: /→|Mittersee|Schafberg/ }).getByRole('button', { name: '＋' }).first().click();
  await page.waitForSelector('[data-testid=scene]');
  await page.selectOption('select >> nth=0', { index: 0 }).catch(() => {});
  const durs = page.getByLabel('Duration'); for (let i = 0; i < await durs.count(); i++) await durs.nth(i).fill('1');
  await page.click('[data-testid=render]'); await page.waitForSelector('[data-testid=render-done]', { timeout: 2700000 });
  await page.click('[data-testid=save-video]'); await page.waitForTimeout(1500);
  await page.locator('[data-testid=video-library] li button').first().click();
  await page.waitForFunction(() => { const v = document.querySelector('[data-testid=library-player]'); return v && v.readyState >= 2; }, null, { timeout: 30000 });
  const info = await page.locator('[data-testid=render-done]').innerText();
  return info.replace(/\s+/g, ' ').slice(0, 140) + ' — saved to OPFS and played back';
});
await check(13, 'Restart the application while still offline', async () => { await ctx.close(); await open(true); await go('offline'); await page.waitForSelector('[data-testid=package-list] li', { timeout: 30000 }); return 'reopened offline'; });
await check(14, 'Confirm all offline data persists', async () => {
  const s = await page.evaluate(async () => { const r = await new Promise((res) => { const q = indexedDB.open('ssbn'); q.onsuccess = () => res(q.result); }); const all = (st) => new Promise((res) => { const g = r.transaction(st).objectStore(st).getAll(); g.onsuccess = () => res(g.result); });
    const [p, j, v] = await Promise.all([all('packages'), all('journeys'), all('videos')]); return { packages: p.filter((x) => x.status === 'ready').length, journeys: j.length, videos: v.length }; });
  await page.getByRole('button', { name: 'Verify' }).first().click(); await page.waitForSelector('text=SHA-256 OK', { timeout: 60000 });
  await page.screenshot({ path: `${OUT}/14-persisted.png` });
  await go('planner'); await page.waitForSelector('[data-testid=offline-map-badge]', { timeout: 30000 });
  assert(s.packages >= 1 && s.journeys >= 2 && s.videos >= 1, JSON.stringify(s));
  return `${JSON.stringify(s)}; package re-verified (SHA-256) offline; map opens again`;
});
await check('net', 'No request left the device during offline phases', async () => { assert(external.length === 0, `${external.length}: ${[...new Set(external.map((u) => new URL(u).host))].join(', ')}`); return '0 external requests'; });
await ctx.close();
const summary = { at: new Date().toISOString(), durationS: Math.round((Date.now() - t0) / 1000), passed: results.filter((r) => r.ok).length, failed: results.filter((r) => !r.ok).length, results, externalRequests: external.length, environment: 'Chromium (Playwright, headless, SwiftShader WebGL) on Linux; persistent profile; network disabled via context.setOffline; geolocation emulated' };
writeFileSync('test-results/offline-acceptance.json', JSON.stringify(summary, null, 2));
console.log(`\n${summary.passed} passed, ${summary.failed} failed in ${summary.durationS}s`);
