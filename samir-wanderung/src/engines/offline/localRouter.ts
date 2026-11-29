/**
 * Offline pedestrian/hiking router over the package graph (built from OSM with foot-access rules).
 * A* on edge cost (= length × path-type factor), route-type limits on OSM sac_scale, intermediate
 * waypoints, penalty-based alternatives, DEM elevation from the package. Never car routing.
 */
import { cumulativeDistances, haversine, resample, type LngLat } from '../route/geo';
import { elevationStats, estimateDifficulty, hikingTimeHours } from '../route/stats';
import type { Place, Route, RouteRequest, RouteType } from '../route/types';
import { readGzipJson } from './packageStore';
import { activePackage, localElevation } from './localMap';
import { PackagesDb, type OfflinePackageRecord } from '../storage/db';

interface RawGraph { nodes: number[]; edges: [number, number, number, number, number, number, number, number][]; geom: number[]; ways: [string | null, string | null, string | null, string | null, number, number][] }
interface Graph { raw: RawGraph; n: number; adjStart: Int32Array; adjEdge: Int32Array; grid: Map<string, number[]>; cell: number }
const SAC = ['hiking', 'mountain_hiking', 'demanding_mountain_hiking', 'alpine_hiking', 'demanding_alpine_hiking', 'difficult_alpine_hiking'];
const MAX_SAC: Record<RouteType, number> = { easier: 1, standard: 3, shortest: 3, mountain: 6 };
const graphs = new Map<string, Promise<Graph>>();

export class OfflineRoutingError extends Error { constructor(public code: string) { super(code); } }

function build(raw: RawGraph): Graph {
  const n = raw.nodes.length / 2; const deg = new Int32Array(n + 1);
  for (const e of raw.edges) { deg[e[0]]++; deg[e[1]]++; }
  const adjStart = new Int32Array(n + 1); for (let i = 0; i < n; i++) adjStart[i + 1] = adjStart[i] + deg[i];
  const fill = adjStart.slice(0, n); const adjEdge = new Int32Array(adjStart[n]);
  raw.edges.forEach((e, i) => { adjEdge[fill[e[0]]++] = i; adjEdge[fill[e[1]]++] = i; });
  const cell = 0.01; const grid = new Map<string, number[]>();
  for (let v = 0; v < n; v++) { const k = `${Math.floor(raw.nodes[2 * v] / cell)},${Math.floor(raw.nodes[2 * v + 1] / cell)}`; (grid.get(k) ?? grid.set(k, []).get(k)!).push(v); }
  return { raw, n, adjStart, adjEdge, grid, cell };
}

export function loadGraph(pkgId: string): Promise<Graph> {
  let g = graphs.get(pkgId);
  if (!g) { g = readGzipJson<RawGraph>(pkgId, 'graph.json.gz').then(build); graphs.set(pkgId, g); }
  return g;
}

const vx = (g: Graph, v: number): LngLat => [g.raw.nodes[2 * v], g.raw.nodes[2 * v + 1]];

/** Nearest graph vertex within maxM metres. */
export function nearestVertex(g: Graph, p: LngLat, maxM = 500): { v: number; d: number } | null {
  const cx = Math.floor(p[0] / g.cell), cy = Math.floor(p[1] / g.cell); let best: { v: number; d: number } | null = null;
  for (let dx = -2; dx <= 2; dx++) for (let dy = -2; dy <= 2; dy++) for (const v of g.grid.get(`${cx + dx},${cy + dy}`) ?? []) {
    const d = haversine(p, vx(g, v)); if (d <= maxM && (!best || d < best.d)) best = { v, d };
  }
  return best;
}

/** Difficulty of a way for route-type limits: OSM sac_scale; a via ferrata without sac_scale counts as the hardest grade. */
export function waySac(way: RawGraph['ways'][number]): number {
  const sac = way[2]; if (sac) return SAC.indexOf(sac) + 1;
  return way[1] === 'via_ferrata' ? 6 : 0;
}
function edgeAllowed(g: Graph, ei: number, type: RouteType): boolean {
  return waySac(g.raw.ways[g.raw.edges[ei][4]]) <= MAX_SAC[type];
}

