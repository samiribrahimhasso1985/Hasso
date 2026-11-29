// Offline map packages: estimate → build (background job) → serve files with HTTP Range (resumable downloads).
import { spawn } from 'node:child_process';
import { createReadStream, existsSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { randomBytes } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { HttpError, isNum, validLonLat } from './lib.mjs';
import { LEVELS, tileCover, areaKm2 } from '../pipeline/build-package.mjs';

const DATA = process.env.TRAIL_DATA || '/home/user/trail-data';
const PKG = join(DATA, 'packages'); mkdirSync(PKG, { recursive: true });
const BUILDER = fileURLToPath(new URL('../pipeline/build-package.mjs', import.meta.url));
const running = new Map();

export function validatePolygon(p) {
  if (!p || p.type !== 'Polygon' || !Array.isArray(p.coordinates?.[0])) throw new HttpError(400, 'invalid_polygon');
  const ring = p.coordinates[0];
  if (ring.length < 4 || ring.length > 200) throw new HttpError(400, 'invalid_polygon');
  for (const c of ring) if (!Array.isArray(c) || !validLonLat(c[0], c[1])) throw new HttpError(400, 'invalid_polygon');
  return { type: 'Polygon', coordinates: [ring.map(([x, y]) => [+x, +y])] };
}

// Average tile sizes measured from real downloads (bytes), refined from built packages.
const AVG = { vector: [0, 2000, 2000, 3000, 6000, 12000, 20000, 28000, 34000, 38000, 40000, 42000, 36000, 30000, 24000], dem: 95000 };
function learnedAverages() {
  const samples = { vector: [], dem: [] };
  for (const id of existsSync(PKG) ? readdirSync(PKG) : []) {
    const f = join(PKG, id, 'manifest.json'); if (!existsSync(f)) continue;
    const m = JSON.parse(readFileSync(f, 'utf8'));
    const v = m.files.find((x) => x.name === 'vector.pmtiles'), d = m.files.find((x) => x.name === 'dem.pmtiles');
    if (v && m.counts.vectorTiles) samples.vector.push(v.bytes / m.counts.vectorTiles);
    if (d && m.counts.demTiles) samples.dem.push(d.bytes / m.counts.demTiles);
  }
  const avg = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : null);
  return { vectorPerTile: avg(samples.vector), demPerTile: avg(samples.dem), basedOn: samples.vector.length };
}

export function estimate({ polygon, level }) {
  const L = LEVELS[level]; if (!L) throw new HttpError(400, 'invalid_level');
  const poly = validatePolygon(polygon);
  const area = areaKm2(poly);
  const vt = tileCover(poly, L.vectorMax), dt = tileCover(poly, L.demMax);
  const learned = learnedAverages();
  const vBytes = learned.vectorPerTile ? vt.length * learned.vectorPerTile : vt.reduce((a, [z]) => a + (AVG.vector[z] ?? 30000), 0);
  const dBytes = dt.length * (learned.demPerTile ?? AVG.dem);
  // Trail data + graph + search scale with area; factor from built packages (~ bytes per km²), conservative default.
  const dataBytes = area * 60_000;
  const total = vBytes + dBytes + dataBytes + 1_500_000;
  return {
    level, levelLabel: L.label, areaKm2: Math.round(area * 10) / 10, maxAreaKm2: L.maxAreaKm2, allowed: area <= L.maxAreaKm2,
    tiles: { vector: vt.length, dem: dt.length }, zoom: { vector: L.vectorMax, dem: L.demMax },
    bytes: { vector: Math.round(vBytes), dem: Math.round(dBytes), trailsGraphSearch: Math.round(dataBytes), assets: 1_500_000, total: Math.round(total) },
    method: learned.basedOn ? `average tile sizes from ${learned.basedOn} built package(s)` : 'default average tile sizes (no package built yet)',
    warning: total > 300e6 ? 'Large download (> 300 MB). Use Wi-Fi and check free storage.' : null,
  };
}

