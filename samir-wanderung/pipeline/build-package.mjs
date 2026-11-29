#!/usr/bin/env node
// SSBN offline map package builder. Produces a self-contained package for a polygon:
//   vector.pmtiles   OpenFreeMap (OpenMapTiles schema) vector tiles, clipped to the polygon's tile cover
//   dem.pmtiles      AWS Terrain Tiles (Terrarium PNG) for 3D terrain + elevation sampling
//   trails.geojson.gz  hiking route relations + trail network + official swisstopo trails (PostGIS, clipped)
//   trails.gpkg      same trail data as GeoPackage (interoperability, QGIS etc.)
//   graph.json.gz    routable pedestrian/hiking graph built from the raw OSM extract (foot access preserved)
//   search.json.gz   local search index (places, peaks, huts, viewpoints, lakes, route names)
//   assets.json.gz   map styles (day/night), sprites and glyphs needed to render offline
//   manifest.json    sizes, SHA-256, sources, licences, data timestamps, polygon
// Usage: node pipeline/build-package.mjs <spec.json>   (spec: { id, name, level, polygon })
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { createReadStream, existsSync, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';
import { createRequire } from 'node:module';
const { DatabaseSync } = createRequire(import.meta.url)('node:sqlite');

const DATA = process.env.TRAIL_DATA || '/home/user/trail-data';
const PMTILES = process.env.PMTILES_BIN || join(DATA, 'bin', 'pmtiles');
const PG = ['-h', process.env.PGHOST || 'localhost', '-U', process.env.PGUSER || 'ssbn', '-d', process.env.PGDATABASE || 'ssbn_trails', '-v', 'ON_ERROR_STOP=1', '-At'];
process.env.PGPASSWORD ??= 'ssbn_dev';
const UA = process.env.UPSTREAM_USER_AGENT || 'SSBN-offline-builder/0.1 (+https://github.com/samiribrahimhasso1985/Hasso)';

export const LEVELS = {
  basic: { vectorMax: 12, demMax: 10, maxAreaKm2: 20000, label: 'Basic (overview, z≤12)' },
  standard: { vectorMax: 14, demMax: 12, maxAreaKm2: 3000, label: 'Standard (hiking detail, z≤14)' },
  detailed: { vectorMax: 14, demMax: 13, maxAreaKm2: 800, label: 'Detailed (z≤14, high-res terrain z13)' },
};

// ---------- geometry helpers (exported for the server estimate + tests)
export const lon2x = (lon, z) => Math.floor(((lon + 180) / 360) * 2 ** z);
export const lat2y = (lat, z) => { const r = (lat * Math.PI) / 180; return Math.floor(((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * 2 ** z); };
const x2lon = (x, z) => (x / 2 ** z) * 360 - 180;
const y2lat = (y, z) => { const n = Math.PI - (2 * Math.PI * y) / 2 ** z; return (180 / Math.PI) * Math.atan(0.5 * (Math.exp(n) - Math.exp(-n))); };
export function ringOf(polygon) { const r = polygon.coordinates[0]; return r[0][0] === r.at(-1)[0] && r[0][1] === r.at(-1)[1] ? r : [...r, r[0]]; }
function pointInRing([x, y], ring) { let inside = false; for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) { const [xi, yi] = ring[i], [xj, yj] = ring[j]; if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) inside = !inside; } return inside; }
function segInter(a, b, c, d) { const o = (p, q, r) => Math.sign((q[0] - p[0]) * (r[1] - p[1]) - (q[1] - p[1]) * (r[0] - p[0])); return o(a, b, c) !== o(a, b, d) && o(c, d, a) !== o(c, d, b); }
function tileIntersects(ring, z, x, y) {
  const w = x2lon(x, z), e = x2lon(x + 1, z), n = y2lat(y, z), s = y2lat(y + 1, z);
  const corners = [[w, s], [e, s], [e, n], [w, n]];
  if (corners.some((c) => pointInRing(c, ring))) return true;
  if (ring.some(([px, py]) => px >= w && px <= e && py >= s && py <= n)) return true;
  const edges = [[corners[0], corners[1]], [corners[1], corners[2]], [corners[2], corners[3]], [corners[3], corners[0]]];
  for (let i = 0; i < ring.length - 1; i++) for (const [a, b] of edges) if (segInter(ring[i], ring[i + 1], a, b)) return true;
  return false;
}
export function tileCover(polygon, maxZ) {
  const ring = ringOf(polygon); const lons = ring.map((p) => p[0]), lats = ring.map((p) => p[1]);
  const out = [];
  for (let z = 0; z <= maxZ; z++) {
    const x0 = lon2x(Math.min(...lons), z), x1 = lon2x(Math.max(...lons), z), y0 = lat2y(Math.max(...lats), z), y1 = lat2y(Math.min(...lats), z);
    for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) if (z < 6 || tileIntersects(ring, z, x, y)) out.push([z, x, y]);
  }
  return out;
}
export function areaKm2(polygon) {
  const ring = ringOf(polygon); const R = 6371.0088; let a = 0;
  for (let i = 0; i < ring.length - 1; i++) { const [l1, p1] = ring[i], [l2, p2] = ring[i + 1]; a += ((l2 - l1) * Math.PI / 180) * (2 + Math.sin((p1 * Math.PI) / 180) + Math.sin((p2 * Math.PI) / 180)); }
  return Math.abs((a * R * R) / 2);
}