/** A* shortest path by cost; returns ordered edge list with direction. */
function astar(g: Graph, s: number, t: number, type: RouteType, penalty?: Map<number, number>): { edges: [number, boolean][]; cost: number } | null {
  const target = vx(g, t);
  const gScore = new Float64Array(g.n).fill(Infinity); const prevEdge = new Int32Array(g.n).fill(-1);
  const heap: [number, number][] = []; const push = (f: number, v: number) => { heap.push([f, v]); let i = heap.length - 1; while (i > 0) { const p = (i - 1) >> 1; if (heap[p][0] <= heap[i][0]) break; [heap[p], heap[i]] = [heap[i], heap[p]]; i = p; } };
  const pop = () => { const top = heap[0]; const last = heap.pop()!; if (heap.length) { heap[0] = last; let i = 0; for (;;) { const l = 2 * i + 1, r = l + 1; let m = i; if (l < heap.length && heap[l][0] < heap[m][0]) m = l; if (r < heap.length && heap[r][0] < heap[m][0]) m = r; if (m === i) break; [heap[m], heap[i]] = [heap[i], heap[m]]; i = m; } } return top; };
  gScore[s] = 0; push(haversine(vx(g, s), target) * 0.85, s);
  const closed = new Uint8Array(g.n); let iter = 0;
  while (heap.length) {
    const [, v] = pop(); if (closed[v]) continue; closed[v] = 1;
    if (v === t) break;
    if (++iter > 2_000_000) return null;
    for (let k = g.adjStart[v]; k < g.adjStart[v + 1]; k++) {
      const ei = g.adjEdge[k]; const e = g.raw.edges[ei];
      const forward = e[0] === v; const u = forward ? e[1] : e[0];
      if (e[7] && !forward) continue; // oneway:foot
      if (!edgeAllowed(g, ei, type)) continue;
      const c = (type === 'shortest' ? e[2] : e[3]) * (penalty?.get(ei) ?? 1);
      const ng = gScore[v] + c;
      if (ng < gScore[u]) { gScore[u] = ng; prevEdge[u] = ei; push(ng + haversine(vx(g, u), target) * 0.85, u); }
    }
  }
  if (!Number.isFinite(gScore[t])) return null;
  const out: [number, boolean][] = []; let v = t;
  while (v !== s) { const ei = prevEdge[v]; const e = g.raw.edges[ei]; const forward = e[1] === v; out.push([ei, forward]); v = forward ? e[0] : e[1]; }
  return { edges: out.reverse(), cost: gScore[t] };
}

function edgeCoords(g: Graph, ei: number, forward: boolean): LngLat[] {
  const e = g.raw.edges[ei]; const pts: LngLat[] = [vx(g, e[0])];
  for (let i = 0; i < e[6]; i++) pts.push([g.raw.geom[2 * (e[5] + i)], g.raw.geom[2 * (e[5] + i) + 1]]);
  pts.push(vx(g, e[1])); return forward ? pts : pts.reverse();
}

