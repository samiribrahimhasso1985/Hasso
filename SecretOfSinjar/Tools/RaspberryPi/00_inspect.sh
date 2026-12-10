#!/usr/bin/env bash
# STEP 0 — READ-ONLY inspection of the Raspberry Pi and every attached disk.
# Changes nothing. Existing partitions are mounted READ-ONLY (ext4 without journal replay)
# in a temporary folder only to list their top-level contents, then unmounted.
#
#   sudo ./00_inspect.sh              # full report (lists disk contents)
#   sudo ./00_inspect.sh --no-mount   # never mount anything
#
# Output: inspect-report-YYYYmmdd-HHMMSS.txt in the current folder (send it to Claude).

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"

NO_MOUNT=0
[[ "${1:-}" == "--no-mount" ]] && NO_MOUNT=1

REPORT="inspect-report-$(date +%Y%m%d-%H%M%S).txt"
exec > >(tee "$REPORT") 2>&1

section() { printf '\n===== %s =====\n' "$*"; }

section "SYSTEM"
[[ -r /proc/device-tree/model ]] && { tr -d '\0' < /proc/device-tree/model; echo; }
grep -E '^(PRETTY_NAME|VERSION_CODENAME)=' /etc/os-release 2>/dev/null || true
echo "Kernel: $(uname -r)   Arch: $(uname -m)   dpkg: $(dpkg --print-architecture 2>/dev/null || echo n/a)"
echo "RAM: $(free -h | awk '/^Mem:/{print $2}')   Hostname: $(hostname)   Uptime: $(uptime -p 2>/dev/null || true)"
if command -v vcgencmd >/dev/null 2>&1; then
    echo "Temperature: $(vcgencmd measure_temp 2>/dev/null)"
    echo "Throttled:   $(vcgencmd get_throttled 2>/dev/null)   (0x0 = power and temperature OK)"
fi

section "NETWORK"
for nic in /sys/class/net/*; do
    n=$(basename "$nic"); [[ "$n" == lo ]] && continue
    speed=$(cat "$nic/speed" 2>/dev/null || echo "?")
    echo "$n  state=$(cat "$nic/operstate" 2>/dev/null)  speed=${speed}Mb/s  $(ip -4 -brief addr show "$n" 2>/dev/null | awk '{print $3}')"
done

section "SYSTEM DISK (never modified by these scripts)"
system_disks || true

section "BLOCK DEVICES"
lsblk --paths --output NAME,SIZE,TYPE,FSTYPE,LABEL,UUID,MOUNTPOINTS,MODEL,SERIAL,TRAN 2>/dev/null \
    || lsblk --paths --output NAME,SIZE,TYPE,FSTYPE,LABEL,UUID,MOUNTPOINT,MODEL,SERIAL,TRAN

section "SMART HEALTH"
if command -v smartctl >/dev/null 2>&1 && [[ $EUID -eq 0 ]]; then
    while read -r disk; do
        echo "--- $disk"
        smartctl -H -i "$disk" 2>/dev/null | grep -E 'Model|Serial|Capacity|overall-health|SMART Health|Power_On' || echo "(no SMART data)"
    done < <(lsblk --noheadings --paths --nodeps --output NAME,TYPE | awk '$2=="disk"{print $1}')
else
    echo "(smartctl not installed or not root — skipped)"
fi

section "PARTITION CONTENTS (top level, read-only)"
if [[ $NO_MOUNT -eq 1 || $EUID -ne 0 ]]; then
    echo "(skipped: --no-mount or not root)"
else
    tmp=$(mktemp -d)
    trap 'umount "$tmp" 2>/dev/null || true; rmdir "$tmp" 2>/dev/null || true' EXIT
    while read -r line; do
        [[ $line =~ NAME=\"([^\"]*)\"\ FSTYPE=\"([^\"]*)\"\ MOUNTPOINT=\"([^\"]*)\"\ TYPE=\"([^\"]*)\" ]] || continue
        part=${BASH_REMATCH[1]}; fstype=${BASH_REMATCH[2]}; mnt=${BASH_REMATCH[3]}; type=${BASH_REMATCH[4]}
        [[ "$type" == part || "$type" == disk ]] || continue
        [[ -z "$fstype" || "$fstype" == swap ]] && continue
        echo "--- $part ($fstype)"
        target="$mnt"
        if [[ -z "$target" ]]; then
            opts="ro"; [[ "$fstype" == ext4 ]] && opts="ro,noload"
            if ! mount -o "$opts" "$part" "$tmp" 2>/dev/null; then echo "(could not mount read-only)"; continue; fi
            target="$tmp"
        fi
        df -h "$target" | tail -1 | awk '{print "used " $3 " of " $2 " (" $5 ")"}'
        find "$target" -mindepth 1 -maxdepth 1 -printf '  %M %10s  %f\n' 2>/dev/null | head -40
        count=$(find "$target" -mindepth 1 -maxdepth 1 2>/dev/null | wc -l)
        (( count > 40 )) && echo "  ... ($count entries in total)"
        [[ "$target" == "$tmp" ]] && umount "$tmp"
    done < <(lsblk --noheadings --paths --pairs --output NAME,FSTYPE,MOUNTPOINT,TYPE)
fi

section "SINJAR STATUS"
load_config
echo "Config: $SINJAR_CONF $( [[ -f $SINJAR_CONF ]] && echo found || echo 'not installed yet')"
for p in "$SINJAR_ROOT:$DATA_LABEL" "$BACKUP_MOUNT:$BACKUP_LABEL"; do
    path=${p%%:*}; label=${p##*:}
    if is_labeled_mount "$path" "$label"; then echo "$path: mounted ($label)"; else echo "$path: NOT mounted"; fi
done

echo
echo "Report saved to: $REPORT"
