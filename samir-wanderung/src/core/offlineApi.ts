/** Local implementations of API calls in OFFLINE MODE (downloaded packages only, never the network). */
import { ApiError } from './api';
import { PackagesDb } from '../engines/storage/db';
import { readGzipJson } from '../engines/offline/packageStore';
import { haversine } from '../engines/route/geo';

type Entry = [string, string, number, number, number | null, string];
const indexes = new Map<string, Promise<Entry[]>>();
async function allEntries(): Promise<Entry[]> {
  const ready = (await PackagesDb.list()).filter((p) => p.status === 'ready');
  const lists = await Promise.all(ready.map((p) => { let x = indexes.get(p.id); if (!x) { x = readGzipJson<Entry[]>(p.id, 'search.json.gz'); indexes.set(p.id, x); } return x.catch(() => []); }));
  return lists.flat();
}
const norm = (s: string) => s.toLowerCase().normalize('NFKD').replace(/[̀-ͯ]/g, '');

export async function localSearch(q: string, limit = 8) {
  const nq = norm(q.trim()); if (nq.length < 2) return [];
  const all = await allEntries();
  const scored = all.map((e) => { const n = norm(e[0]); const s = n === nq ? 3 : n.startsWith(nq) ? 2 : n.includes(nq) ? 1 : 0; return { e, s }; }).filter((x) => x.s > 0);
  scored.sort((a, b) => b.s - a.s || (b.e[1] === 'peak' ? 1 : 0) - (a.e[1] === 'peak' ? 1 : 0));
  return scored.slice(0, limit).map(({ e }) => ({ name: e[0], displayName: `${e[0]} · ${e[1]}${e[4] != null ? ` · ${e[4]} m` : ''} (offline package)`, lon: e[2], lat: e[3],
    category: e[1].split(':')[0], type: e[1].split(':')[1] ?? e[1], elevation: e[4], wikidata: null, osm: e[5] }));
}

export async function handleOffline<T>(method: string, path: string): Promise<T> {
  const url = new URL(path, 'http://local'); const q = Object.fromEntries(url.searchParams);
  switch (`${method} ${url.pathname}`) {
    case 'GET /api/geocode': return { provider: 'offline-package', attribution: '© OpenStreetMap contributors (offline package)', results: await localSearch(q.q ?? '', +q.limit || 8) } as T;
    case 'GET /api/reverse': {
      const p: [number, number] = [+q.lon, +q.lat]; const all = await allEntries();
      const best = all.filter((e) => e[1].startsWith('place:') || e[1] === 'peak').map((e) => ({ e, d: haversine(p, [e[2], e[3]]) })).sort((a, b) => a.d - b.d)[0];
      return { name: best && best.d < 5000 ? best.e[0] : null, displayName: best ? `${best.e[0]} (${Math.round(best.d)} m, offline)` : null, countryCode: null } as T;
    }
    case 'GET /api/peaks': {
      const [w, s, e, n] = [+q.west, +q.south, +q.east, +q.north]; const all = await allEntries();
      return { provider: 'offline-package', peaks: all.filter((x) => x[1] === 'peak' && x[2] >= w && x[2] <= e && x[3] >= s && x[3] <= n).map((x) => ({ id: x[5], name: x[0], lon: x[2], lat: x[3], ele: x[4], wikidata: null })) } as T;
    }
    case 'GET /api/status': return { offline: true, providers: [], ai: { configured: false, model: 'offline' } } as T;
    case 'GET /api/me': return { user: null } as T;
    default: throw new ApiError(503, 'unavailable_offline');
  }
}