export function create({ name, polygon, level }) {
  const est = estimate({ polygon, level });
  if (!est.allowed) throw new HttpError(400, 'area_too_large', est);
  const id = `pkg_${Date.now().toString(36)}_${randomBytes(3).toString('hex')}`;
  const dir = join(PKG, id); mkdirSync(dir, { recursive: true });
  const spec = { id, name: String(name ?? 'Hiking area').slice(0, 80), level, polygon: validatePolygon(polygon) };
  writeFileSync(join(dir, 'spec.json'), JSON.stringify(spec));
  writeFileSync(join(dir, 'progress.json'), JSON.stringify({ step: 'queued', done: 0, total: 0 }));
  const child = spawn(process.execPath, [BUILDER, join(dir, 'spec.json')], { stdio: ['ignore', 'ignore', 'pipe'], env: process.env });
  running.set(id, child); child.on('exit', () => running.delete(id));
  return { id, estimate: est };
}

export function info(id) {
  if (!/^pkg_[a-z0-9_]+$/.test(id)) throw new HttpError(400, 'invalid_id');
  const dir = join(PKG, id); if (!existsSync(dir)) throw new HttpError(404, 'not_found');
  const progress = existsSync(join(dir, 'progress.json')) ? JSON.parse(readFileSync(join(dir, 'progress.json'), 'utf8')) : null;
  const manifest = existsSync(join(dir, 'manifest.json')) ? JSON.parse(readFileSync(join(dir, 'manifest.json'), 'utf8')) : null;
  return { id, progress, manifest, building: running.has(id) };
}

export function list() {
  return readdirSync(PKG).filter((d) => d.startsWith('pkg_')).map((id) => { try { const i = info(id); return { id, name: i.manifest?.name ?? JSON.parse(readFileSync(join(PKG, id, 'spec.json'), 'utf8')).name, status: i.progress?.step, createdAt: i.manifest?.createdAt ?? null, bytes: i.manifest?.files.reduce((a, f) => a + f.bytes, 0) ?? null }; } catch { return null; } }).filter(Boolean);
}

/** Newer OSM data available for a package's countries than what it was built from? */
export async function updateCheck(id, qCountries) {
  const i = info(id); if (!i.manifest) throw new HttpError(409, 'not_ready');
  const newer = i.manifest.countries.filter((c) => qCountries[c.code] && c.osmDataTimestamp && new Date(qCountries[c.code]) > new Date(c.osmDataTimestamp));
  return { id, updateAvailable: newer.length > 0, countries: newer.map((c) => ({ code: c.code, packageData: c.osmDataTimestamp, serverData: qCountries[c.code] })) };
}

const FILE_TYPES = { 'vector.pmtiles': 'application/octet-stream', 'dem.pmtiles': 'application/octet-stream', 'trails.geojson.gz': 'application/gzip', 'trails.gpkg': 'application/geopackage+sqlite3', 'graph.json.gz': 'application/gzip', 'search.json.gz': 'application/gzip', 'assets.json.gz': 'application/gzip', 'manifest.json': 'application/json' };
export function serveFile(req, res, id, name) {
  if (!/^pkg_[a-z0-9_]+$/.test(id) || !FILE_TYPES[name]) throw new HttpError(400, 'invalid_file');
  const f = join(PKG, id, name); if (!existsSync(f)) throw new HttpError(404, 'not_found');
  const size = statSync(f).size; const range = req.headers.range?.match(/^bytes=(\d+)-(\d*)$/);
  const headers = { 'content-type': FILE_TYPES[name], 'accept-ranges': 'bytes', 'cache-control': 'no-store', 'content-disposition': `attachment; filename="${name}"` };
  if (range) {
    const start = +range[1], end = range[2] ? Math.min(+range[2], size - 1) : size - 1;
    if (!isNum(start) || start >= size) { res.writeHead(416, { 'content-range': `bytes */${size}` }); return res.end(); }
    res.writeHead(206, { ...headers, 'content-length': end - start + 1, 'content-range': `bytes ${start}-${end}/${size}` });
    return createReadStream(f, { start, end }).pipe(res);
  }
  res.writeHead(200, { ...headers, 'content-length': size });
  createReadStream(f).pipe(res);
}
