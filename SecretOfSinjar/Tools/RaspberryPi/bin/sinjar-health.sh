#!/usr/bin/env bash
# Health report for the storage server. Prints OK / WARN / FAIL lines.
# Exit code: 0 all OK, 1 warnings, 2 failures.  (Read-only: changes nothing.)
#
#   sudo sinjar-health.sh

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -f "$HERE/sinjar-common.sh" ]]; then
    # shellcheck source=lib/common.sh
    source "$HERE/sinjar-common.sh"
else
    # shellcheck source=lib/common.sh
    source "$HERE/../lib/common.sh"
fi
set +o errexit
load_config

worst=0
ok()   { echo "OK    $*"; }
wrn()  { echo "WARN  $*"; (( worst < 1 )) && worst=1; }
fail() { echo "FAIL  $*"; worst=2; }

check_disk() {
    local path="$1" label="$2" name="$3" used
    if [[ "$REQUIRE_MOUNTS" == "1" ]] && ! is_labeled_mount "$path" "$label"; then
        fail "$name not mounted at $path (label $label)"; return
    fi
    used=$(df --output=pcent "$path" | tail -1 | tr -dc '0-9')
    if (( 100 - used < MIN_FREE_PERCENT )); then
        wrn "$name ${used}% full (keep ≥ ${MIN_FREE_PERCENT}% free)"
    else
        ok "$name ${used}% used ($(df -h --output=avail "$path" | tail -1 | tr -d ' ') free)"
    fi
}

check_disk "$SINJAR_ROOT" "$DATA_LABEL" "Project SSD"
check_disk "$BACKUP_MOUNT" "$BACKUP_LABEL" "Backup disk"

# The backup disk needs room for the data plus older versions.
if [[ -d "$SINJAR_ROOT" && -d "$BACKUP_MOUNT" ]]; then
    data_used=$(df --output=used "$SINJAR_ROOT" | tail -1 | tr -dc '0-9')
    backup_size=$(df --output=size "$BACKUP_MOUNT" | tail -1 | tr -dc '0-9')
    (( backup_size >= data_used * 3 / 2 )) || wrn "Backup disk is small compared with project data (want ≥ 1.5×)"
fi

# Last backup age.
STATUS="$SINJAR_ROOT/logs/last-backup.json"
if [[ -f "$STATUS" ]]; then
    result=$(sed -n 's/.*"result":"\([^"]*\)".*/\1/p' "$STATUS")
    finished=$(sed -n 's/.*"finished":"\([^"]*\)".*/\1/p' "$STATUS")
    age_h=$(( ( $(date -u +%s) - $(date -u -d "$finished" +%s 2>/dev/null || echo 0) ) / 3600 ))
    if [[ "$result" != "ok" ]]; then
        fail "Last backup FAILED at $finished (step: $(sed -n 's/.*"step":"\([^"]*\)".*/\1/p' "$STATUS"))"
    elif (( age_h > BACKUP_MAX_AGE_HOURS )); then
        fail "Last successful backup is ${age_h}h old (limit ${BACKUP_MAX_AGE_HOURS}h)"
    else
        ok "Last backup OK, ${age_h}h ago"
    fi
else
    wrn "No backup has run yet"
fi

# Services.
if command -v systemctl >/dev/null 2>&1 && [[ -d /run/systemd/system ]]; then
    for unit in gitea.service sinjar-backup.timer; do
        if systemctl list-unit-files "$unit" >/dev/null 2>&1 && systemctl cat "$unit" >/dev/null 2>&1; then
            if systemctl is-active --quiet "$unit"; then ok "$unit active"; else fail "$unit not active"; fi
        else
            wrn "$unit not installed"
        fi
    done
fi

# Disk SMART status.
if command -v smartctl >/dev/null 2>&1 && [[ $EUID -eq 0 ]]; then
    for path in "$SINJAR_ROOT" "$BACKUP_MOUNT"; do
        src=$(findmnt --noheadings --output SOURCE --target "$path" 2>/dev/null) || continue
        disk=$(lsblk --noheadings --paths --nodeps --output PKNAME "$src" 2>/dev/null)
        [[ -n "$disk" ]] || continue
        if smartctl -H "$disk" 2>/dev/null | grep -qE 'PASSED|OK'; then ok "SMART $disk healthy"
        else wrn "SMART $disk: no PASSED status (USB bridge may hide it: smartctl -d sat -H $disk)"; fi
    done
fi

# Raspberry Pi power and temperature.
if command -v vcgencmd >/dev/null 2>&1; then
    thr=$(vcgencmd get_throttled | cut -d= -f2)
    if [[ "$thr" == "0x0" ]]; then ok "Power/thermal OK"; else wrn "Throttling flags $thr (check 27W power supply and cooling)"; fi
    temp=$(vcgencmd measure_temp | tr -dc '0-9.')
    if (( ${temp%.*} < 75 )); then ok "CPU ${temp}°C"; else wrn "CPU ${temp}°C (hot)"; fi
fi

exit "$worst"
