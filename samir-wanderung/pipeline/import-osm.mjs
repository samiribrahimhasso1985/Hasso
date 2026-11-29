#!/usr/bin/env node
// SSBN Wanderwege data engine — OSM country import (independent per country).
//  1. osmium tags-filter: route=hiking relations (+ all referenced members/nodes)
//  2. osmium tags-filter: trail network ways (highway=path|footway|track, foot=designated)
//  3. osmium export/cat: way geometries (WGS84) and ordered relation member lists (OPL)
//  4. reconstruct route geometry from ordered members, validate gaps/missing/duplicates
//  5. bulk-load PostGIS via COPY into staging tables, upsert, record job + attribution
// Usage: node pipeline/import-osm.mjs <switzerland|austria|germany>
import { spawn, execFileSync } from 'node:child_process';
import { createWriteStream, existsSync, mkdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { join } from 'node:path';

const COUNTRIES = { switzerland: { code: 'CH', name: 'Switzerland' }, austria: { code: 'AT', name: 'Austria' }, germany: { code: 'DE', name: 'Germany' } };
const extract = process.argv[2];
if (!COUNTRIES[extract]) { console.error('usage: import-osm.mjs <switzerland|austria|germany>'); process.exit(2); }
const { code, name } = COUNTRIES[extract];
const DATA = process.env.TRAIL_DATA || '/home/user/trail-data';
const RAW = join(DATA, 'raw', `${extract}.osm.pbf`);
const WORK = join(DATA, 'work', extract); mkdirSync(WORK, { recursive: true });
const PG = ['-h', process.env.PGHOST || 'localhost', '-U', process.env.PGUSER || 'ssbn', '-d', process.env.PGDATABASE || 'ssbn_trails', '-v', 'ON_ERROR_STOP=1', '-q'];
process.env.PGPASSWORD ??= 'ssbn_dev';
const SAC = ['hiking', 'mountain_hiking', 'demanding_mountain_hiking', 'alpine_hiking', 'demanding_alpine_hiking', 'difficult_alpine_hiking'];
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), `[${code}]`, ...a);
const psql = (sql) => execFileSync('psql', [...PG, '-At', '-c', sql], { encoding: 'utf8', maxBuffer: 1 << 26 }).trim();
const sqlStr = (s) => (s == null ? 'NULL' : `'${String(s).replace(/'/g, "''")}'`);
const run = (cmd, args) => new Promise((res, rej) => { const p = spawn(cmd, args, { stdio: ['ignore', 'inherit', 'inherit'] }); p.on('exit', (c) => (c ? rej(new Error(`${cmd} exit ${c}`)) : res())); });

if (!existsSync(RAW)) { console.error('missing extract', RAW, '— run pipeline/download.sh first'); process.exit(1); }
const srcMeta = Object.fromEntries(readFileSync(join(DATA, 'raw', `${extract}.source.txt`), 'utf8').trim().split('\n').map((l) => l.split(/=(.*)/s).slice(0, 2)));
// Replication state of THIS extract (PBF header), used for incremental updates.
const hdr = JSON.parse(execFileSync('osmium', ['fileinfo', '-j', RAW], { encoding: 'utf8' })).header?.option ?? {};
const state = { sequenceNumber: hdr.osmosis_replication_sequence_number ?? null, timestamp: hdr.osmosis_replication_timestamp ?? hdr.timestamp ?? null };
const sourceId = `osm-${extract}`;

// ---- job + source bookkeeping
psql(`INSERT INTO data_sources (id, provider, dataset, url, license, attribution, terms_url, crs_original, version, notes)
  VALUES (${sqlStr(sourceId)}, 'OpenStreetMap contributors', ${sqlStr(`OSM extract ${name} (${srcMeta.source})`)}, ${sqlStr(srcMeta.url)}, 'ODbL 1.0',
  '© OpenStreetMap contributors', 'https://www.openstreetmap.org/copyright', 'EPSG:4326', ${sqlStr(state.timestamp ?? srcMeta.downloaded)},
  ${sqlStr(`md5 ${srcMeta.md5}; extract mirror: ${srcMeta.source}`)})
  ON CONFLICT (id) DO UPDATE SET url = EXCLUDED.url, version = EXCLUDED.version, notes = EXCLUDED.notes, updated_at = now()`);
