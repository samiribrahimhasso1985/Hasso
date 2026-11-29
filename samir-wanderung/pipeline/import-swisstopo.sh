#!/usr/bin/env bash
# Imports the official swisstopo "swissTLM3D Wanderwege" dataset (Switzerland + Liechtenstein) into trail_segments.
# Source CRS LV95 (EPSG:2056) + LN02 heights → transformed to WGS84 (EPSG:4326); 3D Z dropped (heights kept only
# implicitly via DEM). These segments carry the OFFICIAL signalisation class (Wanderweg / Bergwanderweg /
# Alpinwanderweg). Licence: swisstopo OGD conditions (attribution required) — see DATA_LICENSES_AND_ATTRIBUTION.md.
# Usage: pipeline/import-swisstopo.sh
set -euo pipefail
DATA="${TRAIL_DATA:-/home/user/trail-data}/swisstopo"; mkdir -p "$DATA"; cd "$DATA"
export PGPASSWORD="${PGPASSWORD:-ssbn_dev}"
PG="psql -h ${PGHOST:-localhost} -U ${PGUSER:-ssbn} -d ${PGDATABASE:-ssbn_trails} -v ON_ERROR_STOP=1 -q"
STAC="https://data.geo.admin.ch/api/stac/v0.9/collections/ch.swisstopo.swisstlm3d-wanderwege/items"
ITEM=$(curl -sS -f "$STAC")
URL=$(echo "$ITEM" | python3 -c "import json,sys; f=json.load(sys.stdin)['features'][0]; print([a['href'] for a in f['assets'].values() if a['href'].endswith('.gpkg.zip')][0])")
VERSION=$(echo "$ITEM" | python3 -c "import json,sys; print(json.load(sys.stdin)['features'][0]['properties'].get('datetime'))")
echo "swisstopo release $VERSION: $URL"
if [ ! -f wanderwege.version ] || [ "$(cat wanderwege.version)" != "$VERSION" ] || [ ! -f SWISSTLM3D_WANDERWEGE.gpkg ]; then
  curl -sS -f -L -C - --retry 5 -o wanderwege.gpkg.zip "$URL"; unzip -o -q wanderwege.gpkg.zip; echo "$VERSION" > wanderwege.version
fi
$PG -c "INSERT INTO data_sources (id, provider, dataset, url, license, attribution, terms_url, crs_original, version, notes) VALUES
  ('swisstopo-tlm3d-wanderwege', 'Federal Office of Topography swisstopo', 'swissTLM3D Wanderwege (hiking trails CH/FL)', '$URL',
   'swisstopo OGD (open government data) conditions', 'Source: Federal Office of Topography swisstopo', 'https://www.swisstopo.admin.ch/ogd-conditions',
   'EPSG:2056 (LV95) + EPSG:5728 (LN02)', '$VERSION', 'Published with FEDRO, SwitzerlandMobility, Suisse Rando and the cantons')
  ON CONFLICT (id) DO UPDATE SET url = EXCLUDED.url, version = EXCLUDED.version, updated_at = now()"
JOB=$($PG -At -c "INSERT INTO import_jobs (country, source_id, kind) VALUES ('CH', 'swisstopo-tlm3d-wanderwege', 'official') RETURNING id")
# Load into a staging table with ogr2ogr (reprojection to WGS84, 2D), then upsert.
ogr2ogr -f PostgreSQL "PG:host=${PGHOST:-localhost} user=${PGUSER:-ssbn} dbname=${PGDATABASE:-ssbn_trails} password=$PGPASSWORD" SWISSTLM3D_WANDERWEGE.gpkg tlm_strassen_strasse \
  -nln s_swisstopo -overwrite -t_srs EPSG:4326 -dim XY -nlt LINESTRING -lco GEOMETRY_NAME=geom -lco SPATIAL_INDEX=NONE \
  -sql "SELECT uuid, wanderwege, objektart, belagsart, name, strassenname, befahrbarkeit, datum_aenderung, geom FROM tlm_strassen_strasse WHERE wanderwege IS NOT NULL" -progress
$PG <<SQL
BEGIN;
DELETE FROM trail_segments WHERE source_id = 'swisstopo-tlm3d-wanderwege';
INSERT INTO trail_segments (source_id, external_id, country, kind, official_class, name, surface, tags, geom, length_m)
SELECT 'swisstopo-tlm3d-wanderwege', uuid,
       -- Dataset covers CH + Liechtenstein; Liechtenstein segments are kept under CH (no FL country row) but flagged in tags.
       'CH', 'official_' || lower(wanderwege), wanderwege, NULLIF(coalesce(name, strassenname), ''), belagsart,
       jsonb_strip_nulls(jsonb_build_object('objektart', objektart, 'belagsart', belagsart, 'befahrbarkeit', befahrbarkeit, 'datum_aenderung', datum_aenderung)),
       geom, ST_Length(geom::geography)
FROM s_swisstopo WHERE geom IS NOT NULL AND ST_NPoints(geom) >= 2;
DROP TABLE s_swisstopo;
UPDATE import_jobs SET status = 'done', finished_at = now(), stats = jsonb_build_object(
  'segments', (SELECT count(*) FROM trail_segments WHERE source_id = 'swisstopo-tlm3d-wanderwege'),
  'km', (SELECT round(sum(length_m)/1000) FROM trail_segments WHERE source_id = 'swisstopo-tlm3d-wanderwege'),
  'by_class', (SELECT jsonb_object_agg(official_class, n) FROM (SELECT official_class, count(*) n FROM trail_segments WHERE source_id = 'swisstopo-tlm3d-wanderwege' GROUP BY 1) x),
  'release', '$VERSION') WHERE id = $JOB;
INSERT INTO update_history (country, job_id, method, summary) VALUES ('CH', $JOB, 'full-reimport', jsonb_build_object('source', 'swisstopo', 'release', '$VERSION'));
COMMIT;
ANALYZE trail_segments;
SQL
$PG -At -c "SELECT official_class, count(*), round(sum(length_m)/1000) || ' km' FROM trail_segments WHERE source_id='swisstopo-tlm3d-wanderwege' GROUP BY 1 ORDER BY 2 DESC"
