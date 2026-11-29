# Alpine Demo Report (SSBN, 2026-11-29)

Three real hiking destinations added to the existing app (page **Alpine Demo**, `#/alpine`). The app was renamed
from SAMIR WANDERUNG to **SSBN** on request; architecture and all other features are unchanged.
Europe-wide hiking destinations were also added as a real-data layer (see §4).

## 1. Destinations (WGS84 / EPSG:4326, decimal degrees)
| Demo | Destination (lat, lon) | Verified location (Nominatim reverse) | Real trailhead used as default start (OSM) |
|---|---|---|---|
| Feldberg, DE: Mountain Hiking | 47.87399, 8.00371 | near Todtnauer Hütte, Feldberg, Baden-Württemberg, **DE** | Haus der Natur, `way/102010799` (47.86022, 8.03485); Talstation Feldbergbahn-Seebuck, `node/298197304` |
| Oeschinensee, CH: Alpine Lake Hiking | 46.497532, 7.714683 | Läger, Oeschinensee, Kandersteg, Bern, **CH** | Kandersteg railway station, `node/3080728382` (46.49556, 7.67151) |
| Schafberg, AT: Alpine Mountain Hiking | 47.77614, 13.43439 | Sankt Gilgen, Salzburg, **AT** | St. Wolfgang im Salzkammergut, `node/240051969` (47.73787, 13.44827) |

The destination coordinates are stored exactly as specified (`src/data/alpineDemo.ts`, unit-tested). Users can
also choose any other start or destination: real trailhead chips, worldwide search, coordinates, GPS, or a click
on the map.

## 2. Features
| # | Requirement | Implementation | Status |
|---|---|---|---|
| 1 | Locations on the global 3D map | Cesium globe: 3 demo pins (cyan, labels when zoomed in) plus 1,878 European trails (orange, clustered) | PASS |
| 2 | Selectable destination cards | 3 cards with country, region, category, WGS84 coordinates, Open, Fly from globe | PASS |
| 3 | Globe → destination flight | Globe chips, cards and pin clicks run an eased two-stage flight, crossfade to DEM terrain, then a link back to the demo | PASS |
| 4 | Real terrain & elevation | MapLibre + AWS Terrain Tiles (Terrarium DEM); profile from Valhalla `/height` | PASS |
| 5 | Real start/destination | OSM trailheads (IDs above), search, coordinates, map pick, GPS | PASS |
| 6 | Real foot routing | Valhalla `pedestrian` costing on OSM (4 route types: standard, shortest, easier, mountain) | PASS |
| 7 | Distance, gain, loss, duration, difficulty | Distance from geometry; DEM ascent/descent with hysteresis; DIN 33466 time (estimate); difficulty from OSM `sac_scale` + effort (estimate) | PASS |
| 8 | Progressive route line | Route reveal scene, then a progress line trailing the hiker | PASS |
| 9 | Hiker follows actual geometry | Interpolated along the Valhalla polyline (0.08–0.26 m from the polyline in earlier E2E) | PASS |
| 10 | Cinematic Mode: aerial, follow, free | Inline preview on the demo page + full-screen Cinematic Journey | PASS |
| 11 | Route preview + GPS entry | Preview with play, pause, restart and timeline; "LIVE GPS · Live GPS Navigation" button opens real-GPS navigation with the planned route | PASS (GPS itself: see limitations) |
| 12 | Simulation vs live GPS | "CINEMATIC SIMULATION" badge on map and preview; separate orange "LIVE GPS" entry; explanatory text | PASS |

### Validation rules (enforced in code, `checkDemoPoints` / `validateDemoRoute`)
- Start and destination must be valid WGS84 and within **25 km** of the selected demo destination, so **the three
  countries are never connected by a route**. E2E check: a Feldberg start with a Schafberg destination was
  refused with "The destination is outside this demo area".
- A route is displayed only after validation. It must start and end within **500 m** of the requested points
  (Valhalla snaps to the nearest path, so a larger gap means no mapped path), stay inside the area, and carry DEM
  elevation. Otherwise a clear "Routing data unavailable" message is shown and **no line is drawn**.
- No trail geometry or elevation is ever invented. Without a route there is no polyline and no animation.

## 3. Test results (2026-11-29; live providers, Chromium, software WebGL)
### Live provider tests (vitest)
| Test | Result |
|---|---|
| Feldberg coordinate reverse-geocodes to DE; foot route from the trailhead reaches it (end gap < 100 m); ≥ 90 DEM samples | PASS |
| Oeschinensee: CH; route reaches the lake | PASS |
| Schafberg: AT; route reaches the summit area | PASS |
| Unit: exact coordinates, OSM IDs, cross-demo rejection, route validation (gap, no elevation), Europe snapshot integrity | PASS (4/4) |

