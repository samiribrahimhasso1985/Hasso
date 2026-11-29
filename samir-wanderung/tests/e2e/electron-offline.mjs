// Desktop (Electron) offline test: stable origin ssbn://app, package download in the desktop app,
// persistence across an app restart, Offline Mode map from the package, and behaviour with Chromium network emulation offline.
// Usage: xvfb-run -a node tests/e2e/electron-offline.mjs
import { createRequire } from 'node:module';
import { existsSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
const require = createRequire(import.meta.url);
const { _electron: electron } = require('playwright');
const { PNG } = require('pngjs');

const HOME = '/tmp/claude-0/ssbn-electron-home'; rmSync(HOME, { recursive: true, force: true }); mkdirSync(HOME, { recursive: true });
// CI/sandbox only: if outbound HTTPS goes through a TLS-intercepting proxy, trust its CA in this test profile's
// NSS store (verification stays on). On a normal PC this block does nothing.
const PROXY_CA = process.env.SSBN_TEST_PROXY_CA || '/root/.ccr/agent-proxy-ca.crt';
if (existsSync(PROXY_CA)) {
  const db = `sql:${HOME}/.pki/nssdb`; mkdirSync(`${HOME}/.pki/nssdb`, { recursive: true }); writeFileSync(`${HOME}/.pw`, '');
  execFileSync('certutil', ['-d', db, '-N', '-f', `${HOME}/.pw`]); execFileSync('certutil', ['-d', db, '-A', '-t', 'C,,', '-n', 'proxy-ca', '-i', PROXY_CA, '-f', `${HOME}/.pw`]);
}
const OUT = 'docs/screenshots/desktop'; mkdirSync(OUT, { recursive: true });
const results = [];
const rec = (name, ok, detail = '') => { results.push({ name, ok, detail }); console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' — ' + detail : ''}`); };
async function step(name, fn) { try { rec(name, true, (await fn()) ?? ''); } catch (e) { rec(name, false, String(e.message).split('\n')[0].slice(0, 300)); } }
const ELECTRON = require('electron'); // path to the project's Electron binary
const launch = (extra = []) => electron.launch({ executablePath: ELECTRON, args: ['.', ...extra, '--no-sandbox', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'], env: { ...process.env, HOME, XDG_CONFIG_HOME: `${HOME}/.config`, NODE_USE_ENV_PROXY: '1' }, timeout: 120000 });
const colours = async (page) => { const png = PNG.sync.read(await page.locator('[data-testid=map]').first().screenshot()); const s = new Set(); for (let i = 0; i < png.data.length; i += 28) s.add((png.data[i] >> 4) << 8 | (png.data[i + 1] >> 4) << 4 | png.data[i + 2] >> 4); return s.size; };

let app = await launch(); let page = await app.firstWindow(); page.setDefaultTimeout(90000);
await step('App opens on the stable origin ssbn://app', async () => {
  await page.waitForSelector('text=SSBN'); const o = await page.evaluate(() => location.origin + ' ' + location.href);
  if (!o.startsWith('ssbn://app')) throw new Error(o); return o;
});
await step('API reachable through the ssbn:// protocol', async () => { const s = await page.evaluate(async () => (await fetch('/api/trails-db/countries')).status); if (s !== 200) throw new Error(`status ${s}`); return 'GET /api/trails-db/countries → 200'; });
await step('OPFS available (secure context)', async () => { const ok = await page.evaluate(async () => { const r = await navigator.storage.getDirectory(); return isSecureContext && !!r; }); if (!ok) throw new Error('no OPFS'); return 'isSecureContext + navigator.storage.getDirectory()'; });
// Packages are built by an SSBN server (the desktop app itself has no osmium/PostGIS on a normal PC):
// configure it like a user does in Settings → Server.
const SERVER = process.env.SSBN_SERVER || 'http://127.0.0.1:8787';
await step('Configure SSBN server address (Settings → Server) and reach it via CORS', async () => {
  await page.evaluate((s) => localStorage.setItem('sw.apiBase', s), SERVER); await page.reload(); await page.waitForSelector('[data-testid=lang-select]');
  const r = await page.evaluate(async (s) => { const x = await fetch(s + '/api/offline/capabilities'); return [x.status, await x.text()]; }, SERVER);
  if (r[0] !== 200) throw new Error(String(r)); return `${SERVER} → ${r[1].slice(0, 90)}`;
});
let pkgName = 'Desktop test package';
await step('Download a map package in the desktop app', async () => {
  await page.evaluate(() => { location.hash = '#/offline'; });
  await page.waitForSelector('.maplibregl-canvas'); await page.waitForTimeout(4000);
  await page.getByRole('button', { name: /Draw rectangle/ }).click();
  const b = await page.locator('[data-testid=map]').boundingBox(); const cx = b.x + b.width / 2, cy = b.y + b.height / 2;
  await page.mouse.click(cx - 16, cy - 16); await page.mouse.click(cx + 16, cy + 16);
  await page.waitForSelector('[data-testid=estimate-total]');
  await page.fill('input[placeholder^="e.g."]', pkgName);
  await page.click('[data-testid=download-map]');
  await page.waitForSelector('[data-testid=package-ready]', { timeout: 900000 });
  await page.screenshot({ path: `${OUT}/01-desktop-package-ready.png` });
  return (await page.locator('[data-testid=package-list] li').first().innerText()).replace(/\s+/g, ' ').slice(0, 160);
});
await app.close();

app = await launch(); page = await app.firstWindow(); page.setDefaultTimeout(90000);
await step('After restart: package still present (origin stable across launches)', async () => {
  await page.evaluate(() => { location.hash = '#/offline'; });
  await page.waitForSelector('[data-testid=package-list] li');
  const t = await page.locator('[data-testid=package-list] li').first().innerText();
  if (!t.includes(pkgName) || !t.includes('ready')) throw new Error(t.slice(0, 120));
  await page.getByRole('button', { name: 'Verify' }).first().click(); await page.waitForSelector('text=SHA-256 OK', { timeout: 60000 });
  return 'ready + SHA-256 verified after relaunch';
});
await app.close();
// No internet: every external request goes to an unreachable proxy (loopback — the app's own embedded server — stays
// reachable, like Wi-Fi without internet). navigator.onLine stays true, so the app must detect the failure itself.
const external = [];
// loopback (the app's embedded server) is bypassed by default
app = await launch(['--proxy-server=http://127.0.0.1:9']); page = await app.firstWindow(); page.setDefaultTimeout(90000);
let offlineOn = false; const before = [];
// Every external request *issued* (not only finished) is recorded; after Offline Mode is on there must be none.
page.on('request', (r) => { const u = new URL(r.url()); if (/^https?:$/.test(u.protocol) && u.hostname !== '127.0.0.1') (offlineOn ? external : before).push(r.url()); });
await step('No internet — app detects failing map, offers Offline Mode, map from package', async () => {
  await page.waitForSelector('[data-testid=lang-select]');
  await page.evaluate(() => { location.hash = '#/planner'; });
  // Electron's network emulation does not change navigator.onLine (like Wi-Fi without internet): the app must notice
  // that the online map fails and offer Offline Mode.
  await page.waitForSelector('[data-testid=suggest-offline]', { timeout: 60000 });
  await page.click('[data-testid=suggest-offline-on]'); offlineOn = true;
  await page.waitForSelector('[data-testid=offline-map-badge]', { timeout: 60000 }); await page.waitForTimeout(8000);
  const n = await colours(page); await page.screenshot({ path: `${OUT}/02-desktop-offline-map.png` });
  if (n < 20) throw new Error(`map empty (${n})`);
  const online = await page.evaluate(() => navigator.onLine);
  return `navigator.onLine=${online} (unchanged); suggestion shown and accepted; ${n} colours; ${await page.locator('[data-testid=offline-map-badge]').innerText()}`;
});
await step('Reload of the app window while network is disabled', async () => {
  await page.reload(); await page.waitForSelector('text=SSBN', { timeout: 60000 });
  await page.evaluate(() => { location.hash = '#/planner'; }); await page.waitForSelector('[data-testid=offline-map-badge]', { timeout: 60000 });
  return 'app shell served by the embedded local server';
});
await step('No external request issued while Offline Mode was active', async () => { if (external.length) throw new Error(`${external.length}: ` + external.slice(0, 3).join(', ')); return `0 requests after switching on (${before.length} failed online attempts before detection)`; });
await app.close();
writeFileSync('test-results/electron-offline.json', JSON.stringify({ at: new Date().toISOString(), results }, null, 2));
console.log(`${results.filter((r) => r.ok).length}/${results.length} passed`);
