#!/usr/bin/env bash
# ==============================================================================
# LibreSave Self-Hosted Backend — Flawless One-Command Installer
# Run on Ubuntu / Debian / Linux VPS directly or via your server AI agent:
#   sudo bash install_libresave_server.sh --domain save.yourdomain.com
#   (or without --domain to expose directly on port 8787)
# ==============================================================================
set -euo pipefail

DOMAIN=""
PORT="8787"
BIND_HOST=""
INSTALL_DIR="/opt/libresave"
DATA_DIR="/var/lib/libresave"
SERVICE_USER="libresave"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --domain)
      DOMAIN="${2:-}"
      shift 2
      ;;
    --port)
      PORT="${2:-8787}"
      shift 2
      ;;
    --host)
      BIND_HOST="${2:-}"
      shift 2
      ;;
    -h|--help)
      echo "Usage: sudo bash install_libresave_server.sh [--domain save.yourdomain.com] [--port 8787]"
      exit 0
      ;;
    *)
      echo "Unknown option: $1"
      exit 1
      ;;
  esac
done

if [[ "${EUID}" -ne 0 ]]; then
  echo "ERROR: Please run as root (e.g., sudo bash $0 ...)"
  exit 1
fi

if [[ -z "${BIND_HOST}" ]]; then
  if [[ -n "${DOMAIN}" ]]; then
    BIND_HOST="127.0.0.1"
  else
    BIND_HOST="0.0.0.0"
  fi
fi

echo "[1/6] Checking Python 3 and systemd..."
command -v python3 >/dev/null 2>&1 || { apt-get update -y && apt-get install -y python3; }
command -v curl >/dev/null 2>&1 || { apt-get update -y && apt-get install -y curl; }
command -v systemctl >/dev/null 2>&1 || { echo "ERROR: systemd is required."; exit 1; }

echo "[2/6] Creating dedicated system user and directories..."
id -u "${SERVICE_USER}" >/dev/null 2>&1 || useradd --system --no-create-home --shell /usr/sbin/nologin "${SERVICE_USER}"
mkdir -p "${INSTALL_DIR}" "${DATA_DIR}"

if [[ ! -f "${SCRIPT_DIR}/libresave_server.py" ]]; then
  echo "ERROR: libresave_server.py not found in ${SCRIPT_DIR}."
  exit 1
fi

install -m 755 "${SCRIPT_DIR}/libresave_server.py" "${INSTALL_DIR}/libresave_server.py"
chown -R "${SERVICE_USER}:${SERVICE_USER}" "${INSTALL_DIR}" "${DATA_DIR}"
chmod 750 "${DATA_DIR}"

echo "[3/6] Installing hardened systemd service (libresave.service)..."
cat > /etc/systemd/system/libresave.service <<EOF
[Unit]
Description=LibreSave 16-Digit Backup Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=${SERVICE_USER}
Group=${SERVICE_USER}
Environment=LIBRESAVE_HOST=${BIND_HOST}
Environment=LIBRESAVE_PORT=${PORT}
Environment=LIBRESAVE_DB_PATH=${DATA_DIR}/libresave.db
ExecStart=/usr/bin/python3 ${INSTALL_DIR}/libresave_server.py
Restart=always
RestartSec=2
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ProtectHome=true
ReadWritePaths=${DATA_DIR}

[Install]
WantedBy=multi-user.target
EOF

echo "[4/6] Starting and enabling libresave.service..."
systemctl daemon-reload
systemctl enable --now libresave.service
sleep 1
systemctl is-active --quiet libresave.service

if [[ -n "${DOMAIN}" ]]; then
  echo "[5/6] Configuring automatic HTTPS via Caddy for https://${DOMAIN}..."
  if ! command -v caddy >/dev/null 2>&1; then
    apt-get update -y
    apt-get install -y debian-keyring debian-archive-keyring apt-transport-https curl
    curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | tee /etc/apt/sources.list.d/caddy-stable.list >/dev/null
    apt-get update -y
    apt-get install -y caddy
  fi
  cat > /etc/caddy/Caddyfile <<EOF
${DOMAIN} {
    reverse_proxy 127.0.0.1:${PORT}
}
EOF
  systemctl enable --now caddy
  systemctl reload caddy || systemctl restart caddy
else
  echo "[5/6] No --domain specified; skipping Caddy HTTPS proxy (listening on http://${BIND_HOST}:${PORT})."
fi

echo "[6/6] Running automated end-to-end self-test..."
TEST_BASE="http://127.0.0.1:${PORT}"
curl -fsS "${TEST_BASE}/health" | grep -q '"status": "ok"'
ACCT="$(curl -fsS -X POST "${TEST_BASE}/v1/accounts" | python3 -c 'import sys,json; print(json.load(sys.stdin)["account_number"])')"
curl -fsS -X PUT "${TEST_BASE}/v1/backup" -H "Authorization: Bearer ${ACCT}" -H "Content-Type: application/json" -d '{"app":"LibreSave","test":true}' | grep -q '"status": "ok"'
curl -fsS "${TEST_BASE}/v1/backup" -H "Authorization: Bearer ${ACCT}" | grep -q '"test":true'
curl -fsS -X DELETE "${TEST_BASE}/v1/accounts/me" -H "Authorization: Bearer ${ACCT}" | grep -q '"status": "deleted"'

echo ""
echo "=================================================================="
echo " LibreSave Backend is LIVE and self-tested!"
if [[ -n "${DOMAIN}" ]]; then
  echo " Paste this URL into LibreSave -> Settings -> 16-Digit Server Backup:"
  echo "   https://${DOMAIN}"
else
  PUBLIC_IP="$(curl -fsS --max-time 3 https://ifconfig.me 2>/dev/null || hostname -I | awk '{print $1}')"
  echo " Paste this URL into LibreSave -> Settings -> 16-Digit Server Backup:"
  echo "   http://${PUBLIC_IP}:${PORT}"
  echo " Tip: Re-run with --domain save.yourdomain.com for automatic HTTPS."
fi
echo " Database location: ${DATA_DIR}/libresave.db"
echo " Logs: journalctl -u libresave -f"
echo "=================================================================="
