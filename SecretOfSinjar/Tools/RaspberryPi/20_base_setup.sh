#!/usr/bin/env bash
# STEP 2 — Packages, config file and the project folder layout on the SSD.
# Safe to run again: existing folders and files are never deleted or overwritten.
#
#   sudo ./20_base_setup.sh

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"

require_root

if [[ ! -f "$SINJAR_CONF" ]]; then
    install -D -m 640 "$HERE/sinjar.conf.example" "$SINJAR_CONF"
    log "Installed $SINJAR_CONF — review ADMIN_USER, LAN_SUBNET and GITEA_VERSION, then run this again."
    exit 0
fi
load_config
require_data_mount

if [[ "${SKIP_APT:-0}" != "1" ]]; then
    log "Installing packages ..."
    apt-get update
    DEBIAN_FRONTEND=noninteractive apt-get install -y \
        git git-lfs restic rsync smartmontools ufw sqlite3 unattended-upgrades jq parted
    restic self-update >/dev/null 2>&1 || true
fi

getent group sinjar >/dev/null || groupadd --system sinjar
if id "$ADMIN_USER" >/dev/null 2>&1; then
    usermod -aG sinjar "$ADMIN_USER"
else
    warn "ADMIN_USER '$ADMIN_USER' does not exist; skipped group membership."
fi

# Project layout. Group 'sinjar' can write; setgid keeps the group on new files.
DIRS=(
    "archive/characters/saeed/references"   # official model sheets (never modified)
    "archive/characters/saeed/work"         # in-progress sculpt / rig / animation files
    "archive/characters/saeed/approved"     # approved versions only: v001, v002 ...
    "archive/characters/matou/references"
    "archive/characters/matou/work"
    "archive/characters/matou/approved"
    "archive/environment"
    "archive/audio/music"
    "archive/audio/sfx"
    "archive/audio/voice"
    "archive/video"
    "archive/builds/android"
    "archive/builds/ios"
    "archive/releases"
    "research/sources"                      # historical research: documents, citations
    "research/notes"
    "docs"                                  # design documents, mission specs, reports
    "skills"                                # mirror of .claude/skills (versioned copy)
    "inbox"                                 # drop zone for files waiting to be sorted
    "logs"
)
# (git/ is created and owned by 40_install_gitea.sh; it is never touched here.)
for d in "${DIRS[@]}"; do
    path="$SINJAR_ROOT"
    IFS='/' read -r -a parts <<< "$d"
    for part in "${parts[@]}"; do
        path="$path/$part"
        [[ -d "$path" ]] || mkdir "$path"
        chgrp sinjar "$path"; chmod 2775 "$path"
    done
done
chgrp sinjar "$SINJAR_ROOT"; chmod 2775 "$SINJAR_ROOT"

README="$SINJAR_ROOT/README.txt"
[[ -f "$README" ]] || cat > "$README" <<'EOF'
THE SECRET OF SINJAR — project storage
  git/        Gitea data (do not edit by hand)
  archive/    source assets; approved/ folders hold only approved, versioned files
  research/   historical sources and notes
  docs/       design documents and reports
  skills/     copy of the Claude Code skills
  inbox/      unsorted incoming files
  logs/       backup and health logs
Rules: never delete from approved/ or references/; add a new version instead.
EOF

log "Layout ready under $SINJAR_ROOT"
find "$SINJAR_ROOT" -maxdepth 3 -type d | sort | sed "s|$SINJAR_ROOT|  .|"
