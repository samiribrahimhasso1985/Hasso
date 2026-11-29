// @vitest-environment node
/**
 * Offline router against a REAL built package (Salzkammergut, 665 km², standard level).
 * Only device storage is mocked: package files are read from the server's package folder instead of OPFS,
 * and DEM elevation is decoded from the package's own dem.pmtiles (terrarium PNG) with pngjs.
 * Skipped when the package is not present (e.g. CI without trail data).
 */
import { describe, it, expect, vi, beforeAll } from 'vitest';
import { existsSync, readFileSync, openSync, readSync, fstatSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';
import { join } from 'node:path';

const DIR = process.env.SSBN_TEST_PACKAGE ?? '/home/user/trail-data/packages/pkg_mx1m4vyj_d7a886';
const HAVE = existsSync(join(DIR, 'manifest.json'));
const manifest = HAVE ? JSON.parse(readFileSync(join(DIR, 'manifest.json'), 'utf8')) : null;
const record = HAVE ? { id: manifest.id, name: manifest.name, status: 'ready', manifest, server: '', downloadedBytes: 0, totalBytes: 0, verifiedAt: null, createdAt: '', updatedAt: '' } : null;

vi.mock('../src/engines/offline/packageStore', () => ({
  readGzipJson: async (_id: string, name: string) => JSON.parse(gunzipSync(readFileSync(join(DIR, name))).toString()),
}));
vi.mock('../src/engines/storage/db', () => ({ PackagesDb: { list: async () => (record ? [record] : []) } }));
vi.mock('../src/engines/offline/localMap', async () => {
  const { PMTiles } = await import('pmtiles');
  const { PNG } = await import('pngjs');
  class Src { fd: number; size: number; constructor(p: string) { this.fd = openSync(p, 'r'); this.size = fstatSync(this.fd).size; }
    getKey() { return 'dem'; }
    async getBytes(o: number, l: number) { const n = Math.min(l, this.size - o); const b = Buffer.alloc(n); readSync(this.fd, b, 0, n, o); return { data: b.buffer.slice(b.byteOffset, b.byteOffset + n) }; } }
  const pm = HAVE ? new PMTiles(new Src(join(DIR, 'dem.pmtiles')) as never) : null; const cache = new Map<string, Buffer | null>();
  return {
    activePackage: async () => record,
    localElevation: async (_id: string, lon: number, lat: number, z: number) => {
      const n = 2 ** z; const xf = ((lon + 180) / 360) * n; const r = (lat * Math.PI) / 180; const yf = ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * n;
      const key = `${z}/${Math.floor(xf)}/${Math.floor(yf)}`;
      if (!cache.has(key)) { const t = await pm!.getZxy(z, Math.floor(xf), Math.floor(yf)); cache.set(key, t?.data ? PNG.sync.read(Buffer.from(t.data)).data : null); }
      const d = cache.get(key); if (!d) return null; const i = (Math.min(255, Math.floor((yf % 1) * 256)) * 256 + Math.min(255, Math.floor((xf % 1) * 256))) * 4;
      return d[i] * 256 + d[i + 1] + d[i + 2] / 256 - 32768;
    },
  };
});

const P = (name: string, lon: number, lat: number) => ({ name, coord: [lon, lat] as [number, number], origin: 'coordinates' as const });
// Coordinates of real OSM objects taken from the package's own search index.
const SCHAFBERG = P('Schafberg', 13.433485, 47.776581);
const MOENICHSEE = P('Mönichsee', 13.453688, 47.768778);
const ST_GILGEN = P('Sankt Gilgen', 13.364294, 47.767041);
const ZWOELFERHORN = P('Zwölferhorn', 13.351429, 47.74251);
const STROBL = P('Strobl', 13.483515, 47.71702);
const FUSCHL = P('Fuschl am See', 13.302779, 47.796389);
const ELLMAUSTEIN = P('Ellmaustein', 13.312393, 47.79523);

describe.skipIf(!HAVE)('offline router on real Salzkammergut package', () => {
  let R: typeof import('../src/engines/offline/localRouter');
  const log: string[] = [];
  beforeAll(async () => { R = await import('../src/engines/offline/localRouter'); });
  const run = async (label: string, req: Parameters<typeof R.offlineRoutes>[0]) => {
    const t0 = performance.now(); const routes = await R.offlineRoutes(req); const ms = Math.round(performance.now() - t0);
    const m = routes[0];
    log.push(`${label}: ${m.distanceKm.toFixed(2)} km, ↑${m.ascent} ↓${m.descent} m, max ${m.maxEle} m, maxSac ${m.maxSac ?? '-'}, ${routes.length} route(s), ${ms} ms`);
    return routes;
  };

  it('graph contains only walkable ways (no motorway/trunk, no car-only roads)', async () => {
    const raw = JSON.parse(gunzipSync(readFileSync(join(DIR, 'graph.json.gz'))).toString());
    const hw = new Set(raw.ways.map((w: unknown[]) => w[1]));
    expect([...hw].some((h) => ['motorway', 'motorway_link', 'trunk', 'trunk_link'].includes(h as string))).toBe(false);
    log.push(`graph: ${raw.nodes.length / 2} nodes, ${raw.edges.length} edges, highway types: ${[...hw].sort().join(', ')}`);
  });

  it('Mönichsee → Schafberg summit (mountain route)', async () => {
    const [m] = await run('Mönichsee → Schafberg (mountain)', { points: [MOENICHSEE, SCHAFBERG], type: 'mountain', roundTrip: false });
    expect(m.provider).toBe('offline-graph');
    expect(m.distanceKm).toBeGreaterThan(1); expect(m.distanceKm).toBeLessThan(8);
    expect(m.maxEle!).toBeGreaterThan(1650); // summit 1783 m (OSM); DEM ≈ 30 m resolution
    expect(m.ascent).toBeGreaterThan(300);
  });

  it('Sankt Gilgen → Zwölferhorn summit (standard)', async () => {
    const [m] = await run('St. Gilgen → Zwölferhorn (standard)', { points: [ST_GILGEN, ZWOELFERHORN], type: 'standard', roundTrip: false });
    expect(m.distanceKm).toBeGreaterThan(2.5); expect(m.maxEle!).toBeGreaterThan(1350); expect(m.ascent).toBeGreaterThan(700);
  });

  it('Fuschl am See → Ellmaustein with waypoint return (round trip)', async () => {
    const [m] = await run('Fuschl → Ellmaustein → Fuschl (round trip)', { points: [FUSCHL, ELLMAUSTEIN], type: 'standard', roundTrip: true });
    expect(m.waypointDistances.length).toBe(3);
    const [a, b] = [m.coords[0], m.coords.at(-1)!]; expect(Math.hypot(a[0] - b[0], a[1] - b[1])).toBeLessThan(1e-9);
  });

  it('three waypoints: St. Gilgen → Schafberg → Strobl (mountain)', async () => {
    const [m] = await run('St. Gilgen → Schafberg → Strobl (mountain, via)', { points: [ST_GILGEN, SCHAFBERG, STROBL], type: 'mountain', roundTrip: false });
    expect(m.waypointDistances.length).toBe(3); expect(m.distanceKm).toBeGreaterThan(12);
  });

  it('a via ferrata without sac_scale is treated as the hardest grade', async () => {
    expect(R.waySac([null, 'via_ferrata', null, null, 0, 0])).toBe(6);
    expect(R.waySac([null, 'path', 'mountain_hiking', null, 0, 0])).toBe(2);
    expect(R.waySac([null, 'footway', null, null, 0, 0])).toBe(0);
  });

  it('"easier" never uses sac_scale above T1', async () => {
    try {
      const [m] = await run('Mönichsee → Schafberg (easier)', { points: [MOENICHSEE, SCHAFBERG], type: 'easier', roundTrip: false });
      expect(m.maxSac ?? 0).toBeLessThanOrEqual(1);
    } catch (e) { expect((e as Error).message).toBe('no_route_offline'); log.push('Mönichsee → Schafberg (easier): no_route_offline (no T1-only path)'); }
  });

  it('alternatives are offered when a sufficiently different path exists', async () => {
    const r = await run('St. Gilgen → Fuschl (standard, alternatives)', { points: [ST_GILGEN, FUSCHL], type: 'standard', roundTrip: false });
    if (r[1]) { expect(r[1].label).toBe('alternative'); expect(r[1].distanceKm).toBeLessThan(r[0].distanceKm * 1.6 + 0.01); }
  });

  it('clear errors: point outside the package / point far from any path', async () => {
    await expect(R.offlineRoutes({ points: [SCHAFBERG, P('Zugspitze', 10.9863, 47.4211)], type: 'standard', roundTrip: false })).rejects.toThrow('point_outside_downloaded_area');
    // A point inside the package that is > 600 m from every graph node (found by scanning the real graph, e.g. on a lake).
    const raw = JSON.parse(gunzipSync(readFileSync(join(DIR, 'graph.json.gz'))).toString()); const [w, s, e, n] = manifest.bbox;
    const far = (() => { for (let x = w + 0.005; x < e; x += 0.004) for (let y = s + 0.005; y < n; y += 0.004) {
      let min = Infinity; for (let i = 0; i < raw.nodes.length; i += 2) { const dx = (raw.nodes[i] - x) * 75000, dy = (raw.nodes[i + 1] - y) * 111000; const d = dx * dx + dy * dy; if (d < min) min = d; if (min < 600 * 600) break; }
      if (min > 600 * 600) return [x, y] as [number, number]; } return null; })();
    expect(far).not.toBeNull();
    log.push(`no-path test point: ${far![0].toFixed(4)}, ${far![1].toFixed(4)}`);
    await expect(R.offlineRoutes({ points: [SCHAFBERG, P('far', far![0], far![1])], type: 'standard', roundTrip: false })).rejects.toThrow('no_path_near_point');
  });

  it('prints results', () => { console.log('\n' + log.join('\n')); expect(log.length).toBeGreaterThan(3); });
});
