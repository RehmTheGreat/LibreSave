# LibreSave Self-Hosted Backup Server

Zero-bloat, zero-dependency Python 3 + SQLite backend providing Mullvad-style 16-digit account signup/login and full unencrypted JSON backup/restore for LibreSave Android clients.

## One-Command Automated Setup (Ubuntu / Debian)

Copy the `server/` directory to your Linux VPS (or hand it to your server AI agent) and run:

```bash
# With automatic Let's Encrypt HTTPS (recommended for production):
sudo bash server/install_libresave_server.sh --domain save.yourdomain.com

# Or direct HTTP on port 8787 (for IP / WireGuard / Tailscale / existing Nginx):
sudo bash server/install_libresave_server.sh --port 8787
```

The installer automatically creates a dedicated `libresave` system user, installs `libresave.service` under `systemd`, configures Caddy HTTPS (if `--domain` is provided), and runs a full end-to-end signup -> backup -> restore -> cleanup self-test.

## API Contract

- `GET /health` — Health & version check
- `POST /v1/accounts` — Generates and registers a fresh 16-digit account number
- `POST /v1/accounts/verify` (`Authorization: Bearer <16-digit-id>`) — Verifies account & returns last backup metadata
- `PUT /v1/backup` (`Authorization: Bearer <16-digit-id>`) — Saves full JSON backup snapshot (transactions, rules, settings, BYOK API keys & local model preferences)
- `GET /v1/backup` (`Authorization: Bearer <16-digit-id>`) — Restores full JSON backup snapshot
- `DELETE /v1/accounts/me` (`Authorization: Bearer <16-digit-id>`) — Permanently deletes account & backup
