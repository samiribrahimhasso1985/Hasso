# Offline 3D terrain — report

## Implementation

* **Terrain source:** the package's `dem.pmtiles` (Terrarium-encoded PNG from Terrain Tiles on AWS: SRTM / GMTED / ETOPO1 / USGS NED …), read from OPFS through the `pmtiles://` protocol. MapLibre uses it as the `raster-dem` source `pkg-dem` for terrain and hillshade.
* **DEM detail:** z ≤ 10 (Basic), ≤ 12 (Standard), ≤ 13 (Detailed). At 47° N that is ≈ 100 m, ≈ 25 m and ≈ 13 m per pixel. The underlying SRTM data is ≈ 30 m, so z13 adds sampling, not real detail.
* **Cesium ion is never used**, online or offline. The CesiumJS globe in World Explorer needs online imagery and terrain, so **in Offline Mode the globe is replaced by a MapLibre 3D terrain view** of the downloaded package (pitch 60°), with an on-screen explanation.
* **Elevation profiles offline:** Trail Explorer, offline routes and live navigation sample heights from the same DEM tiles (`localElevation`).
* **Clear fallback:**
  * no package → message “no verified map package covers this area”
  * damaged package → “run Verify”
  * the user can switch to 2D at any time
  * satellite mode is hidden offline (imagery not licensed for storage)
* **Day / Night:** the theme switch selects the local Liberty (day) or Fiord (night) style stored in the package. It works offline.

## Test results (Chromium, network disabled; `OFFLINE_ACCEPTANCE_TEST_REPORT.md`)

| Step | Result |
|---|---|
| 5. Open downloaded map in Planner (terrain mode) | PASS: 138 distinct colours in the map screenshot; badge “● Offline Mode · Schafberg acceptance test” |
| 11. World Explorer offline → local 3D terrain | PASS: pitch 60°, source `pkg-dem`, 165 distinct colours |
| 12. Video rendered offline over the package terrain | PASS: H.264 MP4, 315 frames |

Screenshots: `docs/screenshots/offline/05-offline-map.png`, `11-offline-3d.png`.

Desktop (Electron, network emulated offline): see `OFFLINE_ACCEPTANCE_TEST_REPORT.md` § Desktop.

## Observations and limits

* Terrain extends somewhat beyond the drawn polygon. DEM tiles are square, and a z12 tile covers ≈ 6 × 6 km. Vector map detail ends at the polygon edge, and outside it only low-zoom world tiles are shown.
* The tests used software WebGL (SwiftShader). Frame rate on real phones with large packages is **not measured**.
* There are no 3D buildings or satellite textures offline.
