#!/usr/bin/env bash
# STEP 1 — Prepare a disk for the project.  ⚠ DESTRUCTIVE ONLY WITH --execute ⚠
#
# Default is a DRY RUN: it shows the disk, its current contents and the exact commands,
# and changes nothing. Erasing requires ALL of:
#   1. --execute
#   2. --serial matching the disk's real serial number (from 00_inspect.sh)
#   3. an interactive terminal where you type:  ERASE <serial>
# It always refuses the disk that holds the operating system, and any mounted disk.
#
#   sudo ./10_prepare_ssd.sh --role data   --device /dev/nvme0n1 --serial S6XXXXXXXX            # dry run
#   sudo ./10_prepare_ssd.sh --role data   --device /dev/nvme0n1 --serial S6XXXXXXXX --execute
#   sudo ./10_prepare_ssd.sh --role backup --device /dev/sda     --serial WD-XXXXXXXX --execute
#
# Result: one GPT partition, ext4, label SINJAR_DATA (mounted at /srv/sinjar) or
# SINJAR_BACKUP (mounted at /mnt/sinjar-backup), added to /etc/fstab by UUID with "nofail".

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"

ROLE="" DEVICE="" SERIAL="" EXECUTE=0
while [[ $# -gt 0 ]]; do
    case "$1" in
        --role) ROLE="${2:-}"; shift 2 ;;
        --device) DEVICE="${2:-}"; shift 2 ;;
        --serial) SERIAL="${2:-}"; shift 2 ;;
        --execute) EXECUTE=1; shift ;;
        -h|--help) sed -n '2,18p' "$0"; exit 0 ;;
        *) die "Unknown argument: $1" ;;
    esac
done

require_root
load_config
require_cmd lsblk findmnt blkid

case "$ROLE" in
    data)   LABEL="$DATA_LABEL";   MOUNTPOINT="$SINJAR_ROOT" ;;
    backup) LABEL="$BACKUP_LABEL"; MOUNTPOINT="$BACKUP_MOUNT" ;;
    *) die "--role must be 'data' or 'backup'" ;;
esac
[[ -n "$DEVICE" ]] || die "--device is required (see 00_inspect.sh report)"
[[ -n "$SERIAL" ]] || die "--serial is required (see 00_inspect.sh report)"
[[ -b "$DEVICE" ]] || die "$DEVICE is not a block device"

DEVICE=$(readlink -f "$DEVICE")
[[ "$(lsblk --noheadings --nodeps --output TYPE "$DEVICE")" == "disk" ]] \
    || die "$DEVICE is not a whole disk (give /dev/sda or /dev/nvme0n1, not a partition)"

# Never the system disk.
while read -r sys; do
    [[ -n "$sys" && "$(readlink -f "$sys")" == "$DEVICE" ]] \
        && die "REFUSED: $DEVICE holds the operating system."
done < <(system_disks)

# Never a mounted disk.
mounted=$(lsblk --noheadings --paths --list --output MOUNTPOINT "$DEVICE" | grep -v '^$' || true)
[[ -z "$mounted" ]] || die "REFUSED: $DEVICE has mounted filesystems: $mounted  (unmount first)."

real_serial=$(lsblk --noheadings --nodeps --output SERIAL "$DEVICE" | tr -d ' ')
[[ -n "$real_serial" ]] || die "Cannot read the serial number of $DEVICE; refusing."
[[ "$real_serial" == "$SERIAL" ]] || die "REFUSED: serial mismatch (disk reports '$real_serial', you gave '$SERIAL')."

# Labels must be unique: never create a second SINJAR_DATA.
other=$(blkid -L "$LABEL" 2>/dev/null || true)
if [[ -n "$other" && "$(lsblk --noheadings --paths --output PKNAME "$other" 2>/dev/null)" != "$DEVICE" ]]; then
    die "REFUSED: another disk ($other) already has label $LABEL."
fi

