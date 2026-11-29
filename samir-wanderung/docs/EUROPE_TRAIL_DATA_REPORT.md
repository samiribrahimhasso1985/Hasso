# SSBN Wanderwege data engine — summary report (DE / AT / CH)

Status: **implemented and tested for Germany, Austria and Switzerland.** Other European countries: the pipeline is country-generic (`download.sh <country>` plus a boundary), but **no other country has been imported**.

## What exists

| Requirement | Implementation | Verified |
|---|---|---|
| OSM trail network (path, footway, track where appropriate, foot=designated) | `import-osm.mjs` network export with filter rules | ✓ 6.37 M OSM segments (DE+AT+CH) |
| `route=hiking` relations iwn/nwn/rwn/lwn | ordered reconstruction, gaps/missing ways kept honest | ✓ 91,269 distinct routes |
| swisstopo SwissTLM3D hiking trails | STAC → GPKG → EPSG:4326, official classes | ✓ 409,276 segments, 67,017 km |
| swisstopo GPX-Tracks | **not imported**: no bulk licence | — |
| Independent country downloads, resume, checksum | `download.sh` (Geofabrik → openstreetmap.fr fallback, MD5) | ✓ all three |
| Incremental updates | `update.sh` (replication diffs + apply-changes) | ✓ CH: 30 diffs, seq 7392978 → 7393008 |
| Ordered geometry, WGS84, validation, OSM ids kept | see `TRAIL_GEOMETRY_VALIDATION.md` | ✓ 0 invalid / 0 out of area |
| Attribution and licences | `data_sources`, UI, exports, packages | ✓ see `DATA_LICENSES_AND_ATTRIBUTION.md` |
| GeoJSON / GPX / GeoPackage import + export | `io.sh`, API `/api/trails-db/routes/:id/export.*` | ✓ GPKG 315, GeoJSON 210, GPX round trip 315 |
| Spatial indexing | GiST + pg_trgm + B-tree | ✓ (coverage query ≈ 2 s on 6.8 M rows) |
| PostGIS tables (countries, trail_segments, hiking_routes, route_segments, trail_attributes, elevation_profiles, data_sources, import_jobs, update_history) | `pipeline/schema.sql` | ✓ populated |
| Country boundaries + geometric assignment | `boundaries.sh`, `assign-countries.sql` | ✓ |
| Europe Hiking Explorer UI | `src/features/TrailExplorer.tsx` (online), `OfflineTrails.tsx` (offline packages) | ✓ E2E per country |
| Country selection, network visualisation (MVT), search by name/ref, difficulty/distance filters, detail, elevation profile, GPX/GeoJSON download, 3D, open in Cinematic | same | ✓ (`tests/e2e/trails-3d.mjs`: DE, AT, CH all PASS) |

## Numbers

See `DATA_IMPORT_REPORT.md` (runs, durations, filters) and `COUNTRY_COVERAGE_REPORT.md` (per-country content, measured Swiss coverage).

| | DE | AT | CH |
|---|---|---|---|
| Hiking routes | 54,320 | 11,870 | 25,451 |
| Continuous | 41,585 | 7,859 | 21,590 |
| OSM trail network | 666,909 km | 119,611 km | 114,695 km |
| Official network | — | — | 67,017 km (swisstopo) |
| Import time | 991 s | 163 s | 139 s (169 s after update) |

## 3D verification (E2E, Chromium + SwiftShader)

```
PASS DE  Rennsteig          169.1 km  3 parts (2 gaps, max 31 m)   ascent 3,176 m  GPX 5,745 pts  ODbL ✓
PASS AT  Voralpenweg 604A    61.8 km  43 parts (42 gaps)          ascent 3,908 m  GPX 3,410 pts  ODbL ✓
PASS CH  Via Alpina 1        29.5 km  continuous                  ascent 1,966 m  GPX 2,317 pts  ODbL ✓
```

Screenshots: `docs/screenshots/trails/DE-route-3d.png`, `AT-route-3d.png`, `CH-route-3d.png`.

## Problems found and fixed during this work

1. The importer used a constant before its definition, which made the first CH job fail. Fixed and re-run.
2. The replication state was taken from the server's latest `state.txt` instead of the extract's PBF header. Fixed in the importer, and the stored values were corrected with an audit trail (`update_history` 5–7).
3. Extract border buffers caused duplicates and wrong countries. Fixed by geometric assignment against the official boundaries.
4. Geofabrik was unreachable from the build network, so download.openstreetmap.fr (same ODbL data, MD5-checked) was used.

## Limits (not hidden)

* No coverage measurement for DE/AT: there is no open official reference.
* Swiss official coverage by OSM in SSBN: **≈ 84%** within 15 m. Not 100%.
* The trail-network table excludes ordinary roads, so road sections of hiking trails appear only through route relations.
* The database runs on the SSBN server. The app needs that server for the online Trail Explorer. Offline, only the routes inside downloaded packages are available.
* Countries outside DE/AT/CH are not imported.
