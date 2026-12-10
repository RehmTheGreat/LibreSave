#!/usr/bin/env python3
"""
LibreSave Self-Hosted Backup Server (Zero-Dependency Python 3 + SQLite)
- Mullvad-style 16-digit numbered account signup/login (no email, no OAuth)
- Stores full unencrypted JSON backups (ledger, rules, API keys, local model choices)
- Strictly parameterized SQLite queries, WAL mode, sliding-window rate limiting
"""

import collections
import json
import os
import re
import secrets
import signal
import sqlite3
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = os.environ.get("LIBRESAVE_HOST", "127.0.0.1")
PORT = int(os.environ.get("LIBRESAVE_PORT", "8787"))
DB_PATH = os.environ.get("LIBRESAVE_DB_PATH", "/var/lib/libresave/libresave.db")
MAX_BACKUP_BYTES = int(os.environ.get("LIBRESAVE_MAX_BYTES", str(25 * 1024 * 1024)))
RATE_LIMIT_PER_MIN = int(os.environ.get("LIBRESAVE_RATE_LIMIT", "30"))
TRUST_PROXY = os.environ.get("LIBRESAVE_TRUST_PROXY", "0") == "1"

# Validation bounds matching Android MoneyMath (up to 1,000,000,000.00 major units)
MAX_AMOUNT_MINOR = 100_000_000_000
VALID_TX_TYPES = {"EXPENSE", "INCOME", "NON_EXPENSE"}
VALID_SUB_CYCLES = {"WEEKLY", "MONTHLY", "QUARTERLY", "YEARLY", "CUSTOM_DAYS"}
VALID_SUB_STATUSES = {"ACTIVE", "PAUSED", "CANCELLED"}

ACCOUNT_REGEX = re.compile(r"^[0-9]{16}$")
DB_LOCK = threading.Lock()
RATE_LOCK = threading.Lock()
RATE_BUCKETS: dict[str, collections.deque] = collections.defaultdict(collections.deque)
_LAST_RATE_PRUNE = 0.0


def _reject_json_constant(token: str) -> None:
    raise ValueError(f"Non-standard JSON constant not allowed: {token}")


def _is_strict_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def validate_backup_payload(parsed: dict) -> str | None:
    """Validate financial fields, bounds, and enums in a backup JSON snapshot."""
    if not isinstance(parsed, dict):
        return "Root JSON must be an object"

    settings = parsed.get("settings")
    if settings is not None:
        if not isinstance(settings, dict):
            return "'settings' must be a JSON object"
        if "monthlyCapMinor" in settings and settings["monthlyCapMinor"] is not None:
            cap = settings["monthlyCapMinor"]
            if not _is_strict_int(cap) or cap < 0 or cap > MAX_AMOUNT_MINOR:
                return "settings.monthlyCapMinor must be an integer between 0 and 100000000000"

    txs = parsed.get("transactions")
    if txs is not None:
        if not isinstance(txs, list):
            return "'transactions' must be a JSON array"
        for idx, tx in enumerate(txs):
            if not isinstance(tx, dict):
                return f"transactions[{idx}] must be an object"
            amt = tx.get("amountMinor")
            if not _is_strict_int(amt) or amt <= 0 or amt > MAX_AMOUNT_MINOR:
                return f"transactions[{idx}].amountMinor must be an integer between 1 and {MAX_AMOUNT_MINOR}"
            tx_type = tx.get("type")
            if tx_type not in VALID_TX_TYPES:
                return f"transactions[{idx}].type must be one of {sorted(VALID_TX_TYPES)}"

    subs = parsed.get("subscriptions")
    if subs is not None:
        if not isinstance(subs, list):
            return "'subscriptions' must be a JSON array"
        for idx, sub in enumerate(subs):
            if not isinstance(sub, dict):
                return f"subscriptions[{idx}] must be an object"
            amt = sub.get("amountMinor")
            if not _is_strict_int(amt) or amt < 0 or amt > MAX_AMOUNT_MINOR:
                return f"subscriptions[{idx}].amountMinor must be an integer between 0 and {MAX_AMOUNT_MINOR}"
            cycle = sub.get("billingCycle", "MONTHLY")
            if cycle not in VALID_SUB_CYCLES:
                return f"subscriptions[{idx}].billingCycle must be one of {sorted(VALID_SUB_CYCLES)}"
            status = sub.get("status", "ACTIVE")
            if status not in VALID_SUB_STATUSES:
                return f"subscriptions[{idx}].status must be one of {sorted(VALID_SUB_STATUSES)}"
            if "customCycleDays" in sub and sub["customCycleDays"] is not None:
                days = sub["customCycleDays"]
                if not _is_strict_int(days) or days < 1 or days > 365:
                    return f"subscriptions[{idx}].customCycleDays must be an integer between 1 and 365"

    return None


