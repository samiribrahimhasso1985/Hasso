#!/usr/bin/env bash
# Automated tests for the Raspberry Pi storage scripts. Safe to run on any Linux machine:
#  - never erases or partitions anything (10_prepare_ssd.sh is only tested on refusal paths
#    and dry runs, never with --execute)
#  - backup/restore/health/layout run inside a temporary folder with REQUIRE_MOUNTS=0
#
#   sudo ./tests/run_tests.sh        (root needed for group creation in the layout test)

# Style notes silenced on purpose: "A && pass || fail" is safe here because pass() always succeeds.
# shellcheck disable=SC2015,SC2016,SC2031,SC2012
set -o nounset -o pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PASS=0 FAIL=0
pass() { echo "  PASS  $*"; PASS=$((PASS + 1)); }
fail() { echo "  FAIL  $*"; FAIL=$((FAIL + 1)); }
expect_fail() { # description, expected message fragment, command...
    local desc="$1" frag="$2"; shift 2
    local out; out=$("$@" 2>&1); local rc=$?
    if [[ $rc -ne 0 && "$out" == *"$frag"* ]]; then pass "$desc"; else fail "$desc (rc=$rc) :: $out"; fi
}

WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
export SINJAR_CONF="$WORK/sinjar.conf"
cat > "$SINJAR_CONF" <<EOF
SINJAR_ROOT="$WORK/srv"
BACKUP_MOUNT="$WORK/backup"
REQUIRE_MOUNTS=0
ADMIN_USER="nonexistent-test-user"
RESTIC_PASSWORD_FILE="$WORK/restic-password"
CHECK_SUBSET="100%"
EOF
mkdir -p "$WORK/srv" "$WORK/backup"

