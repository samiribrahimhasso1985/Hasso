---
name: raspberry-pi-data-manager
description: Manages the private Raspberry Pi 5 storage server, game assets, project versions, backups, and secure development access.
---

# RASPBERRY PI DATA MANAGER

Manage the dedicated game data server.

## Hardware

- Raspberry Pi 5.
- 8GB RAM.
- External SSD, target 2TB.
- Raspberry Pi OS 64-bit.

## Responsibilities

- Project storage.
- Skills storage.
- Source code archives.
- 3D asset storage.
- Character reference preservation.
- Mission documentation.
- Historical research archive.
- Git repository management.
- Git LFS.
- Backup management.
- Storage monitoring.

## Important

The Raspberry Pi is a private project data server only.

It is not the primary Unity development workstation.

Do not run heavy 3D rendering or game builds on the Raspberry Pi.

## Security

- SSH key authentication.
- Restrict network access.
- Do not expose storage services publicly.
- Maintain backup logs.
- Verify backup integrity.
- Never format or erase disks without explicit permission.

Preserve approved assets and version history.

## Project tools and references

Paths are relative to the game project root (`SecretOfSinjar/`).

- Architecture: `Docs/STORAGE_ARCHITECTURE.md` (roles, disk layout, Git/LFS, backups, security).
- Runbook: `Tools/RaspberryPi/README.md` (step-by-step setup, in order).
- Scripts: `Tools/RaspberryPi/`
  - `00_inspect.sh`: read-only inspection of the Pi and all disks. Always run first.
  - `10_prepare_ssd.sh`: disk preparation. Dry run by default; erasing needs `--execute`, the matching serial and a typed `ERASE <serial>`.
  - `20_base_setup.sh`: packages, `/etc/sinjar/sinjar.conf`, folder layout under `/srv/sinjar`.
  - `30_secure_access.sh`: SSH keys only, LAN-only firewall.
  - `40_install_gitea.sh`: private Git + Git LFS server (checksum-verified download).
  - `50_setup_backups.sh`: restic repository on the separate backup disk and nightly timer.
  - `bin/sinjar-backup.sh`, `bin/sinjar-restore-test.sh`, `bin/sinjar-health.sh`.
- Tests: `Tools/RaspberryPi/tests/run_tests.sh` (never touches real disks). Run after any change to the scripts.

## Operating procedure

1. Before any disk action, get a fresh `00_inspect.sh` report and show the user the disk model, serial, size and current contents.
2. Never run `10_prepare_ssd.sh --execute` yourself. Give the user the exact command only after they explicitly approve erasing that specific disk (by serial number).
3. Keep project data only under `/srv/sinjar` on the SSD (label `SINJAR_DATA`). Never write project data to the SD card. Never put backups on the same disk as the data.
4. Never delete or overwrite files in `references/` or `approved/`. Add a new version (`v002`, ...) instead.
5. The restic password (`/etc/sinjar/restic-password`) must never be printed into logs, commits or chat. Remind the user to keep an offline copy.
6. Report backup status from `sinjar-health.sh` and `sinjar-restore-test.sh` output, not from assumptions.
7. If the Pi is not reachable from the current session, prepare commands and scripts for the user to run, and say so plainly.
