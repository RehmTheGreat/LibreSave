#!/usr/bin/env python3
"""
LibreSave Self-Hosted Backup Server (Zero-Dependency Python 3 + SQLite)
- Mullvad-style 16-digit numbered account signup/login (no email, no OAuth)
- Stores full unencrypted JSON backups (ledger, rules, API keys, local model choices)
- Real-time 24/7 phone notification proxy (POST/GET /v1/notifications)
- Strictly parameterized SQLite queries, WAL mode, sliding-window rate limiting
"""

import collections
import hashlib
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
from urllib.parse import parse_qs, urlsplit

HOST = os.environ.get("LIBRESAVE_HOST", "127.0.0.1")
PORT = int(os.environ.get("LIBRESAVE_PORT", "8787"))
DB_PATH = os.environ.get("LIBRESAVE_DB_PATH", "/var/lib/libresave/libresave.db")
MAX_BACKUP_BYTES = int(os.environ.get("LIBRESAVE_MAX_BYTES", str(25 * 1024 * 1024)))
MAX_NOTIFICATION_BYTES = int(os.environ.get("LIBRESAVE_MAX_NOTIFICATION_BYTES", str(2 * 1024 * 1024)))
RATE_LIMIT_PER_MIN = int(os.environ.get("LIBRESAVE_RATE_LIMIT", "120"))
RATE_LIMIT_NOTIFICATIONS_PER_MIN = int(os.environ.get("LIBRESAVE_NOTIFICATION_RATE_LIMIT", "1200"))
TRUST_PROXY = os.environ.get("LIBRESAVE_TRUST_PROXY", "0") == "1"
NOTIFICATION_RETENTION_DAYS = int(os.environ.get("LIBRESAVE_NOTIFICATION_RETENTION_DAYS", "90"))
NOTIFICATION_PRUNE_INTERVAL_SECONDS = int(os.environ.get("LIBRESAVE_NOTIFICATION_PRUNE_INTERVAL", "3600"))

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
_LAST_NOTIFICATION_PRUNE = 0.0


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
    conn.execute(
        """
        CREATE TABLE IF NOT EXISTS notification_events (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            account_hash TEXT NOT NULL,
            device_id TEXT NOT NULL DEFAULT 'moto g32',
            package_name TEXT NOT NULL DEFAULT '',
            app_label TEXT NOT NULL DEFAULT '',
            title TEXT NOT NULL DEFAULT '',
            text TEXT NOT NULL DEFAULT '',
            big_text TEXT NOT NULL DEFAULT '',
            sub_text TEXT NOT NULL DEFAULT '',
            timestamp_millis INTEGER NOT NULL,
            notification_id TEXT NOT NULL DEFAULT '',
            dedupe_key TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            UNIQUE(account_hash, dedupe_key)
        )
        """
    )
    conn.execute(
        """
        CREATE INDEX IF NOT EXISTS idx_notification_events_account_ts
        ON notification_events(account_hash, timestamp_millis DESC)
        """
    )
    conn.execute(
        """
        CREATE INDEX IF NOT EXISTS idx_notification_events_account_pkg_ts
        ON notification_events(account_hash, package_name, timestamp_millis DESC)
        """
    )
    conn.execute(
        """
        CREATE INDEX IF NOT EXISTS idx_notification_events_ts
        ON notification_events(timestamp_millis)
        """
    )
    conn.commit()
    return conn


CONN = init_db()


def check_rate_limit(ip: str, limit: int | None = None) -> bool:
    global _LAST_RATE_PRUNE
    now = time.time()
    limit_value = RATE_LIMIT_PER_MIN if limit is None else limit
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
        if len(dq) >= limit_value:
            return False
        dq.append(now)
        return True


def generate_16_digit_account() -> str:
    # First digit 1-9, remaining 15 digits 0-9 -> guaranteed 16-digit Mullvad-style ID
    first = str(secrets.randbelow(9) + 1)
    rest = "".join(str(secrets.randbelow(10)) for _ in range(15))
    return first + rest


def account_hash(account_number: str) -> str:
    return hashlib.sha256(account_number.encode("utf-8")).hexdigest()


def _clean_text(value: object, limit: int = 4000) -> str:
    if value is None:
        return ""
    if not isinstance(value, str):
        value = str(value)
    value = value.replace("\x00", " ").strip()
    if len(value) > limit:
        return value[:limit]
    return value