// ---------- main
const isMain = import.meta.url === `file://${process.argv[1]}`;
if (isMain) await main(JSON.parse(readFileSync(process.argv[2], 'utf8')));

async function main(spec) {
  const L = LEVELS[spec.level]; if (!L) throw new Error('invalid level');
  const OUT = join(DATA, 'packages', spec.id); const TMP = join(OUT, 'tmp'); mkdirSync(TMP, { recursive: true });
  const progress = (step, done = 0, total = 0, extra = {}) => writeFileSync(join(OUT, 'progress.json'), JSON.stringify({ step, done, total, at: new Date().toISOString(), ...extra }));
  const area = areaKm2(spec.polygon);
  const zoomStats = {}; // bytes per zoom level { z: [tiles, bytes] } — used to improve size estimates
  if (area > L.maxAreaKm2) { progress('failed', 0, 0, { error: `area ${Math.round(area)} km² exceeds ${L.maxAreaKm2} km² for level ${spec.level}` }); process.exit(1); }
  try {
    writeFileSync(join(TMP, 'polygon.geojson'), JSON.stringify({ type: 'FeatureCollection', features: [{ type: 'Feature', properties: {}, geometry: spec.polygon }] }));
    const files = {};

    // 1. vector tiles
    const tj = await (await fetchRetry('https://tiles.openfreemap.org/planet')).json();
    const vtiles = tileCover(spec.polygon, Math.min(L.vectorMax, tj.maxzoom ?? 14));
    progress('vector tiles', 0, vtiles.length);
    const vMb = join(TMP, 'vector.mbtiles');
    zoomStats.vector = await tilesToMbtiles(vtiles, (z, x, y) => tj.tiles[0].replace('{z}', z).replace('{x}', x).replace('{y}', y), vMb, { name: 'OpenFreeMap vector', format: 'pbf', json: JSON.stringify({ vector_layers: tj.vector_layers }), attribution: tj.attribution ?? '© OpenFreeMap © OpenMapTiles © OpenStreetMap contributors' }, true, (d) => progress('vector tiles', d, vtiles.length));
    files['vector.pmtiles'] = convert(vMb, join(OUT, 'vector.pmtiles'));

    // 2. DEM tiles
    const dtiles = tileCover(spec.polygon, L.demMax);
    progress('elevation tiles', 0, dtiles.length);
    const dMb = join(TMP, 'dem.mbtiles');
    zoomStats.dem = await tilesToMbtiles(dtiles, (z, x, y) => `https://s3.amazonaws.com/elevation-tiles-prod/terrarium/${z}/${x}/${y}.png`, dMb, { name: 'Terrain Tiles (Terrarium)', format: 'png', attribution: 'Terrain Tiles: Mapzen/Tilezen on AWS Open Data (SRTM, GMTED, ETOPO1, USGS NED, …)', encoding: 'terrarium' }, false, (d) => progress('elevation tiles', d, dtiles.length));
    files['dem.pmtiles'] = convert(dMb, join(OUT, 'dem.pmtiles'));

    // 3. trail data from PostGIS (clipped to the polygon)
    progress('trail data');
    const poly = `ST_SetSRID(ST_GeomFromGeoJSON('${JSON.stringify(spec.polygon)}'), 4326)`;
    const fc = execFileSync('psql', [...PG, '-c', `
      WITH p AS (SELECT ${poly} AS g),
      r AS (SELECT jsonb_build_object('type', 'Feature', 'properties', jsonb_build_object('layer', 'route', 'id', osm_relation_id, 'name', name, 'ref', ref, 'network', network, 'length_m', round(length_m), 'is_continuous', is_continuous, 'parts', parts, 'max_sac_scale', max_sac_scale, 'osmc', osmc_symbol, 'clipped', NOT ST_Within(geom, p.g)),
              'geometry', ST_AsGeoJSON(ST_Intersection(geom, p.g), 6)::jsonb) f FROM hiking_routes, p WHERE geom && p.g AND ST_Intersects(geom, p.g)),
      s AS (SELECT jsonb_build_object('type', 'Feature', 'properties', jsonb_strip_nulls(jsonb_build_object('layer', CASE WHEN source_id LIKE 'osm-%' THEN 'network' ELSE 'official' END, 'kind', kind, 'official_class', official_class, 'name', name, 'sac_scale', sac_scale, 'surface', surface, 'way', osm_way_id)),
              'geometry', ST_AsGeoJSON(ST_Intersection(t.geom, p.g), 6)::jsonb) f FROM trail_segments t, p WHERE t.geom && p.g AND ST_Intersects(t.geom, p.g))
      SELECT jsonb_build_object('type', 'FeatureCollection', 'features', coalesce((SELECT jsonb_agg(f) FROM (SELECT f FROM r UNION ALL SELECT f FROM s) u WHERE f->'geometry'->>'type' IN ('LineString', 'MultiLineString')), '[]'::jsonb))`], { encoding: 'utf8', maxBuffer: 1 << 30 });
    writeFileSync(join(OUT, 'trails.geojson.gz'), gzipSync(fc)); files['trails.geojson.gz'] = 0;
    const trailCounts = execFileSync('psql', [...PG, '-c', `WITH p AS (SELECT ${poly} AS g) SELECT (SELECT count(*) FROM hiking_routes, p WHERE geom && p.g AND ST_Intersects(geom, p.g)) || ',' || (SELECT count(*) FROM trail_segments t, p WHERE t.geom && p.g AND ST_Intersects(t.geom, p.g))`], { encoding: 'utf8' }).trim().split(',').map(Number);
    const gpkg = join(OUT, 'trails.gpkg'); rmSync(gpkg, { force: true });
    const pgc = `PG:host=${process.env.PGHOST || 'localhost'} user=${process.env.PGUSER || 'ssbn'} dbname=${process.env.PGDATABASE || 'ssbn_trails'} password=${process.env.PGPASSWORD}`;
    execFileSync('ogr2ogr', ['-f', 'GPKG', gpkg, pgc, '-nln', 'hiking_routes', '-nlt', 'MULTILINESTRING', '-sql', `SELECT osm_relation_id, name, ref, network, round(length_m) AS length_m, is_continuous, max_sac_scale, '© OpenStreetMap contributors, ODbL 1.0' AS attribution, ST_Multi(ST_CollectionExtract(ST_Intersection(geom, ${poly}), 2)) AS geom FROM hiking_routes WHERE ST_Intersects(geom, ${poly})`]);
    execFileSync('ogr2ogr', ['-f', 'GPKG', '-update', gpkg, pgc, '-nln', 'trail_segments', '-nlt', 'MULTILINESTRING', '-sql', `SELECT id, source_id, osm_way_id, kind, official_class, name, sac_scale, surface, ST_Multi(ST_CollectionExtract(ST_Intersection(geom, ${poly}), 2)) AS geom FROM trail_segments WHERE ST_Intersects(geom, ${poly})`]);
    files['trails.gpkg'] = 0;

    // 4. routing graph + search index from the raw OSM extract(s) of the intersecting countries
    progress('routing graph');
    const countries = JSON.parse(execFileSync('psql', [...PG, '-c', `SELECT coalesce(json_agg(json_build_object('extract', extract_name, 'code', code, 'ts', data_timestamp)), '[]') FROM countries WHERE boundary IS NOT NULL AND ST_Intersects(boundary, ${poly})`], { encoding: 'utf8' }).trim());
    if (!countries.length) throw new Error('polygon does not intersect an imported country (DE/AT/CH)');
    const parts = [];
    for (const c of countries) {
      const out = join(TMP, `area-${c.code}.pbf`);
      run('osmium', ['extract', '-p', join(TMP, 'polygon.geojson'), join(DATA, 'raw', `${c.extract}.osm.pbf`), '-o', out, '--overwrite', '-s', 'complete_ways']);
      parts.push(out);
    }
    const areaPbf = join(TMP, 'area.pbf');
    if (parts.length > 1) run('osmium', ['merge', ...parts, '-o', areaPbf, '--overwrite']); else renameSync(parts[0], areaPbf);
    run('osmium', ['tags-filter', areaPbf, 'w/highway=path,footway,track,steps,pedestrian,living_street,residential,service,unclassified,tertiary,tertiary_link,secondary,secondary_link,primary,primary_link,bridleway,cycleway,road', 'w/foot=yes,designated,permissive', '-o', join(TMP, 'walk.pbf'), '--overwrite']);
    run('osmium', ['add-locations-to-ways', join(TMP, 'walk.pbf'), '-o', join(TMP, 'walk-loc.pbf'), '--overwrite']);
    const routeWays = new Set(execFileSync('psql', [...PG, '-c', `SELECT string_agg(DISTINCT member_id::text, ',') FROM route_segments rs JOIN hiking_routes h ON h.osm_relation_id = rs.route_id WHERE rs.member_type = 'w' AND ST_Intersects(h.geom, ${poly})`], { encoding: 'utf8', maxBuffer: 1 << 28 }).trim().split(',').filter(Boolean).map(Number));
    const opl = spawnSync('osmium', ['cat', join(TMP, 'walk-loc.pbf'), '-t', 'way', '-f', 'opl,locations_on_ways=true'], { encoding: 'utf8', maxBuffer: 2 ** 31 - 1 }).stdout;
    const graph = buildGraph(opl, routeWays, spec.polygon);
    writeFileSync(join(OUT, 'graph.json.gz'), gzipSync(JSON.stringify(graph))); files['graph.json.gz'] = 0;

    progress('search index');
    run('osmium', ['tags-filter', areaPbf, 'n/place=city,town,village,hamlet,locality,isolated_dwelling', 'n/natural=peak,volcano,saddle', 'n/tourism=alpine_hut,wilderness_hut,viewpoint', 'n/amenity=shelter', 'nwr/natural=water', 'nwr/water=lake', '-o', join(TMP, 'poi.pbf'), '--overwrite']);
    const poi = spawnSync('osmium', ['export', join(TMP, 'poi.pbf'), '-f', 'geojsonseq', '-a', 'type,id', '-x', 'print_record_separator=false'], { encoding: 'utf8', maxBuffer: 1 << 30 }).stdout;
    const ring = ringOf(spec.polygon);
    const search = [];
    for (const line of poi.split('\n')) {
      if (!line) continue; const f = JSON.parse(line); const p = f.properties; if (!p.name) continue;
      const c = centroid(f.geometry); if (!c || !pointInRing(c, ring)) continue;
      const kind = p.natural === 'peak' || p.natural === 'volcano' ? 'peak' : p.natural === 'saddle' ? 'saddle' : p.place ? `place:${p.place}` : p.tourism ?? (p.amenity === 'shelter' ? 'shelter' : p.natural === 'water' || p.water ? 'lake' : 'poi');
      const ele = p.ele ? parseFloat(String(p.ele).replace(',', '.')) : null;
      search.push([p.name, kind, +c[0].toFixed(6), +c[1].toFixed(6), Number.isFinite(ele) ? Math.round(ele) : null, `${p['@type']}/${p['@id']}`]);
    }
    for (const f of JSON.parse(fc).features) if (f.properties.layer === 'route' && (f.properties.name || f.properties.ref)) {
      const coords = f.geometry.type === 'LineString' ? f.geometry.coordinates : f.geometry.coordinates.flat(); const mid = coords[Math.floor(coords.length / 2)];
      search.push([f.properties.name ?? f.properties.ref, `route:${f.properties.network ?? 'none'}`, +mid[0].toFixed(6), +mid[1].toFixed(6), null, `relation/${f.properties.id}`]);
    }
    // Neighbouring country extracts overlap at borders: keep each OSM object once.
    const seenOsm = new Set(); const searchUnique = search.filter((e) => (seenOsm.has(e[5]) ? false : (seenOsm.add(e[5]), true)));
    writeFileSync(join(OUT, 'search.json.gz'), gzipSync(JSON.stringify(searchUnique))); files['search.json.gz'] = 0;

    // 5. styles, sprites and glyphs for offline rendering (day = liberty, night = fiord)
    progress('map assets');
    const assets = { styles: {}, sprites: {}, glyphs: {} };
    for (const [theme, name] of [['day', 'liberty'], ['night', 'fiord']]) {
      const style = await (await fetchRetry(`https://tiles.openfreemap.org/styles/${name}`)).json();
      assets.styles[theme] = style;
      const sprites = Array.isArray(style.sprite) ? style.sprite.map((s) => s.url) : [style.sprite];
      for (const base of sprites) for (const sfx of ['.json', '.png', '@2x.json', '@2x.png']) {
        if (assets.sprites[base + sfx]) continue;
        const r = await fetchRetry(base + sfx); assets.sprites[base + sfx] = Buffer.from(await r.arrayBuffer()).toString('base64');
      }
      const fonts = new Set(); JSON.stringify(style.layers).replace(/"text-font":\s*(\[[^\]]*\])/g, (_, arr) => { for (const m of arr.matchAll(/"([^"]+ (?:Regular|Bold|Italic|Medium)[^"]*)"/g)) fonts.add(m[1]); return ''; });
      for (const font of fonts) for (const range of ['0-255', '256-511', '512-767', '768-1023', '1536-1791', '1792-2047', '8192-8447']) {
        const url = style.glyphs.replace('{fontstack}', encodeURIComponent(font)).replace('{range}', range); const key = `${font}/${range}`;
        if (assets.glyphs[key]) continue;
        const r = await fetchRetry(url, true); if (r) assets.glyphs[key] = Buffer.from(await r.arrayBuffer()).toString('base64');
      }
    }
    writeFileSync(join(OUT, 'assets.json.gz'), gzipSync(JSON.stringify(assets))); files['assets.json.gz'] = 0;

    // 6. manifest with integrity data
    progress('verifying');
    const manifest = {
      format: 'ssbn-offline-package', version: 1, id: spec.id, name: spec.name, level: spec.level, levelLabel: L.label, createdAt: new Date().toISOString(),
      zoomStats, polygon: spec.polygon, bbox: bboxOf(spec.polygon), areaKm2: Math.round(area * 10) / 10, zoom: { vector: [0, Math.min(L.vectorMax, tj.maxzoom ?? 14)], dem: [0, L.demMax] },
      countries: countries.map((c) => ({ code: c.code, osmDataTimestamp: c.ts || null })),
      counts: { vectorTiles: vtiles.length, demTiles: dtiles.length, routes: trailCounts[0], trailSegments: trailCounts[1], graphNodes: graph.nodes.length / 2, graphEdges: graph.edges.length, searchEntries: searchUnique.length },
      files: Object.keys(files).map((name) => ({ name, bytes: statSync(join(OUT, name)).size, sha256: sha256(join(OUT, name)) })),
      sources: [
        { data: 'Vector map', provider: 'OpenFreeMap / OpenMapTiles / OpenStreetMap contributors', license: 'ODbL 1.0 (data), OpenMapTiles schema', attribution: '© OpenFreeMap © OpenMapTiles © OpenStreetMap contributors' },
        { data: 'Elevation / terrain', provider: 'Terrain Tiles on AWS (Mapzen/Tilezen)', license: 'see registry.opendata.aws/terrain-tiles (attribution required)', attribution: 'Terrain Tiles: Mapzen/Tilezen, SRTM, GMTED, ETOPO1, USGS NED' },
        { data: 'Hiking routes, trails, routing graph, place names', provider: 'OpenStreetMap contributors', license: 'ODbL 1.0', attribution: '© OpenStreetMap contributors' },
        ...(countries.some((c) => c.code === 'CH') ? [{ data: 'Official hiking trails (CH)', provider: 'swisstopo swissTLM3D Wanderwege', license: 'swisstopo OGD conditions', attribution: 'Source: Federal Office of Topography swisstopo' }] : []),
      ],
      excluded: ['Satellite imagery (Esri World Imagery terms do not allow offline caching)', 'OSM standard raster tiles (OSMF tile policy forbids bulk download)', 'Weather (live data)'],
    };
    writeFileSync(join(OUT, 'manifest.json'), JSON.stringify(manifest, null, 2));
    rmSync(TMP, { recursive: true, force: true });
    progress('done', 1, 1, { bytes: manifest.files.reduce((a, f) => a + f.bytes, 0) });
  } catch (e) {
    progress('failed', 0, 0, { error: String(e.message || e) }); console.error(e); process.exit(1);
  }
}