async function toRoute(pkg: OfflinePackageRecord, g: Graph, legs: [number, boolean][][], label: Route['label'], waypointsIdx: number[]): Promise<Route> {
  const coords: LngLat[] = []; const waypointDistances: number[] = [0]; let maxSac: number | null = null;
  for (const leg of legs) {
    for (const [ei, fw] of leg) {
      const c = edgeCoords(g, ei, fw); coords.push(...(coords.length ? c.slice(1) : c));
      const ws = waySac(g.raw.ways[g.raw.edges[ei][4]]); if (ws) maxSac = Math.max(maxSac ?? 0, ws);
    }
    waypointDistances.push(cumulativeDistances(coords).at(-1) ?? 0);
  }
  void waypointsIdx;
  const cum = cumulativeDistances(coords); const distanceKm = cum.at(-1)! / 1000;
  const sample = resample(coords, 200);
  const z = pkg.manifest.zoom.dem[1];
  const elevation = [];
  for (let i = 0; i < sample.coords.length; i++) elevation.push({ d: sample.dists[i], h: await localElevation(pkg.id, sample.coords[i][0], sample.coords[i][1], z).catch(() => null) });
  const st = elevationStats(elevation);
  const surfaces = new Map<string, number>();
  for (const leg of legs) for (const [ei] of leg) { const s = g.raw.ways[g.raw.edges[ei][4]][3] ?? 'unknown'; surfaces.set(s, (surfaces.get(s) ?? 0) + g.raw.edges[ei][2] / 1000); }
  return {
    id: `off${Date.now().toString(36)}${label}`, label, coords, cum, distanceKm, valhallaTimeS: 0, elevation,
    ascent: st.ascent, descent: st.descent, minEle: st.min, maxEle: st.max, elevationCoverage: st.coverage,
    hikingHours: hikingTimeHours(distanceKm, st.ascent, st.descent), difficulty: estimateDifficulty({ distanceKm, ascentM: st.ascent, maxSac }),
    maxSac, surfaces: [...surfaces].map(([surface, km]) => ({ surface, km: Math.round(km * 100) / 100 })).sort((a, b) => b.km - a.km),
    waypointDistances, maneuvers: [], provider: 'offline-graph', computedAt: new Date().toISOString(),
  };
}

/** Offline route calculation between downloaded locations (all points must lie inside the active package). */
export async function offlineRoutes(req: RouteRequest): Promise<Route[]> {
  const pts = req.points.map((p: Place) => p.coord);
  if (req.roundTrip && pts.length >= 2) pts.push(pts[0]);
  // Use a ready package whose area contains every point (prefer the active one); never mix packages.
  const inside = (p: OfflinePackageRecord) => { const [w, s, e, n] = p.manifest.bbox; return pts.every(([x, y]) => x >= w && x <= e && y >= s && y <= n); };
  const active = await activePackage();
  const ready = (await PackagesDb.list()).filter((p) => p.status === 'ready');
  if (!active && !ready.length) throw new OfflineRoutingError('no_offline_package');
  const pkg = active && inside(active) ? active : ready.find(inside);
  if (!pkg) throw new OfflineRoutingError('point_outside_downloaded_area');
  const g = await loadGraph(pkg.id);
  const vs = pts.map((p) => nearestVertex(g, p));
  if (vs.some((v) => !v)) throw new OfflineRoutingError('no_path_near_point');
  const legs: [number, boolean][][] = [];
  for (let i = 0; i < vs.length - 1; i++) { const r = astar(g, vs[i]!.v, vs[i + 1]!.v, req.type); if (!r) throw new OfflineRoutingError('no_route_offline'); legs.push(r.edges); }
  const main = await toRoute(pkg, g, legs, 'main', []);
  const routes = [main];
  // Alternative (only for simple A→B): penalise edges of the main route and accept a sufficiently different path.
  if (vs.length === 2) {
    const used = new Set(legs[0].map(([ei]) => ei)); const pen = new Map([...used].map((ei) => [ei, 2.2]));
    const alt = astar(g, vs[0]!.v, vs[1]!.v, req.type, pen);
    if (alt) {
      const shared = alt.edges.filter(([ei]) => used.has(ei)).reduce((a, [ei]) => a + g.raw.edges[ei][2], 0);
      const altLen = alt.edges.reduce((a, [ei]) => a + g.raw.edges[ei][2], 0);
      if (shared / altLen < 0.7 && altLen < main.distanceKm * 1000 * 1.6) routes.push(await toRoute(pkg, g, [alt.edges], 'alternative', []));
    }
  }
  return routes;
}
