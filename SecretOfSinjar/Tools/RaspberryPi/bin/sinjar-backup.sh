#!/usr/bin/env bash
# Nightly backup of the project SSD to the separate backup disk (restic: deduplicated,
# encrypted, versioned), followed by retention cleanup and an integrity check that
# re-reads part of the stored data. Writes logs/last-backup.json for the health check.
#
#   sudo sinjar-backup.sh            # run now (also started by sinjar-backup.timer)
#   sudo sinjar-backup.sh --no-check # skip the verification read (faster)

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# Installed copy lives in /usr/local/sbin with lib next to it; repo copy uses ../lib.
if [[ -f "$HERE/sinjar-common.sh" ]]; then
    # shellcheck source=lib/common.sh
    source "$HERE/sinjar-common.sh"
else
    # shellcheck source=lib/common.sh
    source "$HERE/../lib/common.sh"
fi

DO_CHECK=1
[[ "${1:-}" == "--no-check" ]] && DO_CHECK=0

load_config
require_cmd restic flock
require_data_mount
require_backup_mount
[[ -r "$RESTIC_PASSWORD_FILE" ]] || die "Password file $RESTIC_PASSWORD_FILE missing or unreadable."

LOG_DIR="$SINJAR_ROOT/logs"
mkdir -p "$LOG_DIR"
STATUS="$LOG_DIR/last-backup.json"
LOG="$LOG_DIR/backup-$(date +%Y%m).log"
exec > >(tee -a "$LOG") 2>&1

exec 9>"$LOG_DIR/.backup.lock"
flock -n 9 || die "Another backup is already running."

started=$(date -u +%Y-%m-%dT%H:%M:%SZ)
write_status() {
    printf '{"started":"%s","finished":"%s","result":"%s","step":"%s"}\n' \
        "$started" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" "$2" > "$STATUS"
}
step="start"
on_exit() {
    local rc=$?
    [[ $rc -ne 0 ]] && write_status "failed" "$step"
    exit "$rc"
}
trap on_exit EXIT

log "=== Backup started → $RESTIC_REPOSITORY"

# Consistent copy of the Gitea database (live SQLite files must not be copied directly).
STAGING="$SINJAR_ROOT/.backup-staging"
mkdir -p "$STAGING"
DB="$SINJAR_ROOT/git/data/gitea.db"
if [[ -f "$DB" ]]; then
    step="database-snapshot"
    require_cmd sqlite3
    rm -f "$STAGING/gitea.db"
    sqlite3 "$DB" ".backup '$STAGING/gitea.db'"
    log "Database snapshot: $(du -h "$STAGING/gitea.db" | cut -f1)"
fi

step="backup"
restic backup "$SINJAR_ROOT" \
    --tag sinjar --tag nightly \
    --exclude "$DB" --exclude "$DB-wal" --exclude "$DB-shm" \
    --exclude "$LOG_DIR/.backup.lock" \
    --exclude-caches

step="retention"
restic forget --tag sinjar --prune \
    --keep-daily "$KEEP_DAILY" --keep-weekly "$KEEP_WEEKLY" --keep-monthly "$KEEP_MONTHLY"

if [[ $DO_CHECK -eq 1 ]]; then
    step="verify"
    restic check --read-data-subset="$CHECK_SUBSET"
fi

write_status "ok" "done"
log "=== Backup finished OK"
restic snapshots --tag sinjar --latest 1 --compact || true
