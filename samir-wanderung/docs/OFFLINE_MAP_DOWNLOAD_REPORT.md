# Offline map download — report

Workflow in the app (**Offline Maps → Offline Map Manager**):

**SELECT REGION → DETAIL LEVEL → ESTIMATE SIZE → DOWNLOAD → VERIFY PACKAGE → READY**

The current step is highlighted. The selected area (amber) and the coverage of downloaded packages (dashed turquoise) are drawn on the map.

| Function | Status |
|---|---|
| World/regional map; go to country (DE/AT/CH from the trail database) | ✓ |
| Zoom, use current view, **draw rectangle**, **draw polygon** (up to 199 points) | ✓ |
| Detail level Basic / Standard / Detailed, with limits | ✓ |
| Size estimate before download (tile counts for the exact polygon; learned per-zoom sizes) | ✓ |
| Warning above 300 MB, and when free storage is too low | ✓ |
| **DOWNLOAD MAP** button | ✓ |
| Server build progress (vector tiles, elevation tiles, trail data, routing graph, search index, map assets, verifying) | ✓ |
| Download progress per file, **pause**, **resume** (HTTP Range), **cancel** | ✓ |
| Interrupted download continues where it stopped (bytes already in OPFS are kept) | ✓ by design (Range + per-file size check). Pausing is exercised by the UI; a forced network cut mid-file was **not** separately tested. |
| SHA-256 verification of every file before READY; “Verify” at any time (offline too) | ✓ tested |
| Delete package (journeys, tracks and videos untouched) | ✓ |
| Update check (newer OSM data on the server than in the package) | ✓ (rebuild needed, no delta) |
| Storage dashboard | ✓ shows vector, terrain, trail database, graph, search index, styles/fonts, imagery (0, not licensed), browser usage/quota/available, persistence, last update, journey count |

## Package formats

* `vector.pmtiles` (MVT, gzip) and `dem.pmtiles` (Terrarium PNG)
* `trails.geojson.gz`, `trails.gpkg` (GeoPackage), `graph.json.gz`, `search.json.gz`, `assets.json.gz`
* `manifest.json` with SHA-256 per file, sources and licences

GPX is exported per route or track in the app. Packages contain **no screenshots or raster captures** of the map.

## Real packages built and their sizes

| Package | Level | Area | Vector tiles | DEM tiles | Routes | Graph edges | Search entries | **Real size** |
|---|---|---|---|---|---|---|---|---|
| `pkg_mx1l8p5e_aab558` (acceptance run 1) | standard | 8.3 km² | 27 | 14 | 9 | 191 | 22 | **6.44 MB** |
| `pkg_mx1loz7m_cc0101` (acceptance run 2) | standard | 18.6 km² | 35 | 14 | 16 | 363 | 34 | **6.61 MB** |
| `pkg_test_schafberg` | standard | 43.2 km² | 52 | 18 | 26 | 2,563 | 68 ¹ | **7.85 MB** |
| `pkg_mx1m4vyj_d7a886` Salzkammergut | standard | 665.1 km² | 406 | 41 | 162 | 33,034 | 791 | **21.72 MB** |

¹ Built before the search-index de-duplication, so it still contains duplicate entries from overlapping country extracts.

File breakdown of the 665 km² package:

| File | Size |
|---|---|
| vector.pmtiles | 9.55 MB |
| dem.pmtiles | 5.10 MB |
| trails.gpkg | 3.16 MB |
| graph.json.gz | 1.74 MB |
| assets.json.gz | 1.31 MB |
| trails.geojson.gz | 0.84 MB |
| search.json.gz | 0.02 MB |

About 1.3 MB of every package is styles, sprites and fonts, and ≈ 3 MB is the world-wide low-zoom tiles (z0–8). That fixed part dominates small packages.

## Size estimate accuracy

The estimator was improved during testing:

1. **First version** (fixed average tile size, 60 kB/km² for data): the 665 km² package was estimated at **86.6 MB vs 21.7 MB real** (+300%).
2. **Final version:** per-zoom average tile sizes and data bytes per km², both learned from built packages. The builder now records per-zoom byte counts (`zoomStats`); older packages were backfilled from their PMTiles.

Leave-one-out check (each package estimated *without* its own data):

| Package | Estimate | Real | Error |
|---|---|---|---|
| 8.3 km² | 6.56 MB | 6.44 MB | +2% |
| 18.6 km² | 6.76 MB | 6.61 MB | +2% |
| 43.2 km² | 7.89 MB | 7.85 MB | 0% |
| 665 km² | 26.18 MB | 21.72 MB | +21% |

The UI says the estimate can be off by about ±50% because map density varies (towns, lakes, coastlines). All learned samples are from the Salzkammergut. Accuracy for flat lowlands or dense cities is **not measured**.

## Download path in the acceptance test (Chromium)

The 18.6 km² package was drawn as a rectangle in the UI, built by the server, downloaded into OPFS, verified (SHA-256) and marked READY. After the app was closed and restarted offline, it opened and verified again (`OFFLINE_ACCEPTANCE_TEST_REPORT.md`, steps 1 and 14).

## Limits

* Building needs the SSBN server and an internet connection. A package is never built on the phone.
* There are no ready-made country packages: the per-package limits are 20,000 / 3,000 / 800 km².
* No satellite imagery offline (Esri terms).
* Background download with the app closed is **not** supported: the web app must stay open, and the download resumes on the next start.
