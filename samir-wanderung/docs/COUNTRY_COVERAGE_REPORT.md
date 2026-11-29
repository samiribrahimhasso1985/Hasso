# Country coverage report — DE / AT / CH

**Coverage is never 100% and is not claimed to be.** OpenStreetMap is a volunteer dataset. What SSBN can state is: *what is in the source data*, *what was imported*, and *how it compares to an official reference where one exists* (only Switzerland has an open official hiking-trail dataset).

Data as of: OSM extracts dated 2026-11-29 (DE 02:21:34Z, AT 02:11:21Z; CH 02:33:54Z, updated by replication diffs to 03:04:39Z). swissTLM3D release 2026-07-28.

## 1. What was imported

| | Germany | Austria | Switzerland |
|---|---|---|---|
| Country area (OSM admin boundary) | 381,456 km² ¹ | 83,944 km² | 41,287 km² |
| Hiking route relations touching the country | 54,320 | 11,870 | 25,451 |
| – international (iwn) | 302 | 176 | 37 |
| – national (nwn) | 850 | 213 | 267 |
| – regional (rwn) | 4,797 | 2,780 | 480 |
| – local (lwn) | 46,703 | 8,237 | 24,479 |
| Total length of those routes | 419,786 km | 112,385 km | 74,356 km |
| OSM trail network (path/footway/track/foot=designated) | 4,922,027 segments · 666,909 km | 653,680 · 119,611 km | 793,377 · 114,695 km |
| – path | 259,887 km | 57,770 km | 53,799 km |
| – footway | 135,524 km | 15,971 km | 22,716 km |
| – track (filtered, see import report) | 265,256 km | 42,970 km | 36,970 km |
| – other foot=designated | 6,243 km | 2,901 km | 1,210 km |
| Official signed trails (swisstopo) | — | — | 409,276 segments · 67,017 km |

¹ The OSM `admin_level=2` boundary of Germany includes territorial waters in the North and Baltic Seas. Germany's land area is ≈ 357,600 km². Austria and Switzerland match their official areas.

Routes without a known network value (e.g. `network=none` or free-text values) are imported but not counted in the four network rows.

## 2. Measured coverage against an official reference (Switzerland)

Method:
1. Take a deterministic random sample of **3,000 swisstopo swissTLM3D Wanderweg segments** (ordered by `md5(id)`).
2. For each segment, find the midpoint.
3. Check whether SSBN's **OSM** data lies within 15 m or 30 m of that point.

SQL: `pipeline/coverage-ch.sql` (reproducible; ≈ 2 s with the GiST index).

| swisstopo class | Sample | OSM trail network ≤ 15 m | ≤ 30 m | OSM hiking relations ≤ 15 m | Network **or** relation ≤ 15 m |
|---|---|---|---|---|---|
| Wanderweg (yellow) | 2,332 | 61.1% | 67.5% | 70.6% | **83.5%** |
| Bergwanderweg (white-red-white) | 652 | 77.6% | 82.7% | 64.4% | **85.4%** |
| Alpinwanderweg (white-blue-white) | 16 | 81.3% | 93.8% | 68.8% | **81.3%** (small sample) |
| **All** | **3,000** | 64.8% | 70.9% | 69.3% | **83.9%** |

Interpretation:

* **About 84% of the official Swiss hiking-trail network has OSM data within 15 m in SSBN.**
* Most of the rest lies on **minor public roads**. Many yellow Wanderwege use field and village roads, which the trail-network table deliberately excludes (it holds paths, footways and suitable tracks). Such roads only count when they belong to an OSM hiking relation.
* The remainder is positional offset larger than 15 m, or trails missing from OSM.
* This result **cannot be transferred** to Germany or Austria. There is no open nationwide official trail dataset for them, so their coverage is **not measured**, only described (§1).

## 3. Rules that keep coverage honest in the app

* The OSM trail network is labelled *“OSM ways — not verified routes”* in the Trail Explorer. Unverified footpaths are never presented as official routes.
* “Official” appears **only** for Swiss swisstopo classes.
* Each country's statistics show the exact OSM data timestamp.
* Areas outside DE/AT/CH are out of scope. Features there were removed by `assign-countries.sql` (21,854 segments and 796 routes in the last run).

## 4. Known gaps

* No coverage measurement for DE/AT (no open reference dataset).
* OSM routes tagged without `route=hiking` (e.g. only `route=foot`) are not imported.
* Trail data for the other European countries is **not** in the database. The earlier Wikidata-based “Europe trail atlas” (points, not geometries) is a separate, smaller dataset.