function run(cmd, args) { const r = spawnSync(cmd, args, { stdio: ['ignore', 'ignore', 'pipe'], encoding: 'utf8' }); if (r.status !== 0) throw new Error(`${cmd} ${args[0]}: ${r.stderr?.slice(0, 300)}`); }
function sha256(file) { return createHash('sha256').update(readFileSync(file)).digest('hex'); }
function bboxOf(p) { const r = ringOf(p); return [Math.min(...r.map((c) => c[0])), Math.min(...r.map((c) => c[1])), Math.max(...r.map((c) => c[0])), Math.max(...r.map((c) => c[1]))]; }
function convert(mb, out) { rmSync(out, { force: true }); run(PMTILES, ['convert', mb, out]); run(PMTILES, ['verify', out]); return 0; }
async function fetchRetry(url, optional = false) {
  for (let i = 0; i < 5; i++) {
    try { const r = await fetch(url, { headers: { 'user-agent': UA } }); if (r.ok) return r; if (r.status === 404 || r.status === 204) { if (optional) return null; return r; } } catch { /* retry */ }
    await new Promise((res) => setTimeout(res, 500 * (i + 1)));
  }
  if (optional) return null; throw new Error('fetch failed ' + url);
}
async function tilesToMbtiles(tiles, urlOf, file, meta, gzip, onProgress) {
  rmSync(file, { force: true });
  const db = new DatabaseSync(file);
  db.exec('CREATE TABLE metadata (name text, value text); CREATE TABLE tiles (zoom_level integer, tile_column integer, tile_row integer, tile_data blob); CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row);');
  const ins = db.prepare('INSERT OR REPLACE INTO tiles VALUES (?, ?, ?, ?)');
  const ring = null; void ring;
  let done = 0, i = 0, failed = 0; const byZoom = {};
  const worker = async () => {
    while (i < tiles.length) {
      const [z, x, y] = tiles[i++];
      const r = await fetchRetry(urlOf(z, x, y), true).catch(() => null);
      if (r && r.status === 200) { let buf = Buffer.from(await r.arrayBuffer()); if (buf.length) { if (gzip && !(buf[0] === 0x1f && buf[1] === 0x8b)) buf = gzipSync(buf); ins.run(z, x, 2 ** z - 1 - y, buf); const s = byZoom[z] ??= [0, 0]; s[0]++; s[1] += buf.length; } }
      else if (!r) failed++;
      if (++done % 200 === 0) onProgress(done);
    }
  };
  await Promise.all(Array.from({ length: 8 }, worker));
  if (failed > tiles.length * 0.01) throw new Error(`${failed} of ${tiles.length} tiles failed to download`);
  const lons = []; const lats = [];
  for (const [z, x, y] of tiles.filter((t) => t[0] === tiles.at(-1)[0])) { lons.push(x2lon(x, z), x2lon(x + 1, z)); lats.push(y2lat(y, z), y2lat(y + 1, z)); }
  const maxZ = Math.max(...tiles.map((t) => t[0]));
  const md = { ...meta, minzoom: '0', maxzoom: String(maxZ), bounds: [Math.min(...lons), Math.min(...lats), Math.max(...lons), Math.max(...lats)].join(','), type: 'baselayer' };
  const mi = db.prepare('INSERT INTO metadata VALUES (?, ?)'); for (const [k, v] of Object.entries(md)) mi.run(k, String(v));
  db.close(); onProgress(done);
  return byZoom;
}
function centroid(g) {
  if (g.type === 'Point') return g.coordinates;
  const ring = g.type === 'Polygon' ? g.coordinates[0] : g.type === 'MultiPolygon' ? g.coordinates.reduce((a, p) => (p[0].length > a.length ? p[0] : a), []) : g.type === 'LineString' ? g.coordinates : null;
  if (!ring?.length) return null; let x = 0, y = 0; for (const [a, b] of ring) { x += a; y += b; } return [x / ring.length, y / ring.length];
}