### End-to-end (UI), desktop 1440×900
| Destination | Route (standard type, default trailhead) | Ascent / descent | Est. time | Difficulty (est.) | Preview at t = 25 s |
|---|---|---|---|---|---|
| Feldberg | 3.50 km, Haus der Natur → destination | ↑220 m ↓8 m | 1 h 15 min | Easy | 46 % |
| Oeschinensee | 5.02 km, Kandersteg station → lake | ↑530 m ↓110 m | 2 h 37 min | Moderate | 31 % |
| Schafberg | 12.38 km, St. Wolfgang → summit | ↑1422 m ↓244 m | 6 h 47 min | Moderate | 25 % |

Also PASS: camera switching (follow, free, aerial); simulation label visible; live GPS entry visible; cross-country
refusal; Europe list (1,878 trails, 40 countries); globe pins → flight → Oeschinensee terrain → "Alpine Demo" link;
no runtime errors.

### End-to-end, mobile 390×844 (touch)
| Destination | Route shown | Map height | Horizontal overflow |
|---|---|---|---|
| Feldberg | ✓ | 464 px | 0 px |
| Oeschinensee | ✓ | 464 px | 0 px |
| Schafberg | ✓ | 464 px | 0 px |

The first mobile run **failed**: long trail names in the Europe list widened the page, and the phone browser zoomed
out (layout viewport 1892 px). The old overflow check missed this because `innerWidth` grows with the content.
Both the layout and the check were fixed (`scrollWidth` is now compared to the real 390 px), and the second run
passed 11/11.

Screenshots: `docs/screenshots/19-alpine-*-desktop.png`, `22-alpine-*-mobile.png`, `20-globe-europe-trails.png`,
`21-globe-to-oeschinensee-terrain.png`.

## 4. Hiking destinations across Europe
- **1,878 real hiking trails in 40 European countries** from Wikidata: class *hiking trail* (Q2143825) including
  subclasses, located in countries on the continent of Europe (Q46), with coordinate property P625.
- Stored as a dated snapshot (`src/data/europe-hiking.json`, fetched 2026-11-29) with Q-ID, name, countries, length
  (P2043 when present) and image. Refresh it with `node scripts/fetch-europe-hiking.mjs`.
- Validation: WGS84; inside a geographic Europe envelope (lat 34–72, lon −25–45); unique Q-IDs; items without a name
  are excluded (836 rows rejected).
- Shown as clustered points on the 3D globe and as a filterable list (country, search) on the Alpine Demo page.
  Each item has "◍ globe" and "⇢ plan a hike" actions.
- **The Wikidata coordinate is one representative point** (often a trailhead or midpoint), **not the trail geometry**.
  Actual walking routes are only shown after Valhalla calculates them.

## 5. Data sources
OpenStreetMap via Valhalla (FOSSGIS, routing, `/height`, `trace_attributes`), Nominatim (geocoding and reverse
checks), OpenFreeMap (vector basemap), AWS Terrain Tiles (DEM), Esri World Imagery (globe and satellite), Open-Meteo
(weather), and Wikidata (Europe trails, CC0). Attribution is shown in the app. See GEOGRAPHIC_DATA_SOURCES.md.

## 6. Known limitations
- **Live GPS** was not tested on a real device at these locations; positions in automated tests are emulated.
  Live navigation is only meaningful on site.
- **Valhalla alternatives:** Valhalla often returns no alternative routes for these mountain pairs.
- **Route type changes geometry:** the default "standard" type avoids `sac_scale` above 3. The Schafberg standard
  route (12.38 km) differs from the "mountain" type result (15.78 km in an API test). Both are real Valhalla outputs.
- **Difficulty and duration are estimates**, not official trail ratings. Closures, snow and avalanche conditions
  are **not** known to the app; Schafberg and Oeschinensee trails can be snow-covered or closed in winter.
- **Rendering performance:** about 1 fps in this container's software WebGL. GPU devices are untested.
- **Europe layer coverage:** only trails present in Wikidata with coordinates. The absence of a point does not mean
  there are no trails. Some items represent long-distance routes by a single point.
- **Public services:** the public Valhalla, Nominatim and Wikidata services have fair-use limits, and Wikidata had
  occasional 502 errors during testing.
- **Packaging:** the APK and desktop builds were rebuilt with this feature (see `releases/README.md`). They have not
  been tested on physical devices.