def _coerce_timestamp_millis(value: object) -> int:
    now_ms = int(time.time() * 1000)
    if isinstance(value, bool) or value is None:
        return now_ms
    if isinstance(value, (int, float)):
        ts = int(value)
    elif isinstance(value, str) and value.strip():
        try:
            ts = int(float(value.strip()))
        except ValueError:
            return now_ms
    else:
        return now_ms
    # Accept seconds or milliseconds.
    if 0 < ts < 10_000_000_000:
        ts *= 1000
    # Guard against absurd future/past values.
    if ts < 946684800000:  # 2000-01-01
        return now_ms
    if ts > now_ms + 7 * 24 * 3600 * 1000:
        ts = now_ms
    return ts


def _notification_dedupe_key(item: dict, device_id: str) -> str:
    raw = _clean_text(item.get("dedupe_key"), 256)
    if raw:
        return raw[:256]
    package_name = _clean_text(item.get("package_name") or item.get("package"), 256)
    title = _clean_text(item.get("title"), 512)
    text = _clean_text(item.get("text"), 1000)
    big_text = _clean_text(item.get("big_text") or item.get("bigText"), 1000)
    ts_ms = _coerce_timestamp_millis(item.get("timestamp_millis") or item.get("timestampMillis") or item.get("postTime"))
    seed = f"{device_id}|{package_name}|{title}|{text}|{big_text}|{ts_ms // 2000}"
    return hashlib.sha256(seed.encode("utf-8")).hexdigest()


def _normalize_notification(item: dict) -> dict:
    device_id = _clean_text(item.get("device_id") or item.get("device") or "moto g32", 64) or "moto g32"
    package_name = _clean_text(item.get("package_name") or item.get("package"), 256)
    app_label = _clean_text(item.get("app_label") or item.get("app") or item.get("appLabel"), 256)
    title = _clean_text(item.get("title"), 512)
    text = _clean_text(item.get("text"), 4000)
    big_text = _clean_text(item.get("big_text") or item.get("bigText"), 4000)
    sub_text = _clean_text(item.get("sub_text") or item.get("subText"), 512)
    notification_id = _clean_text(item.get("notification_id") or item.get("notificationId") or item.get("key"), 256)
    timestamp_millis = _coerce_timestamp_millis(
        item.get("timestamp_millis") or item.get("timestampMillis") or item.get("postTime") or item.get("timestamp")
    )
    dedupe_key = _notification_dedupe_key(item, device_id)
    return {
        "device_id": device_id,
        "package_name": package_name,
        "app_label": app_label,
        "title": title,
        "text": text,
        "big_text": big_text,
        "sub_text": sub_text,
        "timestamp_millis": timestamp_millis,
        "notification_id": notification_id,
        "dedupe_key": dedupe_key,
    }


def _maybe_prune_notifications(conn: sqlite3.Connection, now_ms: int) -> int:
    global _LAST_NOTIFICATION_PRUNE
    now_sec = now_ms / 1000.0
    if now_sec - _LAST_NOTIFICATION_PRUNE < NOTIFICATION_PRUNE_INTERVAL_SECONDS:
        return 0
    cutoff_ms = now_ms - (NOTIFICATION_RETENTION_DAYS * 24 * 3600 * 1000)
    cur = conn.execute("DELETE FROM notification_events WHERE timestamp_millis < ?", (cutoff_ms,))
    _LAST_NOTIFICATION_PRUNE = now_sec
    return cur.rowcount or 0

