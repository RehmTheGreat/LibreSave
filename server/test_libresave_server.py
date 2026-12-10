import http.client
import json
import os
import tempfile
import threading
import unittest
from http.server import ThreadingHTTPServer

_BOOTSTRAP_DIR = tempfile.TemporaryDirectory()
os.environ["LIBRESAVE_DB_PATH"] = os.path.join(_BOOTSTRAP_DIR.name, "bootstrap.db")

import libresave_server


class LibreSaveServerAuditTest(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.orig_db_path = libresave_server.DB_PATH
        self.orig_conn = libresave_server.CONN
        libresave_server.DB_PATH = os.path.join(self.tmpdir.name, "test_libresave.db")
        libresave_server.RATE_BUCKETS.clear()
        libresave_server.CONN = libresave_server.init_db()

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), libresave_server.LibreSaveHandler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        try:
            libresave_server.CONN.close()
        except Exception:
            pass
        libresave_server.DB_PATH = self.orig_db_path
        libresave_server.CONN = self.orig_conn
        libresave_server.RATE_BUCKETS.clear()
        self.tmpdir.cleanup()

    def _req(self, method, path, body=None, headers=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        req_headers = dict(headers or {})
        raw = None
        if body is not None:
            raw = body.encode("utf-8") if isinstance(body, str) else json.dumps(body).encode("utf-8")
            req_headers.setdefault("Content-Type", "application/json")
        conn.request(method, path, body=raw, headers=req_headers)
        resp = conn.getresponse()
        data = resp.read().decode("utf-8")
        conn.close()
        try:
            parsed = json.loads(data) if data else None
        except Exception:
            parsed = data
        return resp.status, parsed

    def _signup(self):
        status, body = self._req("POST", "/v1/accounts")
        self.assertEqual(status, 201)
        return body["account_number"]

    # 1. Baseline happy path (passes before & after fix)
    def test_baseline_signup_put_get_delete_valid_backup(self):
        acct = self._signup()
        headers = {"Authorization": f"Bearer {acct}"}
        payload = {
            "schemaVersion": 4,
            "settings": {"monthlyCapMinor": 150000, "currencyCode": "$"},
            "transactions": [
                {"id": 1, "amountMinor": 4500, "type": "EXPENSE", "merchant": "Groceries", "categoryId": "groceries", "timestampMillis": 1700000000000}
            ],
            "subscriptions": [
                {"id": 1, "name": "Music", "amountMinor": 999, "billingCycle": "MONTHLY", "customCycleDays": 30, "status": "ACTIVE", "nextBillingMillis": 1700000000000}
            ],
        }
        status, put_body = self._req("PUT", "/v1/backup", body=payload, headers=headers)
        self.assertEqual(status, 200)
        self.assertEqual(put_body["status"], "ok")

        status, get_body = self._req("GET", "/v1/backup", headers=headers)
        self.assertEqual(status, 200)
        self.assertEqual(get_body["transactions"][0]["amountMinor"], 4500)

        status, del_body = self._req("DELETE", "/v1/accounts/me", headers=headers)
        self.assertEqual(status, 200)
        self.assertEqual(del_body["status"], "deleted")

    # 2. F-05: Server must reject negative, zero, absurd (>1B), invalid type, and NaN amounts
    def test_audit_F05_rejects_negative_zero_absurd_and_nan_amounts(self):
        acct = self._signup()
        headers = {"Authorization": f"Bearer {acct}"}

        bad_payloads = [
            {"schemaVersion": 4, "transactions": [{"amountMinor": -100, "type": "EXPENSE", "merchant": "X"}]},
            {"schemaVersion": 4, "transactions": [{"amountMinor": 0, "type": "EXPENSE", "merchant": "X"}]},
            {"schemaVersion": 4, "transactions": [{"amountMinor": 100000000001, "type": "EXPENSE", "merchant": "X"}]},
            {"schemaVersion": 4, "transactions": [{"amountMinor": 500, "type": "HACKED", "merchant": "X"}]},
            {"schemaVersion": 4, "settings": {"monthlyCapMinor": -5000}},
            {"schemaVersion": 4, "settings": {"monthlyCapMinor": 100000000001}},
            {"schemaVersion": 4, "subscriptions": [{"name": "Sub", "amountMinor": 500, "billingCycle": "CUSTOM_DAYS", "customCycleDays": 0, "status": "ACTIVE"}]},
        ]
        for idx, bad in enumerate(bad_payloads):
            status, _ = self._req("PUT", "/v1/backup", body=bad, headers=headers)
            self.assertEqual(status, 400, f"Invalid payload #{idx} must be rejected with HTTP 400")

        raw_nan = '{"schemaVersion": 4, "transactions": [{"amountMinor": NaN, "type": "EXPENSE"}]}'
        status, _ = self._req("PUT", "/v1/backup", body=raw_nan, headers=headers)
        self.assertEqual(status, 400, "Non-standard JSON NaN must be rejected with HTTP 400")

    # 3. F-10: Rate limiting must apply to GET/PUT/DELETE (not just POST)
    def test_audit_F10_rate_limits_get_requests(self):
        acct = self._signup()
        headers = {"Authorization": f"Bearer {acct}"}
        statuses = []
        for _ in range(130):
            st, _ = self._req("GET", "/v1/backup", headers=headers)
            statuses.append(st)
            if st == 429:
                break
        self.assertIn(429, statuses, "Excessive GET /v1/backup requests must trigger 429 Too Many Requests")

    # 4. F-11: Optimistic concurrency prevents stale PUT from overwriting newer backup
    def test_audit_F11_optimistic_concurrency_rejects_stale_put(self):
        acct = self._signup()
        headers = {"Authorization": f"Bearer {acct}"}

        st1, body1 = self._req(
            "PUT",
            "/v1/backup",
            body={"schemaVersion": 4, "transactions": [{"amountMinor": 1000, "type": "EXPENSE", "merchant": "V1"}]},
            headers=headers,
        )
        self.assertEqual(st1, 200)
        v1_ts = body1["updated_at"]

        st2, body2 = self._req(
            "PUT",
            "/v1/backup",
            body={"schemaVersion": 4, "transactions": [{"amountMinor": 2000, "type": "EXPENSE", "merchant": "V2"}]},
            headers={**headers, "X-Expected-Updated-At": str(v1_ts)},
        )
        self.assertEqual(st2, 200)
        self.assertGreaterEqual(body2["updated_at"], v1_ts)

        stale_ts = v1_ts - 1 if body2["updated_at"] == v1_ts else v1_ts
        st3, body3 = self._req(
            "PUT",
            "/v1/backup",
            body={"schemaVersion": 4, "transactions": [{"amountMinor": 9999, "type": "EXPENSE", "merchant": "Stale"}]},
            headers={**headers, "X-Expected-Updated-At": str(stale_ts)},
        )
        self.assertEqual(st3, 409, f"Stale backup PUT must return 409 Conflict, got {st3}: {body3}")

        _, latest = self._req("GET", "/v1/backup", headers=headers)
        self.assertEqual(latest["transactions"][0]["merchant"], "V2")


if __name__ == "__main__":
    unittest.main()
