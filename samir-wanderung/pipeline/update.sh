#!/usr/bin/env bash
# Incremental update of one country: downloads only the OSM replication diffs (osmChange) published since the
# sequence number of the local extract, applies them with `osmium apply-changes`, then re-derives the trail tables
# from the updated extract (pipeline/import-osm.mjs) and records the step in update_history.
# Usage: pipeline/update.sh <switzerland|austria|germany> [max_diffs]
set -euo pipefail
C="$1"; MAX="${2:-2000}"
DATA="${TRAIL_DATA:-/home/user/trail-data}"; RAW="$DATA/raw"; DIFFS="$DATA/diffs/$C"; mkdir -p "$DIFFS"
REPL=$(grep '^replication=' "$RAW/$C.source.txt" | cut -d= -f2-)
LOCAL_SEQ=$(osmium fileinfo -g header.option.osmosis_replication_sequence_number "$RAW/$C.osm.pbf")
REMOTE=$(curl -sS -f "$REPL/state.txt"); REMOTE_SEQ=$(echo "$REMOTE" | grep '^sequenceNumber=' | cut -d= -f2)
echo "$C: local seq $LOCAL_SEQ, remote seq $REMOTE_SEQ ($REPL)"
if [ "$REMOTE_SEQ" -le "$LOCAL_SEQ" ]; then echo "$C: up to date"; exit 0; fi
END=$(( REMOTE_SEQ < LOCAL_SEQ + MAX ? REMOTE_SEQ : LOCAL_SEQ + MAX ))
FILES=()
for ((s = LOCAL_SEQ + 1; s <= END; s++)); do
  P=$(printf '%09d' "$s"); PATH_PART="${P:0:3}/${P:3:3}/${P:6:3}"
  F="$DIFFS/$s.osc.gz"
  [ -s "$F" ] || curl -sS -f --retry 3 -o "$F" "$REPL/$PATH_PART.osc.gz"
  FILES+=("$F")
done
echo "$C: applying ${#FILES[@]} diffs"
P=$(printf '%09d' "$END"); NEWSTATE=$(curl -sS -f "$REPL/${P:0:3}/${P:3:3}/${P:6:3}.state.txt")
NEWTS=$(echo "$NEWSTATE" | grep '^timestamp=' | cut -d= -f2 | sed 's/\\//g')
# Write the new replication state into the PBF header so the next run continues from here.
osmium apply-changes "$RAW/$C.osm.pbf" "${FILES[@]}" -o "$RAW/$C.updated.osm.pbf" --overwrite \
  --output-header="osmosis_replication_sequence_number=$END" --output-header="osmosis_replication_timestamp=$NEWTS" --output-header="osmosis_replication_base_url=$REPL" --output-header="timestamp=$NEWTS"
mv "$RAW/$C.updated.osm.pbf" "$RAW/$C.osm.pbf"
# md5 of the official extract no longer applies after local updates
sed -i "s/^md5=.*/md5=locally-updated-to-seq-$END/" "$RAW/$C.source.txt"
node "$(dirname "$0")/import-osm.mjs" "$C"
export PGPASSWORD="${PGPASSWORD:-ssbn_dev}"
psql -h "${PGHOST:-localhost}" -U "${PGUSER:-ssbn}" -d "${PGDATABASE:-ssbn_trails}" -q -c \
  "UPDATE update_history SET method = 'replication-diff', from_seq = $LOCAL_SEQ, summary = summary || jsonb_build_object('diffs', ${#FILES[@]}) WHERE id = (SELECT max(id) FROM update_history WHERE country = (SELECT code FROM countries WHERE extract_name = '$C'))"
rm -f "${FILES[@]}"
echo "$C: updated $LOCAL_SEQ → $END"
