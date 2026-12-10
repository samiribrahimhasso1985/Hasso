#!/usr/bin/env bash
# STEP 5 — Backups to the SEPARATE backup disk + nightly timer + health tools.
#
#   sudo ./50_setup_backups.sh
#
# Creates the encryption password (once) in /etc/sinjar/restic-password.
# ⚠ Copy that password to a password manager / paper: without it the backups CANNOT be restored.

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"

require_root
load_config
require_cmd restic systemctl
require_data_mount
require_backup_mount

if [[ ! -s "$RESTIC_PASSWORD_FILE" ]]; then
    install -d -m 700 "$(dirname "$RESTIC_PASSWORD_FILE")"
    ( umask 077; head -c 32 /dev/urandom | base64 | tr -d '\n=' > "$RESTIC_PASSWORD_FILE" )
    log "Created $RESTIC_PASSWORD_FILE — SAVE A COPY OF IT NOW (sudo cat $RESTIC_PASSWORD_FILE)."
fi
chmod 600 "$RESTIC_PASSWORD_FILE"

if restic cat config >/dev/null 2>&1; then
    log "Backup repository already initialised at $RESTIC_REPOSITORY"
else
    install -d -m 700 "$RESTIC_REPOSITORY"
    restic init
    log "Initialised encrypted backup repository at $RESTIC_REPOSITORY"
fi

install -m 755 "$HERE/lib/common.sh" /usr/local/sbin/sinjar-common.sh
install -m 755 "$HERE/bin/sinjar-backup.sh" /usr/local/sbin/sinjar-backup.sh
install -m 755 "$HERE/bin/sinjar-health.sh" /usr/local/sbin/sinjar-health.sh
for unit in sinjar-backup.service sinjar-backup.timer; do
    install -m 644 "$HERE/systemd/$unit" "/etc/systemd/system/$unit"
    sed -i "s|@SINJAR_ROOT@|$SINJAR_ROOT|g; s|@BACKUP_MOUNT@|$BACKUP_MOUNT|g" "/etc/systemd/system/$unit"
done
systemctl daemon-reload
systemctl enable --now sinjar-backup.timer

log "Nightly backup scheduled: $(systemctl list-timers sinjar-backup.timer --no-pager | sed -n 2p)"
log "Run the first backup now:   sudo sinjar-backup.sh"
log "Check health any time:      sudo sinjar-health.sh"
