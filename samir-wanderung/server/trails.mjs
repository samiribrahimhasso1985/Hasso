// Europe Hiking Explorer API on PostgreSQL/PostGIS (tables from pipeline/schema.sql).
// If the database is not configured or unreachable, every endpoint answers 503 `trail_db_unavailable`
// and the rest of the app keeps working.
import pg from 'pg';
import { PNG } from 'pngjs';
import { execFile } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Cache, HttpError, upstream, isNum } from './lib.mjs';

const DB_URL = process.env.TRAILS_DATABASE_URL || 'postgres://ssbn:ssbn_dev@localhost:5432/ssbn_trails';
const pool = new pg.Pool({ connectionString: DB_URL, max: 6, idleTimeoutMillis: 30_000, connectionTimeoutMillis: 3000 });
pool.on('error', () => { /* reported per request */ });

async function q(sql, params = []) {
  try { return (await pool.query(sql, params)).rows; }
  catch (e) {
    if (['ECONNREFUSED', '28P01', '3D000', 'ENOTFOUND'].includes(e.code) || /connect|timeout/i.test(e.message)) throw new HttpError(503, 'trail_db_unavailable');
    throw e;
  }
}

const SAC = ['hiking', 'mountain_hiking', 'demanding_mountain_hiking', 'alpine_hiking', 'demanding_alpine_hiking', 'difficult_alpine_hiking'];
/** Estimated difficulty from the highest OSM sac_scale among member ways (mapper tags, not an official rating). */
export const difficultyFromSac = (s) => (!s ? 'unknown' : s === 'hiking' ? 'easy' : s === 'mountain_hiking' ? 'moderate' : s === 'demanding_mountain_hiking' ? 'hard' : 'alpine');
const DIFF_SAC = { easy: ['hiking'], moderate: ['mountain_hiking'], hard: ['demanding_mountain_hiking'], alpine: SAC.slice(3) };
const COUNTRY = /^(DE|AT|CH)$/;

export async function countries() {
  const rows = await q(`
    SELECT c.code, c.name, c.data_timestamp, c.imported_at, c.replication_seq, c.extract_url,
      (SELECT count(*) FROM hiking_routes r WHERE c.code = ANY(r.countries)) AS routes,
      (SELECT jsonb_object_agg(coalesce(network, 'none'), n) FROM (SELECT network, count(*) n FROM hiking_routes r WHERE c.code = ANY(r.countries) GROUP BY 1) x) AS by_network,
      (SELECT count(*) FROM hiking_routes r WHERE c.code = ANY(r.countries) AND is_continuous) AS continuous,
      (SELECT jsonb_object_agg(kind, jsonb_build_object('segments', n, 'km', km)) FROM (SELECT kind, count(*) n, round(sum(length_m)/1000) km FROM trail_segments t WHERE t.country = c.code GROUP BY 1) y) AS network,
      ST_AsGeoJSON(c.bbox)::json AS bbox
    FROM countries c ORDER BY c.code`);
  const sources = await q(`SELECT id, provider, dataset, license, attribution, terms_url, version, url FROM data_sources ORDER BY id`);
  return { countries: rows, sources };
}