log "Disk:   $DEVICE"
lsblk --paths --output NAME,SIZE,TYPE,FSTYPE,LABEL,MODEL,SERIAL,TRAN "$DEVICE"
log "Role:   $ROLE  →  label $LABEL, mount point $MOUNTPOINT"

log "Current contents (read-only check):"
tmp=$(mktemp -d)
trap 'umount "$tmp" 2>/dev/null || true; rmdir "$tmp" 2>/dev/null || true' EXIT
has_data=0
while read -r part; do
    fstype=$(lsblk --noheadings --output FSTYPE "$part" | head -1)
    [[ -n "$fstype" ]] || continue
    has_data=1
    opts="ro"; [[ "$fstype" == ext4 ]] && opts="ro,noload"
    if mount -o "$opts" "$part" "$tmp" 2>/dev/null; then
        echo "  $part ($fstype): $(find "$tmp" -mindepth 1 | wc -l) files/folders, $(du -sh "$tmp" 2>/dev/null | cut -f1) used"
        find "$tmp" -mindepth 1 -maxdepth 1 -printf '      %f\n' | head -20
        umount "$tmp"
    else
        echo "  $part ($fstype): could not mount to inspect — treat as containing data"
    fi
done < <(lsblk --noheadings --paths --list --output NAME "$DEVICE")
[[ $has_data -eq 0 ]] && echo "  (no filesystems found — disk appears empty)"

cat <<EOF

Planned commands:
  wipefs --all $DEVICE
  parted --script $DEVICE mklabel gpt mkpart $LABEL ext4 0% 100%
  mkfs.ext4 -L $LABEL -m 1 <new partition>
  /etc/fstab += UUID=<new uuid> $MOUNTPOINT ext4 defaults,noatime,nofail,x-systemd.device-timeout=10s 0 2
  mount $MOUNTPOINT
EOF

if [[ $EXECUTE -ne 1 ]]; then
    log "DRY RUN — nothing was changed. Add --execute to erase and prepare this disk."
    exit 0
fi

[[ -t 0 ]] || die "REFUSED: --execute needs an interactive terminal for the confirmation."
require_cmd wipefs parted mkfs.ext4 partprobe
echo
echo "⚠  ALL DATA ON $DEVICE (serial $real_serial) WILL BE PERMANENTLY ERASED."
read -r -p "Type exactly 'ERASE $real_serial' to continue: " answer
[[ "$answer" == "ERASE $real_serial" ]] || die "Confirmation did not match. Nothing was changed."

log "Erasing and partitioning $DEVICE ..."
wipefs --all "$DEVICE"
parted --script "$DEVICE" mklabel gpt mkpart "$LABEL" ext4 0% 100%
partprobe "$DEVICE"; udevadm settle 2>/dev/null || sleep 2

PART=$(lsblk --noheadings --paths --list --output NAME,TYPE "$DEVICE" | awk '$2=="part"{print $1; exit}')
[[ -b "$PART" ]] || die "New partition not found on $DEVICE"
mkfs.ext4 -F -L "$LABEL" -m 1 "$PART"
UUID=$(blkid -s UUID -o value "$PART")
[[ -n "$UUID" ]] || die "Could not read UUID of $PART"

mkdir -p "$MOUNTPOINT"
cp -a /etc/fstab "/etc/fstab.bak-$(date +%Y%m%d-%H%M%S)"
sed -i "\|[[:space:]]${MOUNTPOINT}[[:space:]]|d" /etc/fstab
echo "UUID=$UUID $MOUNTPOINT ext4 defaults,noatime,nofail,x-systemd.device-timeout=10s 0 2" >> /etc/fstab
systemctl daemon-reload 2>/dev/null || true
mount "$MOUNTPOINT"

is_labeled_mount "$MOUNTPOINT" "$LABEL" || die "Mount verification failed for $MOUNTPOINT"
log "Done: $PART (UUID $UUID) mounted at $MOUNTPOINT"
df -h "$MOUNTPOINT"
