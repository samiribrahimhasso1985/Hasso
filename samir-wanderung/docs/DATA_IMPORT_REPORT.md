# Data import report — SSBN Wanderwege engine (DE / AT / CH)

All numbers below come from the logs of the real import runs on 2026-11-29 (`import_jobs`, `update_history`, `/tmp/claude-0/import-*.log`). Nothing is estimated.

## Pipeline

```
download.sh <country>        Geofabrik → fallback download.openstreetmap.fr; resume (curl -C -); MD5 check; <c>.source.txt
import-osm.mjs <country>     osmium tags-filter → route relations (OPL) + member way geometries (GeoJSONSeq)
                             → ordered route reconstruction + validation → trail network export
                             → load.sql (\copy) → PostGIS (one transaction per country)
import-swisstopo.sh          STAC API → swissTLM3D GeoPackage (EPSG:2056) → ogr2ogr → EPSG:4326 → official classes
boundaries.sh <country>      OSM admin_level=2 boundary (ISO3166-1) → countries.boundary + subdivided parts
assign-countries.sql         geometric country assignment, cross-border dedupe, drop out-of-scope features
update.sh <country> [n]      OSM replication diffs (osmChange) → osmium apply-changes → re-import → update_history
io.sh                        export DE|AT|CH as GeoJSON / GeoPackage / GPX; import GPX/GeoJSON/GPKG with licence note
```

Each country is downloaded and imported **independently**. A failure in one country does not affect the others: the jobs are separate rows in `import_jobs`, each country loads in its own transaction, and each has its own replication state.

## Source extracts

| Country | File | Size | OSM data timestamp (PBF header) | Replication seq |
|---|---|---|---|---|
| Germany | `germany.osm.pbf` (openstreetmap.fr) | 5,945,820,646 B | 2026-11-29T02:21:34Z | 7392966 |
| Austria | `austria.osm.pbf` (openstreetmap.fr) | 975,205,941 B | 2026-11-29T02:11:21Z | 7392956 |
| Switzerland | `switzerland.osm.pbf` (openstreetmap.fr) | 686,570,463 B as downloaded (686,570,451 B after applying diffs) | 2026-11-29T02:33:54Z | 7392978 → **7393008** after the update test |

Geofabrik could not be reached from this build environment: the TLS connection was reset. `download.sh` therefore fell back to the identical ODbL extracts on openstreetmap.fr, and the MD5 was checked against the published `.md5` file.

**Correction applied:** the first imports stored the replication server's *latest* state instead of the extract's own state. The importer now reads the state from the PBF header (`osmium fileinfo`). The three stored values were corrected and logged in `update_history` (`method = metadata-correction`, ids 5–7).

## Import runs

| Job | Country / source | Result | Duration | Route relations | Network segments kept |
|---|---|---|---|---|---|
| 1 | CH OSM | **failed**: `Cannot access 'SAC' before initialization` (code bug, fixed) | 47 s | — | — |
| 2 | CH OSM | done | 139 s | 26,621 | 833,128 |
| 3 | AT OSM | done | 163 s | 12,872 | 694,313 |
| 4 | CH swisstopo swissTLM3D Wanderwege | done | 17 s | — | 409,276 official segments (67,017 km) |
| 5 | DE OSM | done | 991 s | 56,997 | 4,999,498 |
| 6 | GPX import (`ch-nwn.gpx`, round-trip test) | done | 2 s | 315 tracks | — |
| 7 | CH OSM after 30 replication diffs | done | 169 s | 26,621 | 833,128 |

### Trail network filter (per import)

The filter kept `highway=path|footway|track` and any way with `foot=designated`. It dropped `foot=no` unless the way is part of a hiking route. It kept a `highway=track` only if it is a route member, has foot access yes/designated/permissive, or carries `sac_scale`, `trail_visibility`, a name or a ref (“track where appropriate”).

| Country | Ways exported | Kept | Tracks skipped | foot=no skipped |
|---|---|---|---|---|
| DE | 7,792,480 | 4,999,498 | 2,786,198 | 6,784 |
| AT | 1,256,365 | 694,313 | 560,306 | 1,746 |
| CH | 1,098,577 | 833,128 | 264,482 | 967 |

## After geometric country assignment (`assign-countries.sql`)

Extracts include a border buffer, so the extract a feature came from does not prove its country. After all three imports, every network segment was assigned by the official boundary and every route got all the countries it touches. Segments outside DE/AT/CH and duplicates of the same OSM way from two extracts were removed. The last run (after the CH update):

* 17,897 segments re-assigned to another country
* 21,854 segments outside DE/AT/CH deleted
* 796 routes with no geometry in DE/AT/CH deleted

| Country | Hiking routes touching the country | of which continuous | Length of those routes (km) | Network segments | Network length (km) |
|---|---|---|---|---|---|
| DE | 54,320 | 41,585 | 419,786 | 4,922,027 | 666,909 |
| AT | 11,870 | 7,859 | 112,385 | 653,680 | 119,611 |
| CH | 25,451 | 21,590 | 74,356 | 1,202,653 (incl. 409,276 swisstopo) | 181,712 (incl. 67,017 swisstopo) |

Distinct routes in total: **91,267**, of which **372 cross a border** (counted in each country they touch).

## Incremental update test (Switzerland)

```
pipeline/update.sh switzerland 30
switzerland: local seq 7392978, remote seq 7393339
switzerland: applying 30 diffs
… import 169 s …
switzerland: updated 7392978 → 7393008
```

`update_history` id 8 records: method `replication-diff`, from_seq 7392978, to_seq 7393008, 30 diffs, data timestamp 2026-11-29T03:04:39Z.

The 30 minute-diffs (≈ 30 minutes of edits) did not change the number of hiking routes or kept segments in Switzerland; geometry and tags of individual ways may still have changed. The update re-derives the country's tables from the updated extract, so it is **incremental in download** (only diffs are fetched) but **not incremental in the database load**.

Germany and Austria were not update-tested separately. The script is the same for all three countries.

## Spatial indexing

* GiST on `trail_segments.geom`, `hiking_routes.geom`, `countries.boundary` and `country_boundary_parts.geom`
* trigram (`pg_trgm`) indexes on route name and ref for search
* B-tree indexes on `osm_way_id`, `osm_relation_id`, `country` and `network`

These are created in `pipeline/schema.sql` and `boundaries.sh`.

## Import / export formats verified

| Test | Result |
|---|---|
| CH `nwn` export to GeoPackage | 315 features |
| AT `iwn` export to GeoJSON | 210 features |
| GPX export → GPX import | 315 tracks |

All exports carry “© OpenStreetMap contributors, ODbL”. Per-route downloads (GPX/GeoJSON/GPKG) are available through the API `/api/trails-db/routes/:id/export`.