export async function searchRoutes(p) {
  const where = ['geom IS NOT NULL']; const args = [];
  const add = (sql, v) => { args.push(v); where.push(sql.replace('$?', `$${args.length}`)); };
  if (p.country) { if (!COUNTRY.test(p.country)) throw new HttpError(400, 'invalid_country'); add('$? = ANY(countries)', p.country); }
  if (p.network) { if (!/^(iwn|nwn|rwn|lwn|none)$/.test(p.network)) throw new HttpError(400, 'invalid_network'); p.network === 'none' ? where.push('network IS NULL') : add('network = $?', p.network); }
  if (p.q) { const s = String(p.q).trim().slice(0, 100); if (s) { args.push(s); args.push(`%${s}%`); where.push(`(name ILIKE $${args.length} OR ref ILIKE $${args.length} OR name % $${args.length - 1})`); } }
  if (isNum(+p.minKm) && p.minKm !== undefined && p.minKm !== '') add('length_m >= $? * 1000', +p.minKm);
  if (isNum(+p.maxKm) && p.maxKm !== undefined && p.maxKm !== '') add('length_m <= $? * 1000', +p.maxKm);
  if (p.difficulty) { if (p.difficulty === 'unknown') where.push('max_sac_scale IS NULL'); else if (DIFF_SAC[p.difficulty]) add('max_sac_scale = ANY($?)', DIFF_SAC[p.difficulty]); else throw new HttpError(400, 'invalid_difficulty'); }
  if (p.continuous === 'true') where.push('is_continuous');
  if (p.bbox) {
    const b = String(p.bbox).split(',').map(Number);
    if (b.length !== 4 || !b.every(isNum)) throw new HttpError(400, 'invalid_bbox');
    args.push(...b); where.push(`geom && ST_MakeEnvelope($${args.length - 3}, $${args.length - 2}, $${args.length - 1}, $${args.length}, 4326)`);
  }
  const limit = Math.min(100, Math.max(1, +p.limit || 30)), offset = Math.max(0, +p.offset || 0);
  const order = p.q ? `similarity(coalesce(name, ''), $${args.indexOf(String(p.q).trim().slice(0, 100)) + 1}) DESC, length_m DESC` : 'CASE network WHEN \'iwn\' THEN 0 WHEN \'nwn\' THEN 1 WHEN \'rwn\' THEN 2 WHEN \'lwn\' THEN 3 ELSE 4 END, length_m DESC';
  const rows = await q(`SELECT osm_relation_id AS id, name, ref, network, countries, round(length_m) AS length_m, is_continuous, parts, gap_count, missing_ways, max_sac_scale, osmc_symbol,
      ST_AsGeoJSON(ST_Envelope(geom), 5)::json AS bbox, count(*) OVER() AS total
    FROM hiking_routes WHERE ${where.join(' AND ')} ORDER BY ${order} LIMIT ${limit} OFFSET ${offset}`, args);
  return { total: rows[0] ? +rows[0].total : 0, items: rows.map(({ total, ...r }) => ({ ...r, difficulty: difficultyFromSac(r.max_sac_scale) })) };
}

export async function routeDetail(id) {
  if (!/^\d+$/.test(String(id))) throw new HttpError(400, 'invalid_id');
  const [r] = await q(`SELECT osm_relation_id AS id, source_id, countries, name, ref, network, operator, osmc_symbol, route_from, route_to, roundtrip, distance_tag, website, description, tags,
      round(length_m) AS length_m, member_ways, member_relations, missing_ways, parts, gap_count, round(max_gap_m) AS max_gap_m, is_continuous, max_sac_scale, validation, osm_version, osm_timestamp, imported_at,
      ST_AsGeoJSON(geom, 6)::json AS geometry
    FROM hiking_routes WHERE osm_relation_id = $1`, [id]);
  if (!r) throw new HttpError(404, 'not_found');
  const [src] = await q('SELECT provider, dataset, license, attribution, terms_url, version FROM data_sources WHERE id = $1', [r.source_id]);
  const official = await q(`SELECT official_class, round(sum(ST_Length(ST_Intersection(t.geom, ST_Buffer(h.geom::geography, 15)::geometry)::geography))) AS m
      FROM hiking_routes h JOIN trail_segments t ON t.source_id = 'swisstopo-tlm3d-wanderwege' AND t.geom && ST_Expand(h.geom, 0.0003) AND ST_DWithin(t.geom::geography, h.geom::geography, 15)
      WHERE h.osm_relation_id = $1 AND 'CH' = ANY(h.countries) GROUP BY 1`, [id]).catch(() => []);
  return { ...r, difficulty: difficultyFromSac(r.max_sac_scale), source: src, osm_url: `https://www.openstreetmap.org/relation/${r.id}`, official_overlap_m: official };
}

