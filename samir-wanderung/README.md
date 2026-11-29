# SSBN
**SMART 3D HIKING & NAVIGATION — EXPLORE. NAVIGATE. EXPERIENCE.**

An independent hiking and cinematic navigation web app (installable PWA): real 3D terrain, a CesiumJS digital
globe, real OpenStreetMap hiking routes (Valhalla), cinematic route simulation, live GPS recording, a video studio
that exports real MP4s, offline maps, a mountain safety center, a Wikidata-based world nature atlas, an AI hiking
assistant (server-side) and a social hiking community. UI in English, Deutsch, العربية (RTL) and Kurdî.

**Wanderwege data engine (DE/AT/CH):** PostgreSQL/PostGIS database of OSM hiking-route relations and the trail
network plus swisstopo official trails, with an Europe Hiking Explorer (search, filters, profiles, GPX/GeoJSON/GPKG, 3D).

**Offline Map System:** downloadable map packages (PMTiles vector + DEM, trail data, routing graph, search index,
styles/fonts) stored on the device (OPFS) and SHA-256 verified; Offline Mode blocks every online request and uses
local map, search, routing (A* on the OSM foot graph), 3D terrain, GPS recording and video generation.

```bash
npm install
npm run server   # API on :8787
npm run dev      # app on http://localhost:5173
```
Production: `npm run build && npm start` → http://localhost:8787 (see docs/INSTALLATION_GUIDE.md).

## Structure
```
samir-wanderung/
├── index.html, vite.config.ts (React + Vite + Tailwind + PWA + Cesium assets)
├── server/                 Node server (no framework)
│   ├── index.mjs           HTTP server, static hosting, security headers, routing
│   ├── providers.mjs       Nominatim, Valhalla (route/height/trace_attributes), Open-Meteo, Overpass, Wikidata
│   ├── ai.mjs              AI assistant (Anthropic SDK, structured output; key stays on server)
│   ├── social.mjs          Community API: auth, profiles, feed, groups, events, live sharing, moderation (SQLite)
│   └── data/atlas-seed.json  Real Wikidata results cached for fast first load
├── src/
│   ├── config/providers.ts Provider registry: attribution, licences, offline policy
│   ├── core/               i18n (en/de/ar/ku, RTL), app store + hash router, API client
│   ├── engines/
│   │   ├── map/            MapEngine (MapLibre: DEM terrain, hillshade, contours, satellite, route layers)
│   │   ├── globe/          GlobeEngine (CesiumJS globe, picking, cinematic flights)
│   │   ├── route/          geo math, polyline, Valhalla client, elevation stats, DIN 33466 time, difficulty
│   │   ├── gps/            GPSEngine (Geolocation API), GPX import/export
│   │   ├── animation/      JourneyTimeline, PlaybackController, RouteAnimation/HikerMovement/
│   │   │                   CinematicCamera/ArrivalScene controllers, CinematicJourney orchestrator
│   │   ├── video/          Project model, SceneRenderer, WebCodecs + mp4-muxer exporter, audio mixer
│   │   ├── offline/        Offline packages: OPFS store + resumable download + SHA-256, local map (pmtiles),
│   │   │                   offline router (A*), video library; legacy region tile cache
│   │   ├── storage/        IndexedDB (journeys, tracks, photos, regions, projects, settings)
│   │   ├── weather/ safety/ ai/ atlas/
│   ├── features/           Pages: Home, WorldExplorer, Planner, Cinematic, LiveNavigation, MountainExplorer,
│   │                       Journeys, Atlas, Assistant, Community, Studio, Safety, Offline, Settings
│   └── ui/                 MapView, shared components, WeatherPanel, device health hook
├── pipeline/               Wanderwege engine (download, import-osm, swisstopo, boundaries, update, io) and the
│                           offline package builder (build-package.mjs); schema.sql for PostGIS
├── electron/               Desktop app (embedded server, stable ssbn://app origin)
├── tests/                  vitest unit/server/provider/offline-router tests; e2e/: e2e.mjs, offline-acceptance.mjs,
│                           electron-offline.mjs, trails-3d.mjs (Playwright)
└── docs/                   Audit, test report, guides, release notes, data-source & coverage reports, screenshots
```

## Documentation
- [Alpine demo report](docs/ALPINE_DEMO_REPORT.md) · [App packages (APK, Windows, Linux)](releases/README.md)
- [Final project audit](docs/FINAL_PROJECT_AUDIT.md) · [Test report](docs/TEST_REPORT.md) · [Release notes](docs/RELEASE_NOTES.md)
- [Installation](docs/INSTALLATION_GUIDE.md) · [Deployment](docs/DEPLOYMENT_GUIDE.md) · [Privacy & location](docs/PRIVACY_AND_LOCATION_GUIDE.md)
- [Geographic data sources](docs/GEOGRAPHIC_DATA_SOURCES.md) · [Data coverage](docs/DATA_COVERAGE_REPORT.md) · [Global explorer report](docs/GLOBAL_EXPLORER_REPORT.md) · [Global search tests](docs/GLOBAL_SEARCH_TESTS.md) · [Phase 11 release report](docs/PHASE_11_RELEASE_REPORT.md)

- **Offline:** [Architecture](docs/SSBN_OFFLINE_ARCHITECTURE.md) · [Map download](docs/OFFLINE_MAP_DOWNLOAD_REPORT.md) · [Routing tests](docs/OFFLINE_ROUTING_TEST_REPORT.md) · [3D terrain](docs/OFFLINE_3D_TERRAIN_REPORT.md) · [GPS](docs/OFFLINE_GPS_TEST_REPORT.md) · [Acceptance test](docs/OFFLINE_ACCEPTANCE_TEST_REPORT.md)
- **Wanderwege (DE/AT/CH):** [Summary](docs/EUROPE_TRAIL_DATA_REPORT.md) · [Coverage](docs/COUNTRY_COVERAGE_REPORT.md) · [Import](docs/DATA_IMPORT_REPORT.md) · [Geometry validation](docs/TRAIL_GEOMETRY_VALIDATION.md) · [Licences & attribution](docs/DATA_LICENSES_AND_ATTRIBUTION.md)
- [Brand migration (SAMIR WANDERUNG → SSBN)](docs/SSBN_BRAND_MIGRATION.md)

## Important
Offline support has passed automated acceptance tests in desktop Chromium and in the desktop app, but has **not yet
been verified on a real phone** (see the acceptance report).

Cinematic Journey is a **simulation** of a planned route, not GPS navigation. Route data comes from OpenStreetMap and
may be outdated; SSBN never claims a trail is open or safe and is not a rescue service.