class LibreSaveHandler(BaseHTTPRequestHandler):
    server_version = "LibreSaveServer/1.2"

    def log_message(self, format: str, *args) -> None:
        # Avoid logging Authorization headers or account IDs
        sys.stdout.write(
            "%s - [%s] %s\n"
            % (self.client_address[0], self.log_date_time_string(), format % args)
        )
        sys.stdout.flush()

    def _send_json(self, code: int, payload: dict) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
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

    def _enforce_rate_limit(self, limit: int | None = None, key: str | None = None) -> bool:
        bucket_key = key or self._client_ip()
        if not check_rate_limit(bucket_key, limit=limit):
            self._send_json(429, {"error": "Rate limit exceeded. Try again shortly."})
            return False
        return True

    def _read_json_body(self, max_bytes: int) -> tuple[object | None, str | None]:
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return None, "Invalid Content-Length"
        if length <= 0 or length > max_bytes:
            return None, f"Payload must be between 1 byte and {max_bytes} bytes"
        raw_bytes = self.rfile.read(length)
        try:
            raw_text = raw_bytes.decode("utf-8")
            parsed = json.loads(raw_text, parse_constant=_reject_json_constant)
        except Exception:
            return None, "Payload must be valid strict UTF-8 JSON"
        return parsed, None

    def _require_account(self) -> str | None:
        account = self._extract_bearer_account()
        if not account:
            self._send_json(401, {"error": "Missing or invalid 16-digit Bearer token"})
            return None
        with DB_LOCK:
            row = CONN.execute(
                "SELECT 1 FROM accounts WHERE account_number = ?",
                (account,),
            ).fetchone()
        if row is None:
            self._send_json(401, {"error": "Account not found"})
            return None
        return account

    def _parse_path(self) -> tuple[str, dict[str, list[str]]]:
        parts = urlsplit(self.path)
        return parts.path, parse_qs(parts.query, keep_blank_values=False)

    def _query_value(self, query: dict[str, list[str]], *keys: str, default: str = "") -> str:
        for key in keys:
            values = query.get(key)
            if values:
                return values[-1]
        return default

    def _query_int(self, query: dict[str, list[str]], key: str, default: int, minimum: int, maximum: int) -> int:
        raw = self._query_value(query, key)
        if not raw:
            return default
        try:
            value = int(raw)
        except ValueError:
            return default
        if value < minimum:
            return minimum
        if value > maximum:
            return maximum
        return value

    def do_GET(self) -> None:
        path, query = self._parse_path()

        if path == "/health":
            self._send_json(200, {"status": "ok", "app": "LibreSave", "version": "1.2"})
            return

        if not self._enforce_rate_limit():
            return

        if path == "/v1/backup":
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

        if path == "/v1/notifications":
            account = self._require_account()
            if not account:
                return

            device_filter = _clean_text(self._query_value(query, "device"), 64)
            package_filter = _clean_text(self._query_value(query, "package", "package_name"), 256)
            app_filter = _clean_text(self._query_value(query, "app", "app_label"), 256)
            text_query = _clean_text(self._query_value(query, "q", "query"), 256)
            since_ms = self._query_int(query, "since_ms", 0, 0, 2**63 - 1)
            since_minutes = self._query_int(query, "since_minutes", 0, 0, 60 * 24 * 365)
            limit = self._query_int(query, "limit", 50, 1, 500)

            if since_minutes > 0:
                floor_ms = int(time.time() * 1000) - (since_minutes * 60 * 1000)
                since_ms = max(since_ms, floor_ms)

            where = ["account_hash = ?"]
            params: list[object] = [account_hash(account)]
            if device_filter:
                where.append("device_id = ?")
                params.append(device_filter)
            if package_filter:
                like = f"%{package_filter.lower()}%"
                where.append("(LOWER(package_name) LIKE ? OR LOWER(app_label) LIKE ?)")
                params.extend([like, like])
            if app_filter:
                like = f"%{app_filter.lower()}%"
                where.append("(LOWER(app_label) LIKE ? OR LOWER(package_name) LIKE ?)")
                params.extend([like, like])
            if text_query:
                like = f"%{text_query.lower()}%"
                where.append(
                    "(LOWER(title) LIKE ? OR LOWER(text) LIKE ? OR LOWER(big_text) LIKE ? OR LOWER(sub_text) LIKE ?)"
                )
                params.extend([like, like, like, like])
            if since_ms > 0:
                where.append("timestamp_millis >= ?")
                params.append(since_ms)

            where_sql = " AND ".join(where)
            with DB_LOCK:
                rows = CONN.execute(
                    f"""
                    SELECT device_id, package_name, app_label, title, text, big_text, sub_text,
                           timestamp_millis, notification_id, dedupe_key, created_at
                    FROM notification_events
                    WHERE {where_sql}
                    ORDER BY timestamp_millis DESC, id DESC
                    LIMIT ?
                    """,
                    (*params, limit),
                ).fetchall()
                last_row = CONN.execute(
                    f"SELECT MAX(timestamp_millis) FROM notification_events WHERE {where_sql}",
                    tuple(params),
                ).fetchone()

            notifications = [
                {
                    "device_id": row[0],
                    "package_name": row[1],
                    "app_label": row[2],
                    "title": row[3],
                    "text": row[4],
                    "big_text": row[5],
                    "sub_text": row[6],
                    "timestamp_millis": row[7],
                    "notification_id": row[8],
                    "dedupe_key": row[9],
                    "created_at": row[10],
                }
                for row in rows
            ]
            last_event_at = last_row[0] if last_row and last_row[0] is not None else None
            self._send_json(
                200,
                {
                    "ok": True,
                    "device": device_filter or "all",
                    "count": len(notifications),
                    "last_event_at": last_event_at,
                    "notifications": notifications,
                },
            )
            return

        self._send_json(404, {"error": "Not found"})

    def do_POST(self) -> None:
        path, _query = self._parse_path()

        # /v1/notifications has its own higher per-account rate limit and body parsing.
        if path == "/v1/notifications":
            account = self._extract_bearer_account()
            if not account:
                self._send_json(401, {"error": "Missing or invalid 16-digit Bearer token"})
                return
            # Rate-limit by account identity (not raw IP) so a single phone can sync 24/7.
            if not self._enforce_rate_limit(
                limit=RATE_LIMIT_NOTIFICATIONS_PER_MIN,
                key=f"notif:{account_hash(account)}",
            ):
                return
            with DB_LOCK:
                exists = CONN.execute(
                    "SELECT 1 FROM accounts WHERE account_number = ?",
                    (account,),
                ).fetchone()
            if exists is None:
                self._send_json(401, {"error": "Account not found"})
                return

            parsed, err = self._read_json_body(MAX_NOTIFICATION_BYTES)
            if err is not None:
                self._send_json(400, {"error": err})
                return

            items: list[dict]
            if isinstance(parsed, list):
                items = [item for item in parsed if isinstance(item, dict)]
            elif isinstance(parsed, dict):
                batch = parsed.get("notifications")
                if isinstance(batch, list):
                    items = [item for item in batch if isinstance(item, dict)]
                elif any(
                    k in parsed
                    for k in (
                        "package_name",
                        "package",
                        "app_label",
                        "app",
                        "title",
                        "text",
                        "big_text",
                        "dedupe_key",
                    )
                ):
                    items = [parsed]
                else:
                    items = []
            else:
                items = []

            if not items:
                self._send_json(400, {"error": "Payload must be a notification object or {\"notifications\": [...]}"})
                return
            if len(items) > 500:
                self._send_json(400, {"error": "Too many notifications in one batch (max 500)"})
                return

            now_ms = int(time.time() * 1000)
            acct_hash = account_hash(account)
            normalized = [_normalize_notification(item) for item in items]

            # Drop rows that are completely empty/noisy.
            filtered = [
                n for n in normalized
                if (n["title"] or n["text"] or n["big_text"] or n["sub_text"] or n["package_name"])
            ]
            inserted = 0
            duplicates = 0
            last_event_at: int | None = None
            with DB_LOCK:
                for n in filtered:
                    try:
                        cur = CONN.execute(
                            """
                            INSERT INTO notification_events (
                                account_hash, device_id, package_name, app_label, title, text,
                                big_text, sub_text, timestamp_millis, notification_id, dedupe_key, created_at
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(account_hash, dedupe_key) DO NOTHING
                            """,
                            (
                                acct_hash,
                                n["device_id"],
                                n["package_name"],
                                n["app_label"],
                                n["title"],
                                n["text"],
                                n["big_text"],
                                n["sub_text"],
                                n["timestamp_millis"],
                                n["notification_id"],
                                n["dedupe_key"],
                                now_ms,
                            ),
                        )
                        if cur.rowcount == 1:
                            inserted += 1
                        else:
                            duplicates += 1
                    except sqlite3.IntegrityError:
                        duplicates += 1
                    ts = n["timestamp_millis"]
                    if last_event_at is None or ts > last_event_at:
                        last_event_at = ts
                pruned = _maybe_prune_notifications(CONN, now_ms)
                CONN.commit()
                row = CONN.execute(
                    "SELECT MAX(timestamp_millis) FROM notification_events WHERE account_hash = ?",
                    (acct_hash,),
                ).fetchone()
                account_last_event_at = row[0] if row and row[0] is not None else last_event_at

            self._send_json(
                200,
                {
                    "ok": True,
                    "received": len(items),
                    "accepted": len(filtered),
                    "inserted": inserted,
                    "duplicates": duplicates,
                    "pruned": pruned,
                    "last_event_at": account_last_event_at,
                },
            )
            return

        if not self._enforce_rate_limit():
            return

        if path == "/v1/accounts":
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

        if path == "/v1/accounts/verify":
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

        path, _query = self._parse_path()
        if path != "/v1/backup":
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

        path, _query = self._parse_path()
        if path != "/v1/accounts/me":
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