// ---- DEM elevation (AWS Terrain Tiles, Terrarium encoding) sampled along the route
const tileCache = new Cache(400, 24 * 3600_000);
async function demTile(z, x, y) {
  const key = `${z}/${x}/${y}`; const hit = tileCache.get(key); if (hit) return hit;
  const ctl = new AbortController(); const tm = setTimeout(() => ctl.abort(), 20_000);
  try {
    const r = await fetch(`https://s3.amazonaws.com/elevation-tiles-prod/terrarium/${key}.png`, { signal: ctl.signal });
    if (!r.ok) return null;
    const png = PNG.sync.read(Buffer.from(await r.arrayBuffer()));
    tileCache.set(key, png); return png;
  } catch { return null; } finally { clearTimeout(tm); }
}
async function elevationAt(lon, lat, z = 13) {
  const n = 2 ** z; const xf = ((lon + 180) / 360) * n; const r = (lat * Math.PI) / 180;
  const yf = ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * n;
  const png = await demTile(z, Math.floor(xf), Math.floor(yf)); if (!png) return null;
  const px = Math.min(255, Math.floor((xf % 1) * 256)), py = Math.min(255, Math.floor((yf % 1) * 256));
  const i = (py * 256 + px) * 4; const h = png.data[i] * 256 + png.data[i + 1] + png.data[i + 2] / 256 - 32768;
  return h > -500 && h < 9000 ? h : null;
}
export async function profile(id) {
  if (!/^\d+$/.test(String(id))) throw new HttpError(400, 'invalid_id');
  const [c] = await q('SELECT dem_source, samples, ascent_m, descent_m, min_m, max_m, coverage, computed_at FROM elevation_profiles WHERE route_id = $1', [id]);
  if (c) return c;
  // Sample every ~50 m (max 600 samples) along the parts in their reconstructed order.
  const pts = await q(`WITH g AS (SELECT (ST_Dump(geom)).geom AS g, (ST_Dump(geom)).path[1] AS part, length_m FROM hiking_routes WHERE osm_relation_id = $1),
      s AS (SELECT part, g, ST_Length(g::geography) AS len, greatest(2, least(600, ceil((SELECT max(length_m) FROM g) / 50)))::int AS n FROM g)
    SELECT part, ST_X(p) AS lon, ST_Y(p) AS lat, len * f AS d FROM s, LATERAL (SELECT f, ST_LineInterpolatePoint(g, f) p FROM generate_series(0, greatest(1, round(n * len / nullif((SELECT sum(len) FROM s), 0)))::int) i,
      LATERAL (SELECT i::float / greatest(1, round(n * len / nullif((SELECT sum(len) FROM s), 0))) AS f) ff) x ORDER BY part, d`, [id]);
  if (!pts.length) throw new HttpError(404, 'not_found');
  let offset = 0, lastPart = pts[0].part, lastD = 0; const samples = [];
  for (const p of pts) { if (p.part !== lastPart) { offset += lastD; lastPart = p.part; } lastD = p.d; samples.push([Math.round(offset + p.d), await elevationAt(p.lon, p.lat)]); }
  const known = samples.filter((s) => s[1] != null);
  let asc = 0, desc = 0; let ref = known[0]?.[1];
  for (const [, h] of known) { const d = h - ref; if (d >= 3) { asc += d; ref = h; } else if (d <= -3) { desc -= d; ref = h; } }
  const out = { dem_source: 'AWS Terrain Tiles (Terrarium, z13)', samples, ascent_m: known.length ? Math.round(asc) : null, descent_m: known.length ? Math.round(desc) : null,
    min_m: known.length ? Math.round(Math.min(...known.map((s) => s[1]))) : null, max_m: known.length ? Math.round(Math.max(...known.map((s) => s[1]))) : null, coverage: samples.length ? known.length / samples.length : 0 };
  if (out.coverage > 0.8) await q(`INSERT INTO elevation_profiles (route_id, dem_source, samples, ascent_m, descent_m, min_m, max_m, coverage) VALUES ($1,$2,$3,$4,$5,$6,$7,$8) ON CONFLICT (route_id) DO NOTHING`,
    [id, out.dem_source, JSON.stringify(samples), out.ascent_m, out.descent_m, out.min_m, out.max_m, out.coverage]);
  return out;
}