def init_db() -> sqlite3.Connection:
    parent = os.path.dirname(os.path.abspath(DB_PATH))
    if parent:
        os.makedirs(parent, exist_ok=True)
    conn = sqlite3.connect(DB_PATH, check_same_thread=False)
    conn.execute("PRAGMA journal_mode=WAL;")
    conn.execute("PRAGMA synchronous=NORMAL;")
    conn.execute(
        """
        CREATE TABLE IF NOT EXISTS accounts (
            account_number TEXT PRIMARY KEY,
            created_at INTEGER NOT NULL,
            updated_at INTEGER,
            backup_json TEXT
        )
        """
    )
    conn.commit()
    return conn


CONN = init_db()


def check_rate_limit(ip: str) -> bool:
    global _LAST_RATE_PRUNE
    now = time.time()
    with RATE_LOCK:
        # Periodically prune expired IP buckets so memory stays bounded under high IP churn.
        if now - _LAST_RATE_PRUNE > 60.0 and len(RATE_BUCKETS) > 256:
            stale = [k for k, q in RATE_BUCKETS.items() if not q or now - q[-1] > 60.0]
            for k in stale:
                del RATE_BUCKETS[k]
            _LAST_RATE_PRUNE = now

        dq = RATE_BUCKETS[ip]
        while dq and now - dq[0] > 60.0:
            dq.popleft()
        if len(dq) >= RATE_LIMIT_PER_MIN:
            return False
        dq.append(now)
        return True


def generate_16_digit_account() -> str:
    # First digit 1-9, remaining 15 digits 0-9 -> guaranteed 16-digit Mullvad-style ID
    first = str(secrets.randbelow(9) + 1)
    rest = "".join(str(secrets.randbelow(10)) for _ in range(15))
    return first + rest


