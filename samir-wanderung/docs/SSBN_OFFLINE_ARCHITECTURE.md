# SSBN — Offline architecture

Offline support in SSBN is **not** based on the browser HTTP cache or the service worker. Map data lives in
**offline packages**: real files, built on the server from licensed sources, downloaded into the device's
**Origin Private File System (OPFS)**, verified with SHA-256 and read directly by the app.
The service worker only precaches the application shell (HTML/JS/CSS/fonts) so the web app can start without a network.

```
 SERVER (online)                                              DEVICE
 ┌──────────────────────────────┐   HTTP Range, resumable     ┌──────────────────────────────────────┐
 │ POST /api/offline/estimate   │                             │ OPFS packages/<id>/                  │
 │ POST /api/offline/packages ──┼─► pipeline/build-package.mjs│   vector.pmtiles  dem.pmtiles        │
 │ GET  /api/offline/packages/id│   (background job)          │   trails.geojson.gz trails.gpkg      │
 │ GET  …/files/<name>  ────────┼────────────────────────────►│   graph.json.gz search.json.gz       │
 │ GET  …/update-check          │                             │   assets.json.gz  manifest.json      │
 └──────────────────────────────┘                             │ IndexedDB ssbn: packages (registry), │
                                                              │   journeys, videos, settings…        │
                                                              └──────────────────────────────────────┘
```

## 1. Package contents (`pipeline/build-package.mjs`)

| File | Content | Source / licence |
|---|---|---|
| `vector.pmtiles` | OpenMapTiles vector tiles (z0 … 12/14) covering the polygon | OpenFreeMap (© OpenMapTiles, © OSM contributors, ODbL); OpenFreeMap permits bulk use |
| `dem.pmtiles` | Terrarium-encoded elevation PNG tiles (z0 … 10/12/13) | Terrain Tiles on AWS Open Data (Mapzen/Tilezen; SRTM, GMTED, ETOPO1, USGS NED …) |
| `trails.geojson.gz`, `trails.gpkg` | OSM hiking route relations (`route=hiking`, iwn/nwn/rwn/lwn) + trail network segments, clipped to the polygon, with OSM ids | SSBN PostGIS database (OSM via Geofabrik / openstreetmap.fr extracts; ODbL) |
| `graph.json.gz` | Walkable routing graph: vertices, edges `[from,to,length_m,cost,way,geomStart,geomCount,onewayFoot]`, ways `[name,highway,sac_scale,surface,inHikingRoute,osmWayId]`, geometry | Raw OSM country extracts via `osmium extract -p` (polygon) → filtered highways, foot-access rules |
| `search.json.gz` | Local search index: places, peaks (with `ele`), saddles, huts, viewpoints, lakes, named routes `[name,kind,lon,lat,ele,osm]` (deduplicated by OSM id) | OSM |
| `assets.json.gz` | Map styles day = *Liberty*, night = *Fiord*, sprites and glyph PBFs (base64) | OpenFreeMap styles (BSD/OFL fonts) |
| `manifest.json` | id, name, level, polygon, bbox, area, zoom ranges, countries + OSM data timestamp, counts, **SHA-256 + size of every file**, sources, licences, excluded datasets | — |

**Detail levels:**

| Level | Vector zoom | DEM zoom | Maximum area |
|---|---|---|---|
| Basic | ≤ 12 | ≤ 10 | 20,000 km² |
| Standard | ≤ 14 | ≤ 12 | 3,000 km² |
| Detailed | ≤ 14 | ≤ 13 | 800 km² |

**Excluded on purpose (licence/terms):** Esri World Imagery, OSM.org raster tiles and weather forecasts. Satellite mode is therefore hidden in Offline Mode.

Formats: PMTiles (built via MBTiles + `pmtiles convert`, checked with `pmtiles verify`), GeoPackage, GeoJSON, plus GPX export in the app.

## 2. Download, integrity and storage (`src/engines/offline/packageStore.ts`)

