#!/usr/bin/env bash
# Imports the official OSM national boundary (admin_level=2, ISO3166-1 code) of a country from its extract.
# Usage: pipeline/boundaries.sh <switzerland|austria|germany>
set -euo pipefail
C="$1"; case "$C" in switzerland) CC=CH;; austria) CC=AT;; germany) CC=DE;; *) echo "unknown $C"; exit 2;; esac
DATA="${TRAIL_DATA:-/home/user/trail-data}"; W="$DATA/work/$C"; mkdir -p "$W"
export PGPASSWORD="${PGPASSWORD:-ssbn_dev}"; PG="psql -h ${PGHOST:-localhost} -U ${PGUSER:-ssbn} -d ${PGDATABASE:-ssbn_trails} -v ON_ERROR_STOP=1 -q"
osmium tags-filter "$DATA/raw/$C.osm.pbf" "r/ISO3166-1=$CC" -o "$W/boundary.osm.pbf" --overwrite
osmium export "$W/boundary.osm.pbf" -f geojsonseq --geometry-types=polygon,multipolygon -x print_record_separator=false -o "$W/boundary.geojsonseq" --overwrite
python3 - "$W/boundary.geojsonseq" "$CC" > "$W/boundary.sql" <<'PY'
import json, sys
path, cc = sys.argv[1], sys.argv[2]
feats = [json.loads(l) for l in open(path) if l.strip()]
feats = [f for f in feats if f['properties'].get('admin_level') == '2' and f['properties'].get('ISO3166-1') == cc]
if not feats: sys.exit(f'no admin_level=2 boundary for {cc}')
g = json.dumps(feats[0]['geometry']).replace("'", "''")
print(f"UPDATE countries SET boundary = ST_Multi(ST_MakeValid(ST_GeomFromGeoJSON('{g}'))) WHERE code = '{cc}';")
PY
$PG -c "ALTER TABLE countries ADD COLUMN IF NOT EXISTS boundary geometry(MultiPolygon, 4326)" -f "$W/boundary.sql" \
    -c "CREATE TABLE IF NOT EXISTS country_boundary_parts (code char(2), geom geometry(Polygon, 4326)); CREATE INDEX IF NOT EXISTS cbp_geom ON country_boundary_parts USING gist (geom);
        DELETE FROM country_boundary_parts WHERE code = '$CC';
        INSERT INTO country_boundary_parts SELECT '$CC', ST_Subdivide((ST_Dump(boundary)).geom, 256) FROM countries WHERE code = '$CC';"
$PG -At -c "SELECT code, round(ST_Area(boundary::geography)/1e6) || ' km²', (SELECT count(*) FROM country_boundary_parts p WHERE p.code = c.code) || ' parts' FROM countries c WHERE code = '$CC'"
