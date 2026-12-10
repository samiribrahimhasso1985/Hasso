#!/usr/bin/env bash
# STEP 4 — Private Git + Git LFS server (Gitea), data stored on the SSD.
# Gitea is a single binary with a web UI, built-in SSH on its own port and a Git LFS server,
# light enough for a Raspberry Pi 5. The download is verified against its published SHA-256.
#
#   1. set GITEA_VERSION in /etc/sinjar/sinjar.conf (latest stable from https://dl.gitea.com/gitea/)
#   2. sudo ./40_install_gitea.sh
#   3. create the admin account (command printed at the end)

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"

require_root
load_config
require_data_mount
require_cmd curl sha256sum git systemctl

[[ "$GITEA_VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] \
    || die "Set GITEA_VERSION (e.g. 1.22.6) in $SINJAR_CONF — check https://dl.gitea.com/gitea/ for the latest stable."

case "$(dpkg --print-architecture)" in
    arm64) ARCH=arm64 ;;
    amd64) ARCH=amd64 ;;
    *) die "Unsupported architecture $(dpkg --print-architecture); use Raspberry Pi OS 64-bit." ;;
esac

GITEA_HOME="$SINJAR_ROOT/git"
BIN=/usr/local/bin/gitea
URL="https://dl.gitea.com/gitea/${GITEA_VERSION}/gitea-${GITEA_VERSION}-linux-${ARCH}"

if [[ -x "$BIN" ]] && "$BIN" --version 2>/dev/null | grep -q " ${GITEA_VERSION} "; then
    log "Gitea $GITEA_VERSION already installed."
else
    tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
    log "Downloading Gitea $GITEA_VERSION ($ARCH) ..."
    curl -fSL --retry 3 -o "$tmp/gitea" "$URL"
    curl -fSL --retry 3 -o "$tmp/gitea.sha256" "$URL.sha256"
    expected=$(awk '{print $1}' "$tmp/gitea.sha256")
    actual=$(sha256sum "$tmp/gitea" | awk '{print $1}')
    [[ -n "$expected" && "$expected" == "$actual" ]] || die "Checksum mismatch — download rejected."
    install -m 755 "$tmp/gitea" "$BIN"
    log "Installed $BIN ($("$BIN" --version | head -1))"
fi

# Service account (no login shell, no password).
id git >/dev/null 2>&1 || adduser --system --shell /bin/bash --group --disabled-password --home "$GITEA_HOME" git
install -d -m 750 -o git -g git "$GITEA_HOME" "$GITEA_HOME"/{custom,data,log,lfs,repositories}
install -d -m 770 -o root -g git /etc/gitea

APP_INI=/etc/gitea/app.ini
if [[ ! -f "$APP_INI" ]]; then
    secret=$("$BIN" generate secret SECRET_KEY)
    token=$("$BIN" generate secret INTERNAL_TOKEN)
    cat > "$APP_INI" <<EOF
APP_NAME = The Secret of Sinjar — Project Storage
RUN_USER = git
RUN_MODE = prod
WORK_PATH = $GITEA_HOME

[server]
PROTOCOL         = http
DOMAIN           = ${PI_HOSTNAME}.local
HTTP_PORT        = $GITEA_HTTP_PORT
ROOT_URL         = http://${PI_HOSTNAME}.local:${GITEA_HTTP_PORT}/
START_SSH_SERVER = true
SSH_PORT         = $GITEA_SSH_PORT
SSH_LISTEN_PORT  = $GITEA_SSH_PORT
LFS_START_SERVER = true
OFFLINE_MODE     = true

[database]
DB_TYPE = sqlite3
PATH    = $GITEA_HOME/data/gitea.db

[repository]
ROOT = $GITEA_HOME/repositories
DEFAULT_PRIVATE = private

[lfs]
PATH = $GITEA_HOME/lfs

[security]
INSTALL_LOCK   = true
SECRET_KEY     = $secret
INTERNAL_TOKEN = $token

[service]
DISABLE_REGISTRATION       = true
REQUIRE_SIGNIN_VIEW        = true
DEFAULT_KEEP_EMAIL_PRIVATE = true

[log]
ROOT_PATH = $GITEA_HOME/log
LEVEL     = Info
EOF
    chown root:git "$APP_INI"; chmod 640 "$APP_INI"
    log "Wrote $APP_INI (registration disabled, sign-in required, private repos by default)."
else
    log "$APP_INI exists — kept unchanged."
fi

install -m 644 "$HERE/systemd/gitea.service" /etc/systemd/system/gitea.service
sed -i "s|@GITEA_HOME@|$GITEA_HOME|g; s|@SINJAR_ROOT@|$SINJAR_ROOT|g" /etc/systemd/system/gitea.service
systemctl daemon-reload
systemctl enable --now gitea
sleep 3
systemctl is-active --quiet gitea || die "Gitea failed to start: journalctl -u gitea -n 50"

log "Gitea is running: http://${PI_HOSTNAME}.local:${GITEA_HTTP_PORT}/"
cat <<EOF

Next (one time) — create your admin account:
  sudo -u git $BIN --config $APP_INI admin user create --admin --username hasso --email you@example.com --random-password
  (the generated password is printed once; change it after first login)

Then in the web UI: add your SSH public key (Settings ▸ SSH Keys) and create the private
repository "secret-of-sinjar". Clone URL:
  ssh://git@${PI_HOSTNAME}.local:${GITEA_SSH_PORT}/hasso/secret-of-sinjar.git
EOF
