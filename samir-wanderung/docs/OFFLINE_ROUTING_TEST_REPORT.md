# Offline routing — test report

Router: `src/engines/offline/localRouter.ts` (A\* on the package's OSM foot graph). Architecture: `SSBN_OFFLINE_ARCHITECTURE.md` §4.

## 1. Tests on a real package (Vitest, `tests/offline-router.test.ts`)

**Package:** `pkg_mx1m4vyj_d7a886`, “Salzkammergut (size test)”, 665.1 km², level Standard. The graph has **28,561 nodes and 33,034 edges**.

* All start and end points are real OSM objects taken from the package's own search index.
* Only device storage is mocked: files are read from disk instead of OPFS.
* Elevation is decoded from the package's own `dem.pmtiles` (Terrarium PNG, z12).

| Case | Type | Result | Distance | Ascent / descent | Max. elevation | Max SAC | Routes | Time |
|---|---|---|---|---|---|---|---|---|
| Mönichsee → Schafberg summit (OSM 1,783 m) | mountain | ✓ | 2.32 km | 620 / 132 m | 1,778 m | 4 (alpine_hiking) | 1 | 88 ms ¹ |
| Sankt Gilgen → Zwölferhorn summit (OSM 1,521 m) | standard | ✓ | 4.22 km | 988 / 24 m | 1,513 m | 2 | 2 | 24 ms |
| Fuschl am See → Ellmaustein → back (round trip) | standard | ✓ start = end, 3 waypoint marks | 5.38 km | 351 / 353 m | 993 m | 2 | 1 | 3 ms |
| Sankt Gilgen → Schafberg → Strobl (via waypoint) | mountain | ✓ 2 legs | 18.99 km | 1,396 / 1,399 m | 1,756 m | 4 | 1 | 9 ms |
| Mönichsee → Schafberg | **easier** (T1 only) | ✓ **refused**: `no_route_offline` (no T1-only path to the summit exists) | — | — | — | — | — | — |
| Sankt Gilgen → Fuschl am See | standard | ✓ main + **alternative** | 6.71 km | 275 / 154 m | 796 m | none | 2 | 4 ms |
| Point outside the package (Zugspitze) | standard | ✓ `point_outside_downloaded_area` | | | | | | |
| Point > 600 m from any path (13.2810, 47.6590, found by scanning the graph) | standard | ✓ `no_path_near_point` | | | | | | |
| Graph content | — | ✓ no motorway/trunk ways; foot-accessible ways only | | | | | | |
| Via ferrata without `sac_scale` | — | ✓ counted as grade 6, so only “mountain” may use it | | | | | | |

¹ The first query includes building the adjacency arrays and spatial grid (one-time per package). Time is on the build server's Node.js; phones will be slower.

Summit elevations along the routes are 5–8 m below the OSM summit heights. This is expected from a ≈ 30 m DEM, and the DEM values are shown unaltered.

**Result: 10 / 10 tests passed.**

## 2. Bugs found by these tests and fixed

1. **Via ferrata treated as easy.** `highway=via_ferrata` ways usually carry no `sac_scale`, so they counted as grade 0 and were allowed in “easier” and “standard” routes. Fixed: `waySac()` treats them as the hardest grade. A unit test was added.
2. **Wrong package for routing.** The router always used the *active* package, even when the points lay in another downloaded package. It now uses a ready package containing **all** points; it prefers the active one and never mixes packages.

## 3. In-app test (Chromium, Offline Mode, network disabled)

From `OFFLINE_ACCEPTANCE_TEST_REPORT.md`, step 8:
* Mittersee → Schafberg on the 18.6 km² package: **1.34 km, ascent 384 m, descent 68 m, max. 1,778 m, sac_scale max 4**. The routing panel shows “Offline graph” (no Valhalla).
* Step 10: after an emulated off-route position, **rerouting on the offline graph** succeeded.

## 4. Behaviour and limits

* **Foot only.** The graph holds foot-accessible ways. Public roads where walking is allowed (residential up to primary) are included, with a higher cost than paths. There is no car, bike or public-transport routing.
* **Route types:** standard and shortest ≤ T3, easier ≤ T1, mountain ≤ T6. `oneway:foot` is respected.
* **Points:** they must lie inside one downloaded package and within 500 m of a walkable way. Otherwise the user gets a clear error, never a straight line.
* **Alternatives:** only for A→B. An alternative must share less than 70% with the main route and be less than 1.6× as long, so often only one route is shown.
* **Not available offline:** turn-by-turn instructions (offline routes carry no manoeuvre texts), live closures, and ferries or lifts as transport.
* **Not tested on a phone yet.** Graph load time and memory for large packages, e.g. 3,000 km² with ≈ 150,000 nodes, are unmeasured on mobile hardware.
