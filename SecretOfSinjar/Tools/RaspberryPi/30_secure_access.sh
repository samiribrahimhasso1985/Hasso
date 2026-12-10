#!/usr/bin/env bash
# STEP 3 — Lock down access: SSH keys only, no root login, firewall open to the home LAN only.
# Run it from a computer on the same network (not over the internet).
#
# Lock-out protection: refuses to disable passwords until ADMIN_USER has an SSH key installed,
# and validates the sshd config before reloading.
#
#   sudo ./30_secure_access.sh

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
source "$HERE/lib/common.sh"

require_root
load_config
require_cmd ufw sshd

home=$(getent passwd "$ADMIN_USER" | cut -d: -f6)
[[ -n "$home" ]] || die "User $ADMIN_USER not found."
keys="$home/.ssh/authorized_keys"
if [[ ! -s "$keys" ]] || ! grep -qE '^(ssh-ed25519|ssh-rsa|ecdsa-sha2|sk-)' "$keys"; then
    die "No SSH key for $ADMIN_USER yet. On your development computer run:
    ssh-keygen -t ed25519
    ssh-copy-id $ADMIN_USER@$PI_HOSTNAME.local
then test 'ssh $ADMIN_USER@$PI_HOSTNAME.local' works WITHOUT a password, and run this script again."
fi

conf=/etc/ssh/sshd_config.d/50-sinjar.conf
cat > "$conf" <<EOF
# Managed by THE SECRET OF SINJAR 30_secure_access.sh
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
PubkeyAuthentication yes
AllowUsers $ADMIN_USER
MaxAuthTries 4
X11Forwarding no
EOF
if ! sshd -t; then
    rm -f "$conf"
    die "sshd rejected the new config; it was removed and nothing changed."
fi
systemctl reload ssh 2>/dev/null || systemctl reload sshd
log "SSH: keys only, root login disabled, only $ADMIN_USER allowed."

ufw default deny incoming
ufw default allow outgoing
ufw allow from "$LAN_SUBNET" to any port 22 proto tcp comment 'SSH (LAN only)'
ufw allow from "$LAN_SUBNET" to any port "$GITEA_HTTP_PORT" proto tcp comment 'Gitea web (LAN only)'
ufw allow from "$LAN_SUBNET" to any port "$GITEA_SSH_PORT" proto tcp comment 'Gitea git+ssh (LAN only)'
ufw --force enable
ufw status verbose

# Automatic security updates.
dpkg-reconfigure -f noninteractive unattended-upgrades >/dev/null 2>&1 || true

log "Access secured. Do NOT forward these ports on your router."
log "Keep your current SSH session open and test a NEW login before closing it."
