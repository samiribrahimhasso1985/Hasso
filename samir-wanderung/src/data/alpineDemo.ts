/**
 * Alpine demo destinations. Coordinates are WGS84 (EPSG:4326) decimal degrees as [lon, lat].
 * Destination coordinates are the ones specified for the demo; trailheads are real OpenStreetMap
 * objects (IDs given) resolved via Nominatim on 2026-11-29. Each demo is routed only inside its own
 * area — the three countries are never connected by a route.
 */
import type { LngLat } from '../engines/route/geo';
import { haversine } from '../engines/route/geo';
import type { Route } from '../engines/route/types';

export interface DemoTrailhead { name: string; coord: LngLat; osm: string }
export interface AlpineDemo {
  id: 'feldberg' | 'oeschinensee' | 'schafberg';
  name: string;
  country: string;
  countryCode: 'de' | 'ch' | 'at';
  region: string;
  category: string;
  destination: LngLat;
  trailheads: DemoTrailhead[];
  /** Maximum distance (m) of any route point from the destination — keeps routing local. */
  maxRadiusM: number;
}

export const ALPINE_DEMOS: AlpineDemo[] = [
  {
    id: 'feldberg', name: 'Feldberg', country: 'Germany', countryCode: 'de', region: 'Baden-Württemberg', category: 'Mountain Hiking',
    destination: [8.00371, 47.87399],
    trailheads: [
      { name: 'Haus der Natur, Feldberg', coord: [8.03485, 47.86022], osm: 'way/102010799' },
      { name: 'Talstation Feldbergbahn-Seebuck', coord: [8.03635, 47.86238], osm: 'node/298197304' },
    ],
    maxRadiusM: 25_000,
  },
  {
    id: 'oeschinensee', name: 'Oeschinensee', country: 'Switzerland', countryCode: 'ch', region: 'Kandersteg, Bernese Oberland', category: 'Alpine Lake Hiking',
    destination: [7.714683, 46.497532],
    trailheads: [
      { name: 'Kandersteg railway station', coord: [7.67151, 46.49556], osm: 'node/3080728382' },
    ],
    maxRadiusM: 25_000,
  },
  {
    id: 'schafberg', name: 'Schafberg', country: 'Austria', countryCode: 'at', region: 'Salzburg, Wolfgangsee', category: 'Alpine Mountain Hiking',
    destination: [13.43439, 47.77614],
    trailheads: [
      { name: 'St. Wolfgang im Salzkammergut', coord: [13.44827, 47.73787], osm: 'node/240051969' },
    ],
    maxRadiusM: 25_000,
  },
];

export const isWgs84 = (c: LngLat) => Number.isFinite(c[0]) && Number.isFinite(c[1]) && Math.abs(c[0]) <= 180 && Math.abs(c[1]) <= 90;

/** Returns an error code when start/destination would leave the demo area (e.g. cross-country routing). */
export function checkDemoPoints(demo: AlpineDemo, start: LngLat, dest: LngLat): null | 'invalid_coordinates' | 'start_outside_demo_area' | 'destination_outside_demo_area' {
  if (!isWgs84(start) || !isWgs84(dest)) return 'invalid_coordinates';
  if (haversine(start, demo.destination) > demo.maxRadiusM) return 'start_outside_demo_area';
  if (haversine(dest, demo.destination) > demo.maxRadiusM) return 'destination_outside_demo_area';
  return null;
}

export interface RouteValidation { ok: boolean; startGapM: number; endGapM: number; maxOffsetM: number; reason?: 'route_does_not_reach_destination' | 'route_does_not_start_at_start' | 'route_leaves_demo_area' | 'no_elevation' }

/**
 * Validates a routing result before it is shown: the path must actually reach the requested points
 * (Valhalla snaps to the nearest path — a large gap means there is no mapped path to the point),
 * stay inside the demo area and carry real DEM elevation.
 */
export function validateDemoRoute(demo: AlpineDemo, route: Route, start: LngLat, dest: LngLat, maxGapM = 500): RouteValidation {
  const startGapM = haversine(route.coords[0], start);
  const endGapM = haversine(route.coords.at(-1)!, dest);
  let maxOffsetM = 0;
  for (const c of route.coords) maxOffsetM = Math.max(maxOffsetM, haversine(c, demo.destination));
  const base = { startGapM, endGapM, maxOffsetM };
  if (startGapM > maxGapM) return { ok: false, ...base, reason: 'route_does_not_start_at_start' };
  if (endGapM > maxGapM) return { ok: false, ...base, reason: 'route_does_not_reach_destination' };
  if (maxOffsetM > demo.maxRadiusM) return { ok: false, ...base, reason: 'route_leaves_demo_area' };
  if (route.elevationCoverage === 0) return { ok: false, ...base, reason: 'no_elevation' };
  return { ok: true, ...base };
}

export interface EuropeTrail { id: string; name: string; lon: number; lat: number; countries: string[]; iso: string | null; lengthKm: number | null; links: number; image: string | null }
export interface EuropeTrailSnapshot { source: string; fetchedAt: string; crs: string; note: string; count: number; rejected: number; items: EuropeTrail[] }
export const loadEuropeTrails = (): Promise<EuropeTrailSnapshot> => import('./europe-hiking.json').then((m) => m.default as EuropeTrailSnapshot);
