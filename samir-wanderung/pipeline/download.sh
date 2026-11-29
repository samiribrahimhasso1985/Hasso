#!/usr/bin/env bash
# Downloads one country extract independently (resume + retry), verifies MD5 and records the source
# and replication state for incremental updates.
# Sources (tried in order): Geofabrik, OpenStreetMap France. Same OSM data (ODbL).
# Usage: pipeline/download.sh <country> [data_dir]    country = switzerland | austria | germany
set -uo pipefail
C="$1"; D="${2:-${TRAIL_DATA:-/home/user/trail-data}/raw}"; mkdir -p "$D"; cd "$D"
SOURCES=("geofabrik|https://download.geofabrik.de/europe/$C-latest.osm.pbf|https://download.geofabrik.de/europe/$C-updates"
         "osmfr|https://download.openstreetmap.fr/extracts/europe/$C.osm.pbf|https://download.openstreetmap.fr/replication/europe/$C/minute")
for s in "${SOURCES[@]}"; do
  IFS='|' read -r NAME URL REPL <<<"$s"
  if ! curl -sS -f -m 60 -o "$C.md5.new" "$URL.md5" 2>/dev/null; then echo "$C: source $NAME unreachable, trying next"; continue; fi
  if [ -f "$C.osm.pbf" ] && [ -f "$C.md5" ] && [ "$(cut -d' ' -f1 "$C.md5")" = "$(cut -d' ' -f1 "$C.md5.new")" ]; then echo "$C: unchanged at $NAME (same md5), skip"; rm -f "$C.md5.new"; exit 0; fi
  for i in $(seq 1 80); do
    curl -sS -f -L -C - --retry 3 --retry-delay 5 -o "$C.osm.pbf.part" "$URL" 2>/dev/null && break
    echo "$C: interrupted at $(stat -c %s "$C.osm.pbf.part" 2>/dev/null || echo 0) bytes (attempt $i), resuming"; sleep 3
  done
  if [ "$(md5sum "$C.osm.pbf.part" | cut -d' ' -f1)" != "$(cut -d' ' -f1 "$C.md5.new")" ]; then echo "$C: MD5 MISMATCH from $NAME"; rm -f "$C.osm.pbf.part"; continue; fi
  mv "$C.osm.pbf.part" "$C.osm.pbf"; mv "$C.md5.new" "$C.md5"
  printf 'source=%s\nurl=%s\nreplication=%s\ndownloaded=%s\nbytes=%s\nmd5=%s\n' "$NAME" "$URL" "$REPL" "$(date -u +%FT%TZ)" "$(stat -c %s "$C.osm.pbf")" "$(cut -d' ' -f1 "$C.md5")" > "$C.source.txt"
  echo "$C: OK from $NAME, $(stat -c %s "$C.osm.pbf") bytes, MD5 verified"; exit 0
done
echo "$C: FAILED from all sources"; exit 1
