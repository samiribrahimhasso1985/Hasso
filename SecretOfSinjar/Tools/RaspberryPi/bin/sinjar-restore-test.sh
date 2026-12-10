#!/usr/bin/env bash
# Restore drill: restores the latest backup into a temporary folder and compares it with
# the live project files. Proves the backups can actually be restored. Changes nothing
# in the project. Differences can be legitimate (files changed since the last backup).
#
#   sudo sinjar-restore-test.sh [subfolder]     # e.g. docs  or  archive/characters

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -f "$HERE/sinjar-common.sh" ]]; then
    # shellcheck source=lib/common.sh
    source "$HERE/sinjar-common.sh"
else
    # shellcheck source=lib/common.sh
    source "$HERE/../lib/common.sh"
fi

load_config
require_cmd restic diff
require_backup_mount

SUB="${1:-}"
SRC="$SINJAR_ROOT${SUB:+/$SUB}"
TARGET=$(mktemp -d "${TMPDIR:-/tmp}/sinjar-restore.XXXXXX")
trap 'rm -rf "$TARGET"' EXIT

log "Restoring latest snapshot of $SRC into $TARGET ..."
restic restore latest --tag sinjar --target "$TARGET" --include "$SRC"

RESTORED="$TARGET$SRC"
[[ -d "$RESTORED" ]] || die "Nothing restored for $SRC — is it inside the backup?"

count=$(find "$RESTORED" -type f | wc -l)
log "Restored $count files ($(du -sh "$RESTORED" | cut -f1))."

if diff -rq --exclude=logs --exclude=.backup-staging --exclude='gitea.db*' "$SRC" "$RESTORED"; then
    log "RESTORE TEST PASSED: restored files are identical to the live project."
else
    warn "Differences listed above (expected only for files changed since the last backup)."
    exit 1
fi