psql(`INSERT INTO countries (code, name, extract_name, osm_source_id, extract_url, replication_url, extract_md5, replication_seq, data_timestamp)
  VALUES ('${code}', ${sqlStr(name)}, '${extract}', ${sqlStr(sourceId)}, ${sqlStr(srcMeta.url)}, ${sqlStr(srcMeta.replication)}, ${sqlStr(srcMeta.md5)}, ${state.sequenceNumber ?? 'NULL'}, ${sqlStr(state.timestamp ?? null)})
  ON CONFLICT (code) DO UPDATE SET osm_source_id = EXCLUDED.osm_source_id, extract_url = EXCLUDED.extract_url, replication_url = EXCLUDED.replication_url,
  extract_md5 = EXCLUDED.extract_md5, replication_seq = EXCLUDED.replication_seq, data_timestamp = EXCLUDED.data_timestamp`);
const jobId = psql(`INSERT INTO import_jobs (country, source_id, kind) VALUES ('${code}', ${sqlStr(sourceId)}, 'full') RETURNING id`);
const stats = { extract_bytes: statSync(RAW).size, data_timestamp: state.timestamp ?? null, replication_seq: state.sequenceNumber ? +state.sequenceNumber : null };
const t0 = Date.now();

try {
  // ---- 1+2: extraction with osmium (country extract, never a giant Overpass query)
  const routesPbf = join(WORK, 'routes.osm.pbf'), netPbf = join(WORK, 'network.osm.pbf');
  log('osmium tags-filter (route=hiking + members)');
  await run('osmium', ['tags-filter', RAW, 'r/route=hiking', '-o', routesPbf, '--overwrite']);
  log('osmium tags-filter (trail network)');
  await run('osmium', ['tags-filter', RAW, 'w/highway=path,footway,track', 'w/foot=designated', '-o', netPbf, '--overwrite']);

  // ---- 3: relations (ordered members) + way geometries of route members
  log('reading route relations (OPL)');
  const relations = new Map();
  await new Promise((res, rej) => {
    const p = spawn('osmium', ['cat', routesPbf, '-t', 'relation', '-f', 'opl']);
    const rl = createInterface({ input: p.stdout });
    rl.on('line', (line) => { const r = parseOpl(line); if (r) relations.set(r.id, r); });
    p.on('exit', (c) => (c ? rej(new Error('osmium cat ' + c)) : res()));
  });
  log(`relations in extract: ${relations.size}`);

  log('exporting member way geometries');
  const ways = new Map();
  await new Promise((res, rej) => {
    const p = spawn('osmium', ['export', routesPbf, '-f', 'geojsonseq', '--geometry-types=linestring', '-n', '-a', 'type,id,version,timestamp', '-x', 'print_record_separator=false']);
    const rl = createInterface({ input: p.stdout });
    rl.on('line', (line) => { if (!line) return; const f = JSON.parse(line); if (f.properties['@type'] !== 'way') return; ways.set(f.properties['@id'], { coords: f.geometry.coordinates, tags: f.properties }); });
    p.on('exit', (c) => (c ? rej(new Error('osmium export ' + c)) : res()));
  });
  log(`member ways with geometry: ${ways.size}`);

  // ---- 4: reconstruct + validate each route=hiking relation
  const routeRows = [], segRows = [], memberWayIds = new Set();
  const v = { routes: 0, continuous: 0, with_gaps: 0, with_missing: 0, empty_geometry: 0, duplicate_members: 0, invalid_coords: 0, super_relations: 0, by_network: {} };
  for (const rel of relations.values()) {
    if (rel.tags.type !== 'route' || rel.tags.route !== 'hiking') continue; // only real hiking route relations
    v.routes++;
    const members = expandMembers(rel, relations, new Set([rel.id]));
    if (rel.members.some((m) => m.type === 'r')) v.super_relations++;
    const seen = new Set(); let dup = 0, missing = 0, invalid = 0;
    const parts = []; let cur = null; let gaps = 0, maxGap = 0; let maxSac = null;
    members.forEach((m, i) => {
      const present = m.type === 'w' && ways.has(m.ref);
      let reversed = null, gapBefore = null;
      if (m.type === 'w') {
        if (seen.has(m.ref)) dup++; seen.add(m.ref); memberWayIds.add(m.ref);
        if (!present) missing++;
      }
      if (present && !/^(platform|stop|guidepost|marker|board)/.test(m.role)) {
        let c = ways.get(m.ref).coords;
        if (c.length < 2 || c.some(([x, y]) => !(Math.abs(x) <= 180 && Math.abs(y) <= 90))) { invalid++; }
        else {
          maxSac = maxSacScale(maxSac, ways.get(m.ref).tags.sac_scale);
          if (!cur) {
            // Orient the first way toward the next connected member if possible.
            const next = members.slice(i + 1).find((n) => n.type === 'w' && ways.has(n.ref));
            if (next) { const nc = ways.get(next.ref).coords; const ends = [nc[0], nc.at(-1)];
              if (Math.min(...ends.map((e) => dist(c[0], e))) < Math.min(...ends.map((e) => dist(c.at(-1), e)))) { c = [...c].reverse(); reversed = true; } else reversed = false; }
            else reversed = false;
            cur = [...c];
          } else {
            const end = cur.at(-1); const dF = dist(end, c[0]), dR = dist(end, c.at(-1));
            if (dR < dF) { c = [...c].reverse(); reversed = true; } else reversed = false;
            gapBefore = Math.min(dF, dR);
            if (gapBefore <= 1) cur.push(...c.slice(1));
            else { gaps++; maxGap = Math.max(maxGap, gapBefore); parts.push(cur); cur = [...c]; }
          }
        }
      }
      segRows.push([rel.id, i, m.type, m.ref, m.role || null, reversed, gapBefore, present || (m.type === 'r' && relations.has(m.ref))]);
    });
    if (cur) parts.push(cur);
    const goodParts = parts.filter((p) => p.length >= 2);
    const length = goodParts.reduce((a, p) => a + lineLength(p), 0);
    if (!goodParts.length) v.empty_geometry++;
    if (gaps) v.with_gaps++; if (missing) v.with_missing++; if (dup) v.duplicate_members++; if (invalid) v.invalid_coords++;
    const continuous = goodParts.length === 1 && missing === 0; if (continuous) v.continuous++;
    const net = rel.tags.network ?? 'none'; v.by_network[net] = (v.by_network[net] ?? 0) + 1;
    const wkt = goodParts.length ? `SRID=4326;MULTILINESTRING(${goodParts.map((p) => '(' + p.map(([x, y]) => `${x} ${y}`).join(',') + ')').join(',')})` : null;
    routeRows.push([rel.id, rel.tags.name ?? null, rel.tags.ref ?? null, rel.tags.network ?? null, rel.tags.operator ?? null, rel.tags['osmc:symbol'] ?? null,
      rel.tags.from ?? null, rel.tags.to ?? null, rel.tags.roundtrip ?? null, rel.tags.distance ?? null, rel.tags.website ?? null, rel.tags.description ?? null,
      JSON.stringify(rel.tags), wkt, length, members.filter((m) => m.type === 'w').length, rel.members.filter((m) => m.type === 'r').length, missing,
      goodParts.length, gaps, gaps ? maxGap : 0, continuous, maxSac, JSON.stringify({ duplicate_members: dup, invalid_member_geometries: invalid, empty: !goodParts.length }), rel.version, rel.timestamp]);
  }
  Object.assign(stats, { route_validation: v, route_member_ways: memberWayIds.size });
  log('routes', JSON.stringify(v));

  // ---- 5a: trail network (with "track where appropriate" rule)
  log('exporting trail network');
  const netFile = join(WORK, 'segments.tsv'); const out = createWriteStream(netFile);
  const net = { exported: 0, kept: 0, skipped_track: 0, skipped_foot_no: 0, by_kind: {} };
  await new Promise((res, rej) => {
    const p = spawn('osmium', ['export', netPbf, '-f', 'geojsonseq', '--geometry-types=linestring', '-a', 'type,id,version,timestamp', '-x', 'print_record_separator=false']);
    const rl = createInterface({ input: p.stdout });
    rl.on('line', (line) => {
      if (!line) return; const f = JSON.parse(line); const t = f.properties; if (t['@type'] !== 'way') return;
      net.exported++;
      const id = t['@id']; const inRoute = memberWayIds.has(id);
      const hw = t.highway ?? null; const kind = ['path', 'footway', 'track'].includes(hw) ? hw : 'foot_designated';
      if (t.foot === 'no' && !inRoute) { net.skipped_foot_no++; return; }
      // Tracks are mostly agricultural/forestry roads: keep only when relevant for hiking.
      if (hw === 'track' && !inRoute && !['yes', 'designated', 'permissive'].includes(t.foot) && !t.sac_scale && !t.trail_visibility && !t.name && !t.ref) { net.skipped_track++; return; }
      const c = f.geometry.coordinates; if (c.length < 2) return;
      net.kept++; net.by_kind[kind] = (net.by_kind[kind] ?? 0) + 1;
      const tags = Object.fromEntries(Object.entries(t).filter(([k]) => !k.startsWith('@')));
      out.write([sourceId, id, code, kind, t.name, t.ref, hw, t.foot, t.access, t.surface, t.tracktype, t.smoothness, t.sac_scale, t.trail_visibility, inRoute ? 't' : 'f',
        JSON.stringify(tags), `SRID=4326;LINESTRING(${c.map(([x, y]) => `${x} ${y}`).join(',')})`, lineLength(c), t['@version'] ?? null, t['@timestamp'] ? new Date(t['@timestamp'] * 1000).toISOString() : null].map(tsv).join('\t') + '\n');
    });
    p.on('exit', (cde) => (cde ? rej(new Error('osmium export net ' + cde)) : res()));
  });
  await new Promise((r) => out.end(r));
  Object.assign(stats, { network: net });
  log('network', JSON.stringify(net));

  // ---- 5b: bulk load (staging + upsert), replacing this country's previous OSM import
  const routesFile = join(WORK, 'routes.tsv'), segsFile = join(WORK, 'route_segments.tsv');
  await writeTsv(routesFile, routeRows); await writeTsv(segsFile, segRows);
  log('loading PostGIS');
  const loadSql = join(WORK, 'load.sql');
  writeFileSync(loadSql, `
    BEGIN;
    CREATE TEMP TABLE s_seg (source_id text, osm_way_id bigint, country char(2), kind text, name text, ref text, highway text, foot text, access text, surface text, tracktype text, smoothness text, sac_scale text, trail_visibility text, in_hiking_route boolean, tags jsonb, geom text, length_m double precision, osm_version int, osm_timestamp timestamptz);
    \\copy s_seg FROM '${netFile}'
    DELETE FROM trail_segments WHERE source_id = '${sourceId}';
    INSERT INTO trail_segments (source_id, osm_way_id, country, kind, name, ref, highway, foot, access, surface, tracktype, smoothness, sac_scale, trail_visibility, in_hiking_route, tags, geom, length_m, osm_version, osm_timestamp)
      SELECT source_id, osm_way_id, country, kind, name, ref, highway, foot, access, surface, tracktype, smoothness, sac_scale, trail_visibility, in_hiking_route, tags, ST_GeomFromEWKT(geom), length_m, osm_version, osm_timestamp FROM s_seg;
    INSERT INTO trail_attributes (segment_id, key, value)
      SELECT id, k, v FROM trail_segments, LATERAL (VALUES ('surface', surface), ('sac_scale', sac_scale), ('trail_visibility', trail_visibility), ('tracktype', tracktype), ('smoothness', smoothness), ('access', access), ('foot', foot)) a(k, v)
      WHERE source_id = '${sourceId}' AND v IS NOT NULL ON CONFLICT DO NOTHING;
    CREATE TEMP TABLE s_route (osm_relation_id bigint, name text, ref text, network text, operator text, osmc_symbol text, route_from text, route_to text, roundtrip text, distance_tag text, website text, description text, tags jsonb, geom text, length_m double precision, member_ways int, member_relations int, missing_ways int, parts int, gap_count int, max_gap_m double precision, is_continuous boolean, max_sac_scale text, validation jsonb, osm_version int, osm_timestamp timestamptz);
    \\copy s_route FROM '${routesFile}'
    -- Cross-border routes appear in several extracts: keep the most complete geometry, merge countries.
    INSERT INTO hiking_routes (osm_relation_id, source_id, countries, name, ref, network, operator, osmc_symbol, route_from, route_to, roundtrip, distance_tag, website, description, tags, geom, length_m, member_ways, member_relations, missing_ways, parts, gap_count, max_gap_m, is_continuous, max_sac_scale, validation, osm_version, osm_timestamp)
      SELECT osm_relation_id, '${sourceId}', ARRAY['${code}']::char(2)[], name, ref, network, operator, osmc_symbol, route_from, route_to, roundtrip, distance_tag, website, description, tags, ST_GeomFromEWKT(geom), length_m, member_ways, member_relations, missing_ways, parts, gap_count, max_gap_m, is_continuous, max_sac_scale, validation, osm_version, osm_timestamp FROM s_route
    ON CONFLICT (osm_relation_id) DO UPDATE SET
      countries = (SELECT array_agg(DISTINCT c) FROM unnest(hiking_routes.countries || EXCLUDED.countries) c),
      geom = CASE WHEN EXCLUDED.missing_ways < hiking_routes.missing_ways THEN EXCLUDED.geom ELSE hiking_routes.geom END,
      length_m = CASE WHEN EXCLUDED.missing_ways < hiking_routes.missing_ways THEN EXCLUDED.length_m ELSE hiking_routes.length_m END,
      missing_ways = LEAST(EXCLUDED.missing_ways, hiking_routes.missing_ways), parts = CASE WHEN EXCLUDED.missing_ways < hiking_routes.missing_ways THEN EXCLUDED.parts ELSE hiking_routes.parts END,
      gap_count = CASE WHEN EXCLUDED.missing_ways < hiking_routes.missing_ways THEN EXCLUDED.gap_count ELSE hiking_routes.gap_count END,
      max_gap_m = CASE WHEN EXCLUDED.missing_ways < hiking_routes.missing_ways THEN EXCLUDED.max_gap_m ELSE hiking_routes.max_gap_m END,
      is_continuous = hiking_routes.is_continuous OR EXCLUDED.is_continuous, tags = EXCLUDED.tags, name = EXCLUDED.name, ref = EXCLUDED.ref, network = EXCLUDED.network,
      osm_version = EXCLUDED.osm_version, osm_timestamp = EXCLUDED.osm_timestamp, imported_at = now();
    CREATE TEMP TABLE s_rs (route_id bigint, seq int, member_type char(1), member_id bigint, role text, reversed boolean, gap_before_m double precision, present boolean);
    \\copy s_rs FROM '${segsFile}'
    DELETE FROM route_segments WHERE route_id IN (SELECT DISTINCT route_id FROM s_rs) AND route_id IN (SELECT osm_relation_id FROM hiking_routes WHERE '${code}' = ANY(countries));
    INSERT INTO route_segments SELECT * FROM s_rs ON CONFLICT (route_id, seq) DO UPDATE SET present = route_segments.present OR EXCLUDED.present;
    UPDATE countries SET imported_at = now(), bbox = (SELECT ST_Envelope(ST_Extent(geom))::geometry(Polygon,4326) FROM trail_segments WHERE country = '${code}') WHERE code = '${code}';
    COMMIT;
    ANALYZE trail_segments; ANALYZE hiking_routes; ANALYZE route_segments;
`);
  execFileSync('psql', [...PG, '-f', loadSql], { stdio: 'inherit' });
  stats.seconds = Math.round((Date.now() - t0) / 1000);
  psql(`UPDATE import_jobs SET status = 'done', finished_at = now(), stats = ${sqlStr(JSON.stringify(stats))}::jsonb WHERE id = ${jobId}`);
  psql(`INSERT INTO update_history (country, job_id, to_seq, to_ts, method, summary) VALUES ('${code}', ${jobId}, ${state.sequenceNumber ?? 'NULL'}, ${sqlStr(state.timestamp ?? null)}, 'full-reimport', ${sqlStr(JSON.stringify({ routes: v.routes, segments: net.kept }))}::jsonb)`);
  log(`done in ${stats.seconds}s`);
} catch (e) {
  psql(`UPDATE import_jobs SET status = 'failed', finished_at = now(), error = ${sqlStr(String(e.message || e))}, stats = ${sqlStr(JSON.stringify(stats))}::jsonb WHERE id = ${jobId}`);
  console.error(e); process.exit(1);
}