* Free space is checked against `navigator.storage.estimate()`, with 10% headroom. `navigator.storage.persist()` is requested.
* Each file is streamed straight into OPFS. **Pause / interruption / crash:** the next attempt reads how many bytes are already present and continues with `Range: bytes=<have>-`. A file larger than expected is restarted.
* Before the package is marked `ready`, **every file's size and SHA-256 are compared with the manifest**. A mismatching file is deleted and the package is marked `failed`. “Verify” repeats this check at any time, offline included.
* The registry (`packages` store) holds the status: `downloading`, `paused`, `verifying`, `ready` or `failed`. Progress is stored per file.
* **Delete** removes only `packages/<id>/` and the registry entry. Journeys, tracks, photos and videos live in other stores and are never touched.
* **Update:** `update-check` compares the package's OSM data timestamp per country with the server's current import. A newer import means the area must be rebuilt; there are no delta updates.

## 3. OFFLINE MODE (`src/core/offlineMode.ts`)

* Offline Mode is active when the user switches it on (header button) **or** when `navigator.onLine === false`.
* **Fetch guard:** while it is active, `window.fetch` rejects every request that is not same-origin static, `blob:` or `data:`. That includes the app's own `/api/*`. Every blocked URL is recorded and the count is shown in the sidebar.
* `api()` routes calls to `offlineApi.ts`:
  * geocode, reverse geocoding, peaks, status → the local search index
  * everything else → `503 unavailable_offline`, which the UI shows as an error, never as fake data
* MapLibre gets a **fully local style**:
  * `pmtiles://` (OPFS `File` via `FileSource`) for vector tiles and the DEM
  * `ssbnasset://` for sprites and glyphs
  * remote sources are dropped
* Known limits of the guard:
  * Requests made inside web workers or by `<img>`/`<link>` elements are not intercepted. The local style creates none.
  * Cesium is not loaded offline.

## 4. Offline routing (`src/engines/offline/localRouter.ts`)

* A\* search on the package graph: CSR adjacency, spatial grid for snapping (≤ 500 m) and a heuristic of 0.85 × straight-line distance.
* Each route type sets the highest allowed SAC scale:

  | Route type | Max SAC |
  |---|---|
  | Easier | ≤ 1 |
  | Standard | ≤ 3 |
  | Shortest | ≤ 3 |
  | Mountain | ≤ 6 |

* `oneway:foot` is respected. The graph contains only walkable ways (`foot=no` and motorways are excluded), so there is no car routing.
* **Alternatives:** found by penalising edges already used (×2.2). An alternative is accepted only if it shares under 70% of its length with the first route and is under 1.6× as long.
* Distance, ascent/descent and min/max elevation come from the package DEM. Surfaces and the maximum SAC scale come from the graph's way attributes.
* Errors are explicit:
  * `no_offline_package`
  * `point_outside_downloaded_area`
  * `no_path_near_point`
  * `no_route_offline`
* Live Navigation rerouting uses the same router when offline.

## 5. Offline 3D terrain

* MapLibre terrain uses source `pkg-dem` (the package's `dem.pmtiles`), with hillshade on the same source. Cesium ion is never used.
* The CesiumJS globe needs online imagery and terrain. In Offline Mode, World Explorer shows a local MapLibre 3D terrain view of the package and says so on screen.
* Outside the package polygon there is no map or terrain data (the DEM tile pyramid covers a slightly larger rectangle).

## 6. GPS offline

* Geolocation comes from the device receiver; no network is needed. Tracking, pause/resume, distance, speed, altitude, accuracy, progress, remaining distance, off-route detection, offline reroute, crash recovery (`activeTrack` store) and GPX export all run locally.
* Tracks are never uploaded automatically.

## 7. Video offline

* The Studio renderer creates its map via `autoStyle()`, so it renders from the package when offline.
* Finished MP4s can be saved into OPFS (`videos/<id>.mp4` plus the `videos` store) and played from the device library without internet.

## 8. Platforms

| Platform | App shell offline | Package storage | Notes |
|---|---|---|---|
| Web / PWA (Chromium) | service-worker precache | OPFS | tested (see `OFFLINE_ACCEPTANCE_TEST_REPORT.md`) |
| Desktop (Electron) | embedded server serves `dist/` locally | OPFS on the stable origin `ssbn://app` | origin fix implemented; **not yet re-tested after the change** |
| Android (Capacitor) | bundled assets | OPFS in WebView | Building packages needs a configured SSBN server (Settings → Server). Resumable streaming through the CapacitorHttp fetch patch is **untested on a device**. |
| iOS | — | — | no iOS build exists |
