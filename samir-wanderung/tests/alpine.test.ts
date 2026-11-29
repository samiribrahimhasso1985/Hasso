import { describe, it, expect } from 'vitest';
import { ALPINE_DEMOS, checkDemoPoints, validateDemoRoute, isWgs84 } from '../src/data/alpineDemo';
import europe from '../src/data/europe-hiking.json';
import { cumulativeDistances, type LngLat } from '../src/engines/route/geo';
import type { Route } from '../src/engines/route/types';

const fakeRouteFrom = (coords: LngLat[], coverage = 1): Route => {
  const cum = cumulativeDistances(coords);
  return { id: 't', label: 'main', coords, cum, distanceKm: cum.at(-1)! / 1000, valhallaTimeS: 0, elevation: [], ascent: 0, descent: 0, minEle: null, maxEle: null,
    elevationCoverage: coverage, hikingHours: 0, difficulty: 'easy', maxSac: null, surfaces: [], waypointDistances: [0, cum.at(-1)!], maneuvers: [], provider: 'valhalla', computedAt: '' };
};

describe('alpine demo data', () => {
  it('uses the specified WGS84 coordinates', () => {
    const by = Object.fromEntries(ALPINE_DEMOS.map((d) => [d.id, d.destination]));
    expect(by.feldberg).toEqual([8.00371, 47.87399]);
    expect(by.oeschinensee).toEqual([7.714683, 46.497532]);
    expect(by.schafberg).toEqual([13.43439, 47.77614]);
    for (const d of ALPINE_DEMOS) { expect(isWgs84(d.destination)).toBe(true); for (const t of d.trailheads) expect(t.osm).toMatch(/^(node|way|relation)\/\d+$/); }
  });
  it('never connects the three countries: cross-demo points are rejected', () => {
    const [fb, oe, sb] = ALPINE_DEMOS;
    expect(checkDemoPoints(fb, fb.trailheads[0].coord, fb.destination)).toBeNull();
    expect(checkDemoPoints(fb, oe.destination, fb.destination)).toBe('start_outside_demo_area');
    expect(checkDemoPoints(oe, oe.trailheads[0].coord, sb.destination)).toBe('destination_outside_demo_area');
    expect(checkDemoPoints(sb, [999, 0], sb.destination)).toBe('invalid_coordinates');
  });
  it('rejects routes that do not reach the destination or lack elevation', () => {
    const d = ALPINE_DEMOS[0];
    const s = d.trailheads[0].coord;
    expect(validateDemoRoute(d, fakeRouteFrom([s, d.destination]), s, d.destination).ok).toBe(true);
    expect(validateDemoRoute(d, fakeRouteFrom([s, [8.02, 47.87]]), s, d.destination).reason).toBe('route_does_not_reach_destination');
    expect(validateDemoRoute(d, fakeRouteFrom([s, d.destination], 0), s, d.destination).reason).toBe('no_elevation');
  });
  it('Europe hiking snapshot: real Wikidata IDs, WGS84 coordinates inside Europe, no duplicates', () => {
    expect(europe.count).toBeGreaterThan(1000);
    const ids = new Set<string>();
    for (const t of europe.items) {
      expect(t.id).toMatch(/^Q\d+$/); expect(ids.has(t.id)).toBe(false); ids.add(t.id);
      expect(t.lat).toBeGreaterThanOrEqual(34); expect(t.lat).toBeLessThanOrEqual(72); expect(t.lon).toBeGreaterThanOrEqual(-25); expect(t.lon).toBeLessThanOrEqual(45);
    }
    expect(new Set(europe.items.flatMap((t) => t.countries)).size).toBeGreaterThan(30);
  });
});
