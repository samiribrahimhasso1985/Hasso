// Europe Hiking Explorer: verify each country (DE, AT, CH) independently — stats, search, route detail,
// elevation profile, GPX export, and the selected OSM route drawn on the 3D terrain map.
// Usage: BASE=http://127.0.0.1:8787 node tests/e2e/trails-3d.mjs
import { createRequire } from 'node:module';
import { mkdirSync, writeFileSync } from 'node:fs';
const require = createRequire(import.meta.url);
const { chromium } = require('playwright');
const { PNG } = require('pngjs');

const BASE = process.env.BASE || 'http://127.0.0.1:8787';
const OUT = 'docs/screenshots/trails'; mkdirSync(OUT, { recursive: true }); mkdirSync('test-results', { recursive: true });
const browser = await chromium.launch({ args: ['--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'] });
const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 }, acceptDownloads: true })).newPage();
page.setDefaultTimeout(90000);
const results = [];
const CASES = [
  { cc: 'DE', q: 'Rennsteig' },
  { cc: 'AT', q: 'Voralpenweg' },
  { cc: 'CH', q: 'Via Alpina' },
];
// Pixels of the selected-route colour in a screenshot of the map (route highlight drawn on the terrain).
async function highlightPixels() {
  const png = PNG.sync.read(await page.locator('[data-testid=map]').screenshot()); let n = 0;
  for (let i = 0; i < png.data.length; i += 4) { const [r, g, b] = [png.data[i], png.data[i + 1], png.data[i + 2]]; if (g > 150 && b > 140 && r < 110) n++; }
  return n;
}
await page.goto(`${BASE}/#/trails`);
for (const c of CASES) {
  const t0 = Date.now(); const r = { country: c.cc, query: c.q };
  try {
    const before = await page.locator('[data-testid=country-stats]').innerText().catch(() => '');
    await page.click(`[data-testid=country-${c.cc}]`);
    await page.waitForFunction((b) => { const t = document.querySelector('[data-testid=country-stats]')?.textContent ?? ''; return t && t !== b.replace(/\n/g, ''); }, before).catch(() => {});
    await page.waitForTimeout(1500);
    r.stats = (await page.locator('[data-testid=country-stats]').innerText()).replace(/\s+/g, ' ').slice(0, 200);
    await page.fill('[data-testid=trail-search]', c.q);
    await page.waitForSelector('[data-testid=trail-item]', { timeout: 60000 }); await page.waitForTimeout(1500);
    r.results = await page.locator('[data-testid=trail-item]').count();
    r.first = (await page.locator('[data-testid=trail-item]').first().innerText()).replace(/\s+/g, ' ');
    await page.locator('[data-testid=trail-item]').first().click();
    await page.waitForSelector('[data-testid=trail-detail]');
    await page.waitForSelector('svg[aria-label="Elevation profile"]', { timeout: 90000 });
    await page.waitForTimeout(9000); // camera flight + DEM/vector tiles
    r.detail = (await page.locator('[data-testid=trail-detail]').innerText()).replace(/\s+/g, ' ').slice(0, 260);
    r.pitch = await page.evaluate(() => document.querySelector('.maplibregl-canvas') ? 'canvas ok' : 'no canvas');
    r.highlightPixels = await highlightPixels();
    const [dl] = await Promise.all([page.waitForEvent('download'), page.click('[data-testid=dl-gpx]')]);
    const gpxPath = `test-results/${c.cc}-route.gpx`; await dl.saveAs(gpxPath);
    const gpx = (await import('node:fs')).readFileSync(gpxPath, 'utf8');
    r.gpxPoints = (gpx.match(/<trkpt /g) ?? []).length; r.gpxLicence = gpx.includes('odbl');
    await page.screenshot({ path: `${OUT}/${c.cc}-route-3d.png` });
    r.ok = r.results > 0 && r.highlightPixels > 200 && r.gpxPoints > 10 && r.gpxLicence;
  } catch (e) { r.ok = false; r.error = String(e.message).split('\n')[0]; await page.screenshot({ path: `${OUT}/${c.cc}-error.png` }).catch(() => {}); }
  r.seconds = Math.round((Date.now() - t0) / 1000);
  console.log(`${r.ok ? 'PASS' : 'FAIL'} ${c.cc}`, JSON.stringify(r)); results.push(r);
}
writeFileSync('test-results/trails-3d.json', JSON.stringify(results, null, 2));
await browser.close();