echo "== Static analysis"
if command -v shellcheck >/dev/null; then
    if (cd "$HERE" && shellcheck -x ./*.sh bin/*.sh lib/common.sh); then pass "shellcheck clean"; else fail "shellcheck"; fi
else
    echo "  SKIP  shellcheck not installed"
fi
for f in "$HERE"/*.sh "$HERE"/bin/*.sh; do bash -n "$f" || fail "syntax $f"; done; pass "bash syntax"

echo "== 10_prepare_ssd.sh safety guards (no disk is modified)"
P="$HERE/10_prepare_ssd.sh"
expect_fail "requires --role"            "--role must be"          "$P" --device /dev/null --serial X
expect_fail "requires --device"          "--device is required"    "$P" --role data --serial X
expect_fail "requires --serial"          "--serial is required"    "$P" --role data --device /dev/null
expect_fail "rejects non-block device"   "not a block device"      "$P" --role data --device /nonexistent --serial X
sysdisk=$(source "$HERE/lib/common.sh"; system_disks | head -1)
if [[ -n "$sysdisk" && -b "$sysdisk" ]]; then
    expect_fail "refuses the system disk ($sysdisk), even with --execute" "holds the operating system" \
        "$P" --role data --device "$sysdisk" --serial ANY --execute
else
    echo "  SKIP  system disk not a block device in this environment"
fi
part=$(lsblk -lnpo NAME,TYPE | awk '$2=="part"{print $1; exit}')
if [[ -n "$part" ]]; then
    expect_fail "refuses a partition ($part)" "not a whole disk" "$P" --role data --device "$part" --serial X
fi
if [[ -b /dev/zram0 ]]; then
    expect_fail "refuses a disk without readable serial" "serial" "$P" --role backup --device /dev/zram0 --serial X --execute
fi
out=$(echo "ERASE X" | "$P" --role data --device /dev/null --serial X --execute 2>&1) || true
[[ "$out" == *"not a block device"* ]] && pass "piped confirmation never reaches erase step" || fail "piped confirmation :: $out"
grep -q 'ERASE \$real_serial' "$P" && grep -q '\-t 0' "$P" \
    && pass "erase requires interactive terminal + typed serial" || fail "confirmation guard missing"

echo "== 20_base_setup.sh layout (temporary folder)"
SKIP_APT=1 "$HERE/20_base_setup.sh" >/dev/null 2>"$WORK/err" && pass "layout created" || fail "layout :: $(cat "$WORK/err")"
for d in archive/characters/saeed/references archive/characters/matou/approved research/sources skills inbox logs; do
    [[ -d "$WORK/srv/$d" ]] || fail "missing $d"
done
pass "expected folders exist"
[[ $(stat -c %a "$WORK/srv/archive") == 2775 ]] && pass "folders are group-writable with setgid" || fail "permissions $(stat -c %a "$WORK/srv/archive")"
echo "user edit" >> "$WORK/srv/README.txt"; touch "$WORK/srv/inbox/keep.me"
SKIP_APT=1 "$HERE/20_base_setup.sh" >/dev/null 2>&1
grep -q "user edit" "$WORK/srv/README.txt" && [[ -f "$WORK/srv/inbox/keep.me" ]] && [[ $(stat -c %a "$WORK/srv/archive/characters") == 2775 ]] \
    && pass "re-run keeps existing files" || fail "re-run overwrote files"
cfg_out=$(SINJAR_CONF="$WORK/new/sinjar.conf" SKIP_APT=1 "$HERE/20_base_setup.sh" 2>&1)
[[ -f "$WORK/new/sinjar.conf" && "$cfg_out" == *"review"* ]] && pass "first run installs config and stops for review" || fail "config install :: $cfg_out"

echo "== Mount guards"
cat > "$WORK/guard.conf" <<EOF
SINJAR_ROOT="$WORK/srv"
BACKUP_MOUNT="$WORK/backup"
REQUIRE_MOUNTS=1
EOF
expect_fail "setup refuses when SSD is not mounted" "not the mounted SSD" env SINJAR_CONF="$WORK/guard.conf" SKIP_APT=1 "$HERE/20_base_setup.sh"
expect_fail "backup refuses when SSD is not mounted" "not the mounted SSD" env SINJAR_CONF="$WORK/guard.conf" "$HERE/bin/sinjar-backup.sh"

echo "== Backup → verify → restore round trip"
B="$HERE/bin/sinjar-backup.sh"
expect_fail "backup refuses without password file" "Password file" "$B"
head -c 24 /dev/urandom | base64 > "$WORK/restic-password"; chmod 600 "$WORK/restic-password"
export RESTIC_REPOSITORY="$WORK/backup/restic" RESTIC_PASSWORD_FILE="$WORK/restic-password"
restic init >/dev/null && pass "encrypted repository initialised"
mkdir -p "$WORK/srv/docs" "$WORK/srv/git/data"
echo "Chapter 1 — Life in Sinjar" > "$WORK/srv/docs/story.md"
printf 'سعيد\nمطّو\n' > "$WORK/srv/archive/characters/saeed/references/names-ar.txt"
head -c 3000000 /dev/urandom > "$WORK/srv/archive/characters/matou/work/sculpt.blend"
if command -v sqlite3 >/dev/null; then
    sqlite3 "$WORK/srv/git/data/gitea.db" "create table t(x); insert into t values('lfs-ok');"
fi
if "$B" >"$WORK/b1.log" 2>&1; then pass "backup #1 succeeded (with 100% data verification)"; else fail "backup #1 :: $(tail -5 "$WORK/b1.log")"; fi
grep -q '"result":"ok"' "$WORK/srv/logs/last-backup.json" && pass "status file records success" || fail "status file"
echo "edited" >> "$WORK/srv/docs/story.md"
"$B" --no-check >/dev/null 2>&1 && pass "backup #2 (incremental) succeeded" || fail "backup #2"
[[ $(restic snapshots --json | jq length) -eq 2 ]] && pass "two versions kept" || fail "snapshot count"

R="$HERE/bin/sinjar-restore-test.sh"
if "$R" >"$WORK/r.log" 2>&1; then pass "restore test: latest backup identical to live files"; else fail "restore test :: $(tail -5 "$WORK/r.log")"; fi
restic restore latest --target "$WORK/restored" >/dev/null 2>&1
if command -v sqlite3 >/dev/null; then
    [[ "$(sqlite3 "$WORK/restored$WORK/srv/.backup-staging/gitea.db" 'select x from t')" == "lfs-ok" ]] \
        && pass "database snapshot restorable" || fail "database snapshot"
    [[ ! -e "$WORK/restored$WORK/srv/git/data/gitea.db" ]] && pass "live database file excluded (snapshot used instead)" || fail "live db was copied"
fi
cmp -s "$WORK/restored$WORK/srv/archive/characters/saeed/references/names-ar.txt" "$WORK/srv/archive/characters/saeed/references/names-ar.txt" \
    && pass "Arabic file names/content restored byte-identical" || fail "arabic restore"
echo "local change" >> "$WORK/srv/docs/story.md"
"$R" docs >/dev/null 2>&1; [[ $? -eq 1 ]] && pass "restore test reports a changed file" || fail "restore test missed a difference"

echo "== Corruption detection"
while read -r pack; do
    printf 'CORRUPT' | dd of="$pack" bs=1 seek=100 conv=notrunc 2>/dev/null
done < <(find "$WORK/backup/restic/data" -type f)
if "$B" >"$WORK/b3.log" 2>&1; then fail "corrupted repository was not detected"; else pass "backup run fails when stored data is corrupted"; fi
grep -q '"result":"failed"' "$WORK/srv/logs/last-backup.json" && pass "failure recorded in status file" || fail "failure not recorded"

echo "== Health check"
H="$HERE/bin/sinjar-health.sh"
"$H" > "$WORK/h1.log" 2>&1; rc=$?
[[ $rc -eq 2 ]] && grep -q "FAIL  Last backup FAILED" "$WORK/h1.log" && pass "health reports the failed backup (exit 2)" || fail "health on failure rc=$rc :: $(cat "$WORK/h1.log")"
printf '{"started":"x","finished":"%s","result":"ok","step":"done"}\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$WORK/srv/logs/last-backup.json"
"$H" > "$WORK/h2.log" 2>&1
grep -q "OK    Last backup OK, 0h ago" "$WORK/h2.log" && pass "health reports a fresh backup" || fail "health fresh :: $(cat "$WORK/h2.log")"
printf '{"started":"x","finished":"%s","result":"ok","step":"done"}\n' "$(date -u -d '-3 days' +%Y-%m-%dT%H:%M:%SZ)" > "$WORK/srv/logs/last-backup.json"
"$H" > "$WORK/h3.log" 2>&1; rc=$?
[[ $rc -eq 2 ]] && grep -q "72h old" "$WORK/h3.log" && pass "health flags a stale backup" || fail "health stale rc=$rc :: $(cat "$WORK/h3.log")"

echo "== 00_inspect.sh (read-only, --no-mount)"
( cd "$WORK" && "$HERE/00_inspect.sh" --no-mount >/dev/null 2>&1 )
rep=$(ls "$WORK"/inspect-report-*.txt 2>/dev/null | head -1)
[[ -n "$rep" ]] && grep -q "BLOCK DEVICES" "$rep" && grep -q "SYSTEM DISK" "$rep" && pass "inspection report produced" || fail "inspection report"

echo
echo "Result: $PASS passed, $FAIL failed"
[[ $FAIL -eq 0 ]]
