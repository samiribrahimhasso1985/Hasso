#!/usr/bin/env bash
# GeoJSON / GPX / GeoPackage import & export for the trail database (GDAL ogr2ogr).
#   export: pipeline/io.sh export <DE|AT|CH> <geojson|gpkg|gpx> <out_file> [network]
#           exports hiking route relations of a country (full MultiLineString geometry, WGS84, attribution field).
#   import: pipeline/io.sh import <file.gpx|file.geojson|file.gpkg> "<source/licence note>"
#           imports user-provided tracks into imported_tracks (never shown as official/OSM routes).
#           The licence note is mandatory: only import data you are allowed to reuse (e.g. GPX-Tracks terms).
set -euo pipefail
export PGPASSWORD="${PGPASSWORD:-ssbn_dev}"
PGC="PG:host=${PGHOST:-localhost} user=${PGUSER:-ssbn} dbname=${PGDATABASE:-ssbn_trails} password=$PGPASSWORD"
PG="psql -h ${PGHOST:-localhost} -U ${PGUSER:-ssbn} -d ${PGDATABASE:-ssbn_trails} -v ON_ERROR_STOP=1 -q -At"
case "${1:-}" in
  export)
    CC="$2"; FMT="$3"; OUT="$4"; NET="${5:-}"
    [[ "$CC" =~ ^(DE|AT|CH)$ ]] || { echo "country must be DE|AT|CH"; exit 2; }
    WHERE="'$CC' = ANY(countries) AND geom IS NOT NULL"; [ -n "$NET" ] && WHERE="$WHERE AND network = '$NET'"
    SQL="SELECT osm_relation_id, name, ref, network, array_to_string(countries, ',') AS countries, round(length_m) AS length_m, is_continuous, parts, gap_count, missing_ways, max_sac_scale, osm_timestamp::text AS osm_timestamp, '© OpenStreetMap contributors, ODbL 1.0' AS attribution, geom FROM hiking_routes WHERE $WHERE"
    case "$FMT" in
      geojson) ogr2ogr -f GeoJSON "$OUT" "$PGC" -sql "$SQL" -lco RFC7946=YES ;;
      gpkg)    ogr2ogr -f GPKG "$OUT" "$PGC" -sql "$SQL" -nln hiking_routes_$CC -nlt MULTILINESTRING ;;
      gpx)     ogr2ogr -f GPX "$OUT" "$PGC" -sql "SELECT coalesce(name, ref, 'OSM relation ' || osm_relation_id) AS name, 'OSM relation ' || osm_relation_id || ' — © OpenStreetMap contributors, ODbL' AS src, geom FROM hiking_routes WHERE $WHERE" -nlt MULTILINESTRING -dsco GPX_USE_EXTENSIONS=YES ;;
      *) echo "format geojson|gpkg|gpx"; exit 2 ;;
    esac
    echo "exported $(ogrinfo -q -so "$OUT" 2>/dev/null | grep -c . || true) layer(s) to $OUT" ;;
  import)
    IN="$2"; NOTE="${3:?a source/licence note is required}"
    JOB=$($PG -c "INSERT INTO import_jobs (kind, status) VALUES ('${IN##*.}' , 'running') RETURNING id" 2>/dev/null || $PG -c "INSERT INTO import_jobs (kind) VALUES ('geojson') RETURNING id")
    LAYER=""; [[ "$IN" == *.gpx ]] && LAYER="tracks"
    ogr2ogr -f PostgreSQL "$PGC" "$IN" $LAYER -nln s_import -overwrite -t_srs EPSG:4326 -nlt PROMOTE_TO_MULTI -dim XY -lco GEOMETRY_NAME=geom
    NAMECOL=$($PG -c "SELECT column_name FROM information_schema.columns WHERE table_name = 's_import' AND column_name IN ('name', 'title') LIMIT 1")
    $PG -c "INSERT INTO imported_tracks (job_id, name, source_note, geom, length_m)
            SELECT $JOB, ${NAMECOL:-NULL}, $(printf "'%s'" "${NOTE//\'/\'\'}"), ST_Multi(ST_CollectionExtract(ST_MakeValid(geom), 2))::geometry(MultiLineString,4326), ST_Length(geom::geography)
            FROM s_import WHERE geom IS NOT NULL AND NOT ST_IsEmpty(ST_CollectionExtract(ST_MakeValid(geom), 2));
            UPDATE import_jobs SET status = 'done', finished_at = now(), stats = jsonb_build_object('file', $(printf "'%s'" "$(basename "$IN")"), 'tracks', (SELECT count(*) FROM imported_tracks WHERE job_id = $JOB)) WHERE id = $JOB;
            DROP TABLE s_import;
            SELECT 'imported ' || count(*) || ' track(s)' FROM imported_tracks WHERE job_id = $JOB;" ;;
  *) sed -n '2,8p' "$0"; exit 2 ;;
esac