/**
 * Pedestrian graph. Vertices = way end nodes + nodes shared by ≥2 ways. Edges keep the full geometry.
 * Foot access rules: excluded when foot=no|private|use_sidepath, access=no|private (unless foot allows),
 * motorroad=yes. Cost factor prefers paths and hiking-route members; never car routing.
 */
export function buildGraph(opl, routeWays) {
  const ways = [];
  for (const line of opl.split('\n')) {
    if (!line.startsWith('w')) continue;
    const parts = line.split(' '); const id = +parts[0].slice(1);
    const tags = {}; let nodes = [];
    for (const f of parts.slice(1)) {
      if (f[0] === 'T' && f.length > 1) for (const kv of f.slice(1).split(',')) { const [k, v] = kv.split('='); tags[unesc(k)] = unesc(v ?? ''); }
      else if (f[0] === 'N' && f.length > 1) nodes = f.slice(1).split(',').map((n) => { const m = n.match(/^n(-?\d+)x(-?[\d.]+)y(-?[\d.]+)$/); return m ? [+m[1], +m[2], +m[3]] : null; }).filter(Boolean);
    }
    const footOk = ['yes', 'designated', 'permissive'].includes(tags.foot);
    if (['no', 'private', 'use_sidepath'].includes(tags.foot)) continue;
    if (['no', 'private'].includes(tags.access) && !footOk) continue;
    if (tags.motorroad === 'yes' || ['motorway', 'motorway_link', 'trunk', 'trunk_link', 'construction', 'proposed'].includes(tags.highway)) continue;
    if (nodes.length < 2) continue;
    ways.push({ id, tags, nodes });
  }
  const use = new Map(); for (const w of ways) w.nodes.forEach((n, i) => use.set(n[0], (use.get(n[0]) ?? 0) + (i === 0 || i === w.nodes.length - 1 ? 2 : 1)));
  const vid = new Map(); const nodeCoords = [];
  const vertex = (n) => { let v = vid.get(n[0]); if (v === undefined) { v = nodeCoords.length / 2; vid.set(n[0], v); nodeCoords.push(+n[1].toFixed(6), +n[2].toFixed(6)); } return v; };
  const factor = (t, inRoute) => {
    const h = t.highway; let f = { path: 1, footway: 1, track: 1.05, steps: 1.3, pedestrian: 1, living_street: 1.05, bridleway: 1.1, cycleway: 1.2, residential: 1.15, service: 1.2, unclassified: 1.2, road: 1.3, tertiary: 1.4, tertiary_link: 1.4, secondary: 1.8, secondary_link: 1.8, primary: 2.4, primary_link: 2.4 }[h] ?? 1.3;
    if (inRoute) f *= 0.85; return f;
  };
  const wayMeta = []; const edges = []; const geom = [];
  for (const w of ways) {
    const inRoute = routeWays.has(w.id);
    const wi = wayMeta.length; wayMeta.push([w.tags.name ?? null, w.tags.highway ?? null, w.tags.sac_scale ?? null, w.tags.surface ?? null, inRoute ? 1 : 0, w.id]);
    let start = 0;
    for (let i = 1; i < w.nodes.length; i++) {
      if (i === w.nodes.length - 1 || (use.get(w.nodes[i][0]) ?? 0) >= 2) {
        const seg = w.nodes.slice(start, i + 1); let len = 0;
        for (let k = 1; k < seg.length; k++) len += hav(seg[k - 1][1], seg[k - 1][2], seg[k][1], seg[k][2]);
        const g0 = geom.length / 2; for (const n of seg.slice(1, -1)) geom.push(+n[1].toFixed(6), +n[2].toFixed(6));
        edges.push([vertex(seg[0]), vertex(seg.at(-1)), Math.round(len * 10) / 10, Math.round(len * factor(w.tags, inRoute) * 10) / 10, wi, g0, seg.length - 2, w.tags['oneway:foot'] === 'yes' ? 1 : 0]);
        start = i;
      }
    }
  }
  return { version: 1, nodes: nodeCoords, edges, geom, ways: wayMeta, edgeFormat: ['from', 'to', 'length_m', 'cost', 'way', 'geomStart', 'geomCount', 'onewayFoot'], wayFormat: ['name', 'highway', 'sac_scale', 'surface', 'inHikingRoute', 'osmWayId'] };
}
function hav(lon1, lat1, lon2, lat2) { const R = 6371008.8, t = (x) => (x * Math.PI) / 180; const a = Math.sin(t(lat2 - lat1) / 2) ** 2 + Math.cos(t(lat1)) * Math.cos(t(lat2)) * Math.sin(t(lon2 - lon1) / 2) ** 2; return 2 * R * Math.asin(Math.min(1, Math.sqrt(a))); }
function unesc(s) { return s.replace(/%([0-9a-fA-F]+)%/g, (_, h) => String.fromCodePoint(parseInt(h, 16))); }
void createReadStream; void existsSync;