class LibreSaveHandler(BaseHTTPRequestHandler):
    server_version = "LibreSaveServer/1.1"

    def log_message(self, format: str, *args) -> None:
        # Avoid logging Authorization headers or account IDs
        sys.stdout.write(
            "%s - [%s] %s\n"
            % (self.client_address[0], self.log_date_time_string(), format % args)
        )
        sys.stdout.flush()

    def _send_json(self, code: int, payload: dict) -> None:
        raw = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def _send_raw_json(self, code: int, raw_json: str, updated_at: int | None = None) -> None:
        raw = raw_json.encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        if updated_at is not None:
            self.send_header("X-Backup-Updated-At", str(updated_at))
        self.end_headers()
        self.wfile.write(raw)

    def _extract_bearer_account(self) -> str | None:
        auth = self.headers.get("Authorization", "").strip()
        if not auth.startswith("Bearer "):
            return None
        token = auth[7:].strip()
        if not ACCOUNT_REGEX.match(token):
            return None
        return token

    def _client_ip(self) -> str:
        peer_ip = self.client_address[0]
        # Only trust proxy forwarding headers when explicitly configured or coming from local reverse proxy (Caddy).
        if TRUST_PROXY or peer_ip in ("127.0.0.1", "::1"):
            real_ip = self.headers.get("X-Real-IP", "").strip()
            if real_ip:
                return real_ip
            forwarded = self.headers.get("X-Forwarded-For", "").strip()
            if forwarded:
                # Take the rightmost client hop appended by the trusted proxy rather than the client-spoofable first entry.
                parts = [p.strip() for p in forwarded.split(",") if p.strip()]
                if parts:
                    return parts[-1]
        return peer_ip

    def _enforce_rate_limit(self) -> bool:
        if not check_rate_limit(self._client_ip()):
            self._send_json(429, {"error": "Rate limit exceeded. Try again shortly."})
            return False
        return True

    def do_GET(self) -> None:
        if self.path == "/health":
            self._send_json(200, {"status": "ok", "app": "LibreSave", "version": "1.1"})
            return

        if not self._enforce_rate_limit():
            return

        if self.path == "/v1/backup":
            account = self._extract_bearer_account()
            if not account:
                self._send_json(401, {"error": "Missing or invalid 16-digit Bearer token"})
                return
            with DB_LOCK:
                row = CONN.execute(
                    "SELECT backup_json, updated_at FROM accounts WHERE account_number = ?",
                    (account,),
                ).fetchone()
            if row is None:
                self._send_json(401, {"error": "Account not found"})
                return
            if row[0] is None:
                self._send_json(404, {"error": "No backup uploaded yet"})
                return
            self._send_raw_json(200, row[0], updated_at=row[1])
            return

        self._send_json(404, {"error": "Not found"})

    def do_POST(self) -> None:
        if not self._enforce_rate_limit():
            return

        if self.path == "/v1/accounts":
            now_ms = int(time.time() * 1000)
            with DB_LOCK:
                for _ in range(10):
                    candidate = generate_16_digit_account()
                    try:
                        CONN.execute(
                            "INSERT INTO accounts (account_number, created_at) VALUES (?, ?)",
                            (candidate, now_ms),
                        )
                        CONN.commit()
                        self._send_json(201, {"account_number": candidate, "created_at": now_ms})
                        return
                    except sqlite3.IntegrityError:
                        continue
            self._send_json(500, {"error": "Unable to allocate unique account number"})
            return

        if self.path == "/v1/accounts/verify":
            account = self._extract_bearer_account()
            if not account:
                self._send_json(401, {"error": "Invalid 16-digit account number"})
                return
            with DB_LOCK:
                row = CONN.execute(
                    "SELECT updated_at, LENGTH(COALESCE(backup_json, '')) FROM accounts WHERE account_number = ?",
                    (account,),
                ).fetchone()
            if row is None:
                self._send_json(404, {"error": "Account not found"})
                return
            self._send_json(
                200,
                {
                    "valid": True,
                    "last_backup_at": row[0],
                    "backup_size_bytes": row[1] or 0,
                },
            )
            return

        self._send_json(404, {"error": "Not found"})

    def do_PUT(self) -> None:
        if not self._enforce_rate_limit():
            return

        if self.path != "/v1/backup":
            self._send_json(404, {"error": "Not found"})
            return

        account = self._extract_bearer_account()
        if not account:
            self._send_json(401, {"error": "Missing or invalid 16-digit Bearer token"})
            return

        expected_updated_at: int | None = None
        raw_expected = self.headers.get("X-Expected-Updated-At", "").strip()
        if raw_expected:
            try:
                expected_updated_at = int(raw_expected)
                if expected_updated_at < 0:
                    raise ValueError("negative")
            except ValueError:
                self._send_json(400, {"error": "Invalid X-Expected-Updated-At header"})
                return

        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            self._send_json(400, {"error": "Invalid Content-Length"})
            return

        if length <= 0 or length > MAX_BACKUP_BYTES:
            self._send_json(413, {"error": f"Backup payload must be between 1 byte and {MAX_BACKUP_BYTES} bytes"})
            return

        raw_bytes = self.rfile.read(length)
        try:
            raw_text = raw_bytes.decode("utf-8")
            parsed = json.loads(raw_text, parse_constant=_reject_json_constant)
            if not isinstance(parsed, dict):
                raise ValueError("Root JSON must be an object")
        except Exception:
            self._send_json(400, {"error": "Backup payload must be valid strict UTF-8 JSON"})
            return

        validation_err = validate_backup_payload(parsed)
        if validation_err is not None:
            self._send_json(400, {"error": validation_err})
            return

        with DB_LOCK:
            row = CONN.execute(
                "SELECT updated_at FROM accounts WHERE account_number = ?",
                (account,),
            ).fetchone()
            if row is None:
                self._send_json(401, {"error": "Account not found"})
                return

            current_updated_at = row[0]
            if (
                expected_updated_at is not None
                and current_updated_at is not None
                and current_updated_at != expected_updated_at
            ):
                self._send_json(
                    409,
                    {
                        "error": "Backup conflict: newer backup exists on server",
                        "server_updated_at": current_updated_at,
                    },
                )
                return

            # Monotonic timestamp ensures rapid sequential updates always produce a strictly newer version
            now_ms = max(int(time.time() * 1000), (current_updated_at or 0) + 1)
            CONN.execute(
                "UPDATE accounts SET backup_json = ?, updated_at = ? WHERE account_number = ?",
                (raw_text, now_ms, account),
            )
            CONN.commit()

        self._send_json(200, {"status": "ok", "updated_at": now_ms, "size_bytes": len(raw_bytes)})

    def do_DELETE(self) -> None:
        if not self._enforce_rate_limit():
            return

        if self.path != "/v1/accounts/me":
            self._send_json(404, {"error": "Not found"})
            return

        account = self._extract_bearer_account()
        if not account:
            self._send_json(401, {"error": "Missing or invalid 16-digit Bearer token"})
            return

        with DB_LOCK:
            cur = CONN.execute("DELETE FROM accounts WHERE account_number = ?", (account,))
            CONN.commit()
            if cur.rowcount == 0:
                self._send_json(404, {"error": "Account not found"})
                return
        self._send_json(200, {"status": "deleted"})


def main() -> None:
    httpd = ThreadingHTTPServer((HOST, PORT), LibreSaveHandler)

    def handle_shutdown(_signum, _frame):
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, handle_shutdown)
    signal.signal(signal.SIGINT, handle_shutdown)

    print(f"LibreSave server listening on http://{HOST}:{PORT} (db={DB_PATH})", flush=True)
    try:
        httpd.serve_forever()
    finally:
        httpd.server_close()
        CONN.close()


if __name__ == "__main__":
    main()