// ---- exports
const xml = (s) => String(s ?? '').replace(/[<>&'"]/g, (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', "'": '&apos;', '"': '&quot;' })[c]);
export async function exportRoute(id, format) {
  const r = await routeDetail(id);
  if (!r.geometry) throw new HttpError(404, 'no_geometry');
  const title = r.name || r.ref || `OSM relation ${r.id}`;
  const credit = `${r.source?.attribution ?? '© OpenStreetMap contributors'} — ODbL 1.0 — https://www.openstreetmap.org/relation/${r.id}`;
  if (format === 'geojson') {
    return { type: 'application/geo+json', name: `${r.id}.geojson`, body: JSON.stringify({ type: 'Feature', geometry: r.geometry,
      properties: { osm_relation_id: r.id, name: r.name, ref: r.ref, network: r.network, countries: r.countries, length_m: r.length_m, is_continuous: r.is_continuous, parts: r.parts, gap_count: r.gap_count, missing_ways: r.missing_ways, max_sac_scale: r.max_sac_scale, attribution: credit, license: 'ODbL-1.0' } }) };
  }
  if (format === 'gpx') {
    const segs = r.geometry.coordinates.map((part) => `<trkseg>${part.map(([x, y]) => `<trkpt lat="${y}" lon="${x}"/>`).join('')}</trkseg>`).join('');
    return { type: 'application/gpx+xml', name: `${r.id}.gpx`, body: `<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="SSBN" xmlns="http://www.topografix.com/GPX/1/1"><metadata><name>${xml(title)}</name><copyright author="OpenStreetMap contributors"><license>https://opendatacommons.org/licenses/odbl/1-0/</license></copyright><link href="https://www.openstreetmap.org/relation/${r.id}"><text>${xml(credit)}</text></link></metadata><trk><name>${xml(title)}</name><src>${xml(credit)}</src>${segs}</trk></gpx>` };
  }
  if (format === 'gpkg') {
    const dir = mkdtempSync(join(tmpdir(), 'ssbn-gpkg-')); const file = join(dir, `${r.id}.gpkg`);
    try {
      const u = new URL(DB_URL);
      await new Promise((res, rej) => execFile('ogr2ogr', ['-f', 'GPKG', file, `PG:host=${u.hostname} port=${u.port || 5432} user=${decodeURIComponent(u.username)} password=${decodeURIComponent(u.password)} dbname=${u.pathname.slice(1)}`,
        '-sql', `SELECT osm_relation_id, name, ref, network, array_to_string(countries, ',') AS countries, length_m, is_continuous, parts, gap_count, missing_ways, max_sac_scale, '© OpenStreetMap contributors, ODbL 1.0' AS attribution, geom FROM hiking_routes WHERE osm_relation_id = ${Number(r.id)}`,
        '-nln', 'hiking_route'], (e) => (e ? rej(e) : res())));
      return { type: 'application/geopackage+sqlite3', name: `${r.id}.gpkg`, body: readFileSync(file) };
    } finally { rmSync(dir, { recursive: true, force: true }); }
  }
  throw new HttpError(400, 'invalid_format');
}

// ---- vector tiles (MVT) straight from PostGIS
export async function tile(z, x, y) {
  if (![z, x, y].every(Number.isInteger) || z < 0 || z > 18 || x < 0 || y < 0 || x >= 2 ** z || y >= 2 ** z) throw new HttpError(400, 'invalid_tile');
  // Routes from z5 (international/national first), full network from z12, official swisstopo trails from z10.
  const netFilter = z < 8 ? "network IN ('iwn','nwn')" : z < 10 ? "network IN ('iwn','nwn','rwn')" : 'TRUE';
  const tol = z >= 14 ? 0 : 40075016 / 2 ** z / 256 / 2; // ~half a pixel in metres
  const rows = await q(`
    WITH b AS (SELECT ST_TileEnvelope($1, $2, $3) AS env),
    r AS (SELECT ST_AsMVTGeom(ST_Simplify(ST_Transform(geom, 3857), ${tol}), b.env, 4096, 64) AS geom, osm_relation_id AS id, name, ref, coalesce(network, 'none') AS network, is_continuous
          FROM hiking_routes, b WHERE $1 >= 5 AND ${netFilter} AND geom && ST_Transform(b.env, 4326)),
    s AS (SELECT ST_AsMVTGeom(ST_Transform(geom, 3857), b.env, 4096, 64) AS geom, kind, name, sac_scale, in_hiking_route
          FROM trail_segments, b WHERE $1 >= 12 AND source_id LIKE 'osm-%' AND geom && ST_Transform(b.env, 4326)),
    o AS (SELECT ST_AsMVTGeom(ST_Transform(geom, 3857), b.env, 4096, 64) AS geom, official_class
          FROM trail_segments, b WHERE $1 >= 10 AND source_id = 'swisstopo-tlm3d-wanderwege' AND geom && ST_Transform(b.env, 4326))
    SELECT (SELECT coalesce(ST_AsMVT(r, 'routes'), '') FROM r WHERE geom IS NOT NULL) || (SELECT coalesce(ST_AsMVT(s, 'network'), '') FROM s WHERE geom IS NOT NULL)
        || (SELECT coalesce(ST_AsMVT(o, 'official'), '') FROM o WHERE geom IS NOT NULL) AS mvt`, [z, x, y]);
  return rows[0]?.mvt ?? Buffer.alloc(0);
}

export async function status() {
  try { const [r] = await q('SELECT (SELECT count(*) FROM hiking_routes) AS routes, (SELECT count(*) FROM trail_segments) AS segments'); return { ok: true, ...r }; }
  catch { return { ok: false }; }
}

export { upstream };
