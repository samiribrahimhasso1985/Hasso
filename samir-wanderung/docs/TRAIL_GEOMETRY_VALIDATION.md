# Trail geometry validation — DE / AT / CH

Validation is done in two places:

* during reconstruction in `pipeline/import-osm.mjs`
* on the finished PostGIS tables (SQL checks below)

All coordinates come from OpenStreetMap or swisstopo source geometries. **No coordinate is generated, interpolated or invented.** A gap in a route stays a gap: parts are never joined by artificial straight lines.

## 1. Route reconstruction rules (`import-osm.mjs`)

1. Read the members of each `route=hiking` relation in their OSM order. Super-relations (relations of relations) are counted and flattened only through their own way members.
2. For each member way, take its geometry from the extract via `osmium export`, with locations on the ways.
3. **Ordered chaining:** each way is attached to the current part at its first or last node, reversed if needed. If no endpoint matches, a new part starts. The gap distance between the two parts is measured (haversine) and stored as `gap_count` plus the maximum gap.
4. Members whose way is not in the extract are counted in `missing_ways` and never guessed.
5. Duplicate members (the same way listed twice) are counted and used only once.
6. Coordinates are checked to be finite numbers within the valid WGS84 range. Invalid ones are counted in `invalid_coords`; there were 0 in all three countries.
7. The result is a WGS84 (EPSG:4326) `MultiLineString`, plus `is_continuous = (parts = 1 AND missing_ways = 0)` and `length_m` as the geodesic sum of the parts.

## 2. Results at import (per extract, before country assignment)

| Metric | DE | AT | CH |
|---|---|---|---|
| `route=hiking` relations in extract | 57,986 | 13,075 | 27,293 |
| Routes built | 56,997 | 12,872 | 26,621 |
| Continuous (one part, nothing missing) | 43,090 (75.6%) | 8,202 (63.7%) | 22,163 (83.3%) |
| With gaps (more than one part) | 13,044 | 4,147 | 3,910 |
| With missing member ways | 1,348 | 818 | 690 |
| Empty geometry (no member way available) | 82 | 12 | 28 |
| Duplicate member entries | 4,708 | 734 | 398 |
| Invalid coordinates | 0 | 0 | 0 |
| Super-relations | 226 | 72 | 124 |

Differences between “relations in extract” and “routes built” come from relations that are only parents (super-relations) or have no way members at all.

## 3. Checks on the final tables (after country assignment, 2026-11-29)

| Check | Result |
|---|---|
| `trail_segments` rows with SRID ≠ 4326 | **0** of 6,778,360 |
| `trail_segments` with invalid geometry (`NOT ST_IsValid`) | **0** |
| `trail_segments` with fewer than 2 points | **0** |
| `trail_segments` outside the DACH bounding box (5.8–17.2°E, 45.8–55.1°N) | **0** |
| `hiking_routes` outside the DACH bounding box | **0** |
| `hiking_routes` with invalid geometry | **0** |
| `hiking_routes` with NULL geometry | **0** (removed by `assign-countries.sql`) |

### Routes per country (a cross-border route counts in each country it touches)

| Country | Routes | Not continuous | With missing ways | Total gaps |
|---|---|---|---|---|
| DE | 54,320 | 12,735 | 325 | 57,471 |
| AT | 11,870 | 4,011 | 193 | 14,556 |
| CH | 25,451 | 3,861 | 164 | 9,535 |

## 4. How gaps are shown to the user

* **Trail Explorer:** each route shows *“✓ continuous”* or *“N parts, M gaps (max X m) · K missing ways”*. Examples from the E2E run:
  * Rennsteig: *3 parts, 2 gaps (max 31 m)*
  * Voralpenweg 604A: *43 parts, 42 gaps (max 13,457 m)*
* **Cinematic animation:** only the longest continuous part is animated, and the UI says so. A route with gaps is never animated as if it were one line.
* **Exports** (GPX/GeoJSON/GPKG) keep the parts separate: multiple `<trkseg>`, MultiLineString.

## 5. Spot checks against reality (3D map, E2E `tests/e2e/trails-3d.mjs`)

| Country | Route (OSM) | Length | Members | Ascent (DEM) | GPX points | Drawn on 3D map |
|---|---|---|---|---|---|---|
| DE | Rennsteig (rwn, ref R) | 169.1 km | 584 ways | 3,176 m | 5,745 | ✓ (42,137 highlight pixels) |
| AT | Voralpenweg (nwn, ref 604A) | 61.8 km | 158 ways | 3,908 m | 3,410 | ✓ (18,032) |
| CH | Via Alpina (nwn, ref 1) | 29.5 km | 163 ways | 1,966 m | 2,317 | ✓ (3,432) |

The Rennsteig is commonly described as ≈ 169–170 km long, which matches the OSM reconstruction. Screenshots are in `docs/screenshots/trails/`.

## 6. Known limitations

* A route marked continuous is continuous **in OSM**. Whether it is passable today (closures, damage) is not validated.
* The gap threshold is exact endpoint matching on shared OSM nodes. Two ways that touch without sharing a node count as a gap; this is correct OSM topology, but it can make routes look more broken than they are on the ground.
* Elevation profiles use the Terrarium DEM (SRTM/GMTED-based, ≈ 30 m resolution at z13). Short, steep sections are smoothed.
