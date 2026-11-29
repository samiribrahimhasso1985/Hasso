# Data licences and attribution — SSBN Wanderwege engine & offline packages

All data shown in SSBN comes from the sources below. Attribution is displayed in the map attribution control, in the Trail Explorer, in the About section, at the end of rendered videos, and in every offline package's `manifest.json` (`sources`).

## Datasets in the trail database (PostGIS `data_sources`)

| id | Provider / dataset | Licence | Required attribution | Data version (OSM replication timestamp of the extract) |
|---|---|---|---|---|
| `osm-germany` | OpenStreetMap extract Germany (download.openstreetmap.fr) | ODbL 1.0 | © OpenStreetMap contributors | 2026-11-29T02:21:34Z (seq 7392966) |
| `osm-austria` | OpenStreetMap extract Austria (download.openstreetmap.fr) | ODbL 1.0 | © OpenStreetMap contributors | 2026-11-29T02:11:21Z (seq 7392956) |
| `osm-switzerland` | OpenStreetMap extract Switzerland (download.openstreetmap.fr) | ODbL 1.0 | © OpenStreetMap contributors | 2026-11-29T02:33:54Z (seq 7392978)¹ |
| `swisstopo-tlm3d-wanderwege` | swisstopo swissTLM3D — Wanderwege (CH + FL) | swisstopo Open Government Data (OGD) conditions — free use incl. commercial, source must be cited | “Source: Federal Office of Topography swisstopo” | release 2026-07-28 |

¹ After the incremental-update test, Switzerland advances by the number of applied diffs. See `DATA_IMPORT_REPORT.md`.

Geofabrik (`download.geofabrik.de`) is the primary download source in `pipeline/download.sh`. From this build environment its TLS connections were reset, so the identical ODbL extracts from openstreetmap.fr were used. Each extract's MD5 checksum was verified against the published `.md5` file.

### ODbL obligations and how SSBN meets them

* **Attribution:** “© OpenStreetMap contributors” with a link to the copyright page, shown on every map, in exports (GPX `<metadata>`, GeoJSON/GeoPackage export notes) and in offline packages.
* **Share-alike for derived databases:** the trail tables (`trail_segments`, `hiking_routes`, `route_segments` …) are a derivative database of OSM. They remain ODbL-licensed. Anyone who publicly distributes the database or a package must offer it under ODbL. OSM ids are preserved, so every element can be traced back to its source.
* **Produced Works** (map images, rendered videos) only require attribution.
* **No mixing** with incompatibly licensed data: swisstopo data is stored in its own rows (`source_id = swisstopo-…`, `official_class`) and is never merged into OSM geometries.

### swisstopo

* The data is downloaded via the official STAC API (`data.geo.admin.ch`), GeoPackage EPSG:2056, and transformed to WGS84 (EPSG:4326) with GDAL `ogr2ogr`.
* Under the OGD terms the source must be named. SSBN shows “Source: Federal Office of Topography swisstopo” wherever the official classes (Wanderweg / Bergwanderweg / Alpinwanderweg) are displayed.
* SSBN uses swisstopo **only for Swiss official trail classification**. The OSM network is not labelled “official” anywhere else.
* swisstopo “GPX-Tracks” (the user-uploaded tracks on map.geo.admin.ch) were **not** imported: they have no bulk-download licence.

## Map, terrain and other providers

| Provider | Use | Online | Offline package | Terms |
|---|---|---|---|---|
| OpenFreeMap (OpenMapTiles schema, styles *Liberty*/*Fiord*) | vector basemap, sprites, fonts | ✓ | ✓ vector tiles, styles, sprites, glyphs | OpenFreeMap allows free use without keys, including bulk downloads. Data © OpenMapTiles © OpenStreetMap contributors. Fonts: OFL. |
| Terrain Tiles on AWS (Terrarium, Mapzen/Tilezen) | 3D terrain, hillshade, elevation profiles | ✓ | ✓ DEM tiles | AWS Open Data. Attribution: Mapzen/Tilezen; sources SRTM, GMTED2010, ETOPO1, USGS NED, Copernicus/EU-DEM where used, etc. |
| Valhalla (FOSSGIS public instance) | online routing, height, trace attributes | ✓ | ✗ (offline routing uses SSBN's own graph built from OSM) | FOSSGIS usage policy: fair use, no bulk requests |
| Nominatim (OSMF) | online geocoding | ✓ | ✗ (offline: local search index) | max 1 request/s, identifying User-Agent, results cached on the server |
| Overpass API | online POIs and peaks | ✓ | ✗ | fair use; queries are kept small (bbox-limited) |
| Esri World Imagery | satellite mode | ✓ | **✗ excluded** | terms do not allow offline storage, so satellite mode is hidden in Offline Mode |
| OpenStreetMap.org raster tiles | — | ✗ | **✗ excluded** | the OSMF tile usage policy forbids bulk download |
| Open-Meteo | weather | ✓ | ✗ (forecasts are time-sensitive) | CC BY 4.0, attribution “Weather data by Open-Meteo.com” |
| Wikidata | Europe trail atlas, descriptions | ✓ (snapshot bundled) | ✓ (bundled snapshot) | CC0 |
| Fonts Inter, Space Grotesk, Noto Sans Arabic (@fontsource, bundled) | UI | ✓ | ✓ | SIL Open Font License 1.1 |

## Rate limits respected

* **Overpass:** never used for country-wide trail data. All bulk trail data comes from extract files, not API queries.
* **Replication diffs** (`pipeline/update.sh`) are fetched sequentially, with a configurable cap on the number of diffs per run.
* **Offline package builds** fetch only the tiles inside the selected polygon and level. Each level has an area cap (20,000 / 3,000 / 800 km²), and builds run sequentially per package.
