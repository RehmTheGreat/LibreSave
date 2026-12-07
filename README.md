# LibreSave

A fast, local-first, Material You (Android 12+) open-source expense and income tracker with automatic bank capture, AI-assisted statement imports, and optional 16-digit self-hosted backup.

- **100% Free & User-Controlled AI:** Bring your own API keys (**Gemini**, **Groq**, **Custom OpenAI-compatible**), sign in with your own **ChatGPT account** (1-tap OpenAI Codex Auth, `gpt-6-luna` on free accounts + paid models), or run **uncensored 4-bit GGUF models completely offline on-device**.
- **Zero Bloat, Local-First:** All transactions, categories, and merchant rules live on your device in SQLite (Room), with local JSON/CSV export and optional Mullvad-style 16-digit cloud backup to your self-hosted server.

---

## Features

- **Expense & Income Ledger:** Monthly spending cap hero with remaining safe daily pace, category breakdown, search, filters, and custom categories.
- **CSV & PDF Statement Import + AI Clarification:** Parses bank CSV and PDF statements, groups cryptic narrations (ACH, UPI, POS codes), asks what they mean once, and saves permanent merchant rules for future imports.
- **Automatic Bank Capture:** Captures transactions from Android bank app notifications (`NotificationListenerService`) and bank SMS (`RECEIVE_SMS` / `READ_SMS` + 60-day inbox scan) with automatic 10-minute deduplication.
- **Finance Agent:** Context-aware chat over your ledger that can analyze spending, answer cap questions, and propose 1-tap confirmed actions (add entry, recategorize merchant, adjust cap, delete entry).
- **Native On-Device LLMs:** Embedded `llama.cpp` (`arm64-v8a` `dotprod`/`i8mm`) with 1-tap download for **LFM3-1.7B (Uncensored, 4-bit)** and **K2 Horizon 0.9B (Heretic, 4-bit)** plus `.gguf` file import. Models load automatically when needed and unload when idle or backgrounded to save battery.
- **Self-Hosted 16-Digit Cloud Backup (`server/`):** Zero-dependency Python 3 + SQLite server with hardened `systemd` unit and automatic HTTPS via Caddy.

---

## Building & CI/CD

GitHub Actions (`.github/workflows/build-apk.yml`) automatically builds an **R8-optimized Release APK** on every push to `main`/`master` and publishes it as a workflow artifact (`LibreSave-v0.1.1-apk`).

### Repository Secrets (GitHub → Settings → Secrets and variables → Actions)

| Secret | Purpose | Required? |
|---|---|---|
| `KEYSTORE_BASE64` | Base64-encoded `.jks` signing key (`alias: upload`) so future APKs update in-place without uninstalling | Optional (CI generates a temporary free key if omitted) |
| `STORE_PASSWORD` | Keystore password | Required if `KEYSTORE_BASE64` is set |
| `KEY_PASSWORD` | Key password | Required if `KEYSTORE_BASE64` is set |
| `A1_SSH_HOST` | Hostname/IP of your backup server | Optional (auto-deploys when `server/**` changes) |
| `A1_SSH_USER` | SSH username on server | Optional |
| `A1_SSH_KEY` | SSH private key for deployment | Optional |
| `A1_SSH_PORT` | SSH port (defaults to `22`) | Optional |

### Self-Hosted Server Setup

See [`server/README.md`](server/README.md) for the one-command Ubuntu/Debian deployment script and HTTP API contract.

---

## Developer & AI Agent Documentation

- **[`AGENTS.md`](AGENTS.md)** — Essential context, product constraints, v1.0 → v0.1.1 decisions, and file map for AI coding agents and contributors.
- **[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)** — Deep dive into the data layer, AI router, Codex OAuth loopback, native GGUF lifecycle, statement parser, and UI performance architecture.
