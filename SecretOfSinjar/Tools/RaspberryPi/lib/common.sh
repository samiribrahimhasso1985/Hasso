#!/usr/bin/env bash
# Shared helpers for THE SECRET OF SINJAR storage scripts (Raspberry Pi 5).
# Sourced by every script; never executed directly.

set -o errexit -o nounset -o pipefail

SINJAR_CONF="${SINJAR_CONF:-/etc/sinjar/sinjar.conf}"

log()  { printf '[%s] %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*"; }
warn() { printf '[%s] WARNING: %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >&2; }
die()  { printf '[%s] ERROR: %s\n' "$(date '+%Y-%m-%d %H:%M:%S')" "$*" >&2; exit 1; }

require_root() {
    [[ ${EUID} -eq 0 ]] || die "Run as root: sudo $0"
}

require_cmd() {
    local c
    for c in "$@"; do
        command -v "$c" >/dev/null 2>&1 || die "Missing command '$c'. Run 20_base_setup.sh first (or: sudo apt install $c)."
    done
}

# Defaults, overridden by the config file. Variables are used by the sourcing scripts.
# shellcheck disable=SC2034
load_config() {
    SINJAR_ROOT="/srv/sinjar"
    DATA_LABEL="SINJAR_DATA"
    BACKUP_LABEL="SINJAR_BACKUP"
    BACKUP_MOUNT="/mnt/sinjar-backup"
    REQUIRE_MOUNTS=1
    ADMIN_USER="${SUDO_USER:-pi}"
    LAN_SUBNET="192.168.1.0/24"
    PI_HOSTNAME="sinjar-pi"
    GITEA_VERSION=""
    GITEA_HTTP_PORT=3000
    GITEA_SSH_PORT=2222
    RESTIC_REPOSITORY=""
    RESTIC_PASSWORD_FILE="/etc/sinjar/restic-password"
    KEEP_DAILY=14
    KEEP_WEEKLY=8
    KEEP_MONTHLY=12
    CHECK_SUBSET="5%"
    MIN_FREE_PERCENT=15
    BACKUP_MAX_AGE_HOURS=30
    if [[ -f "$SINJAR_CONF" ]]; then
        # shellcheck source=/dev/null
        source "$SINJAR_CONF"
    fi
    RESTIC_REPOSITORY="${RESTIC_REPOSITORY:-$BACKUP_MOUNT/restic}"
    export RESTIC_REPOSITORY RESTIC_PASSWORD_FILE
}

# True when PATH is a mount point of a filesystem carrying LABEL.
is_labeled_mount() {
    local path="$1" label="$2"
    findmnt --noheadings --output LABEL --target "$path" 2>/dev/null | grep -qx "$label" \
        && mountpoint -q "$path"
}

# Refuse to write project data onto the SD card / system disk by mistake.
require_data_mount() {
    if [[ "${REQUIRE_MOUNTS}" == "1" ]] && ! is_labeled_mount "$SINJAR_ROOT" "$DATA_LABEL"; then
        die "$SINJAR_ROOT is not the mounted SSD (label $DATA_LABEL). Prepare the SSD first (10_prepare_ssd.sh)."
    fi
}

require_backup_mount() {
    if [[ "${REQUIRE_MOUNTS}" == "1" ]] && ! is_labeled_mount "$BACKUP_MOUNT" "$BACKUP_LABEL"; then
        die "$BACKUP_MOUNT is not the mounted backup disk (label $BACKUP_LABEL)."
    fi
}

# Whole-disk device(s) that hold / and /boot (never to be touched).
system_disks() {
    local mp src
    for mp in / /boot /boot/firmware; do
        src=$(findmnt --noheadings --output SOURCE --target "$mp" 2>/dev/null || true)
        [[ -n "$src" && -b "$src" ]] || continue
        lsblk --noheadings --paths --nodeps --output PKNAME "$src" 2>/dev/null | grep . || echo "$src"
    done | sort -u
}
