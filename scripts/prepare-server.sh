#!/usr/bin/env bash
# Prepara un servidor Ubuntu nou per a Budget AI. Guia: DESPLIEGUE.md.
#
#   sudo scripts/prepare-server.sh
#
# Es pot executar més d'una vegada: només torna a deixar-ho tot com toca.
#
#   - SSH només amb clau: ni contrasenyes ni entrar com a root.
#   - Tallafoc: només SSH, HTTP i HTTPS.
#   - fail2ban: bloqueja qui prova d'entrar per SSH una vegada i una altra.
#   - Actualitzacions de seguretat soles.
#   - Docker, del repositori oficial, i restic per a les còpies.
#
# Abans de tancar SSH comprova que hi ha un usuari que pot entrar amb clau i
# fer sudo: si no n'hi ha cap, s'atura sense tocar res. Si no, el servidor es
# quedaria sense ningú que hi pogués entrar.

set -euo pipefail

fail() {
    echo "ERROR: $1" >&2
    exit 1
}

[ "$(id -u)" -eq 0 ] || fail "cal executar-lo amb sudo."
# shellcheck disable=SC1091
. /etc/os-release
[ "${ID:-}" = "ubuntu" ] || fail "està fet per a Ubuntu i això és ${PRETTY_NAME:-un altre sistema}."

# ---- Algú ha de poder tornar a entrar ----
admin_user=""
for candidate in $(getent group sudo | cut -d: -f4 | tr ',' ' '); do
    home_dir="$(getent passwd "$candidate" | cut -d: -f6)"
    if [ "$candidate" != "root" ] && grep -qsE '^[^#]*(ssh-|ecdsa-|sk-)' "$home_dir/.ssh/authorized_keys"; then
        admin_user="$candidate"
        break
    fi
done
[ -n "$admin_user" ] || fail "cap usuari del grup sudo té una clau a ~/.ssh/authorized_keys.
Crea'l primer (DESPLIEGUE.md, «Preparar el servidor») i comprova que hi pots entrar."
echo "→ Es podrà entrar com a $admin_user, amb clau."

export DEBIAN_FRONTEND=noninteractive
echo "→ Paquets"
apt-get update -q
apt-get install -y -q ufw fail2ban unattended-upgrades restic curl ca-certificates git

# ---- SSH ----
echo "→ SSH només amb clau"
# 00-: sshd fa cas del primer valor que troba, i les imatges de molts proveïdors
# porten un 50-cloud-init.conf que permet les contrasenyes.
cat > /etc/ssh/sshd_config.d/00-budget-ai.conf << 'CONFIG'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
MaxAuthTries 3
CONFIG
mkdir -p /run/sshd
sshd -t || { rm -f /etc/ssh/sshd_config.d/00-budget-ai.conf; fail "la configuració de SSH no és vàlida; s'ha desfet."; }
systemctl reload ssh 2> /dev/null || systemctl restart ssh

# ---- Tallafoc ----
echo "→ Tallafoc"
ssh_ports="$(sshd -T | awk '$1 == "port" { print $2 }')"
ufw default deny incoming
ufw default allow outgoing
for ssh_port in $ssh_ports; do ufw allow "$ssh_port/tcp" comment SSH; done
ufw allow 80/tcp comment HTTP
ufw allow 443/tcp comment HTTPS
ufw allow 443/udp comment HTTP/3
ufw --force enable

# ---- fail2ban ----
echo "→ fail2ban"
cat > /etc/fail2ban/jail.d/budget-ai.conf << CONFIG
[sshd]
enabled = true
backend = systemd
port = $(echo "$ssh_ports" | paste -sd, -)
maxretry = 5
findtime = 10m
bantime = 1h
bantime.increment = true
CONFIG
systemctl enable fail2ban
systemctl restart fail2ban

# ---- Actualitzacions de seguretat ----
echo "→ Actualitzacions de seguretat automàtiques"
cat > /etc/apt/apt.conf.d/20auto-upgrades << 'CONFIG'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
CONFIG
# Algunes (el nucli) no valen fins que es reinicia: de matinada, i només si cal.
cat > /etc/apt/apt.conf.d/52-budget-ai << 'CONFIG'
Unattended-Upgrade::Automatic-Reboot "true";
Unattended-Upgrade::Automatic-Reboot-Time "04:30";
CONFIG
systemctl enable --now unattended-upgrades

# ---- Docker ----
if command -v docker > /dev/null; then
    echo "→ Docker ja hi és: $(docker --version)"
else
    echo "→ Docker, del repositori oficial"
    install -m 0755 -d /etc/apt/keyrings
    curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
    chmod a+r /etc/apt/keyrings/docker.asc
    echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu ${VERSION_CODENAME} stable" \
        > /etc/apt/sources.list.d/docker.list
    apt-get update -q
    apt-get install -y -q docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
usermod -aG docker "$admin_user"

echo
echo "Fet. NO tanquis aquesta sessió encara: obre un altre terminal i comprova que"
echo "hi pots entrar amb  ssh $admin_user@<servidor>"
echo "Torna a entrar perquè $admin_user pugui fer servir docker."