// ---------------------------------------------------------------- helpers
function tsv(v) { if (v == null) return '\\N'; return String(v).replace(/\\/g, '\\\\').replace(/\t/g, '\\t').replace(/\n/g, '\\n').replace(/\r/g, '\\r'); }
function writeTsv(file, rows) { return new Promise((res) => { const o = createWriteStream(file); for (const r of rows) o.write(r.map((x) => (typeof x === 'boolean' ? (x ? 't' : 'f') : tsv(x))).join('\t') + '\n'); o.end(res); }); }
function dist(a, b) { const R = 6371008.8, t = (x) => (x * Math.PI) / 180; const dl = t(b[1] - a[1]), dn = t(b[0] - a[0]); const s = Math.sin(dl / 2) ** 2 + Math.cos(t(a[1])) * Math.cos(t(b[1])) * Math.sin(dn / 2) ** 2; return 2 * R * Math.asin(Math.min(1, Math.sqrt(s))); }
function lineLength(c) { let l = 0; for (let i = 1; i < c.length; i++) l += dist(c[i - 1], c[i]); return l; }
function maxSacScale(a, b) { if (!b || !SAC.includes(b)) return a; if (!a) return b; return SAC.indexOf(b) > SAC.indexOf(a) ? b : a; }
// Expand super-relations (route members that are themselves route=hiking relations) in order.
function expandMembers(rel, all, stack) {
  const out = [];
  for (const m of rel.members) {
    if (m.type === 'r' && all.has(m.ref) && !stack.has(m.ref) && all.get(m.ref).tags.route === 'hiking') { stack.add(m.ref); out.push(...expandMembers(all.get(m.ref), all, stack)); stack.delete(m.ref); }
    else out.push(m);
  }
  return out;
}
// OPL: r<id> v<ver> d<vis> c<cs> t<ts> i<uid> u<user> T<k=v,...> M<type><ref>@<role>,...
function parseOpl(line) {
  if (!line.startsWith('r')) return null;
  const fields = line.split(' ');
  const r = { id: +fields[0].slice(1), version: null, timestamp: null, tags: {}, members: [] };
  for (const f of fields.slice(1)) {
    const k = f[0], val = f.slice(1);
    if (k === 'v') r.version = +val; else if (k === 't') r.timestamp = val || null;
    else if (k === 'T' && val) for (const kv of val.split(',')) { const [a, b] = kv.split('='); r.tags[unesc(a)] = unesc(b ?? ''); }
    else if (k === 'M' && val) for (const m of val.split(',')) { const at = m.indexOf('@'); r.members.push({ type: m[0], ref: +m.slice(1, at), role: unesc(m.slice(at + 1)) }); }
  }
  return r;
}
function unesc(s) { return s.replace(/%([0-9a-fA-F]+)%/g, (_, h) => String.fromCodePoint(parseInt(h, 16))); }
