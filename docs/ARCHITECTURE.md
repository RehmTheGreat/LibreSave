# LibreSave Technical Architecture

This document details the internal architecture of LibreSave **v0.1.1** (Android client + self-hosted Python backup backend).

---

## 1. High-Level Architecture

LibreSave uses a clean **MVVM + Manual Dependency Injection** structure initialized once in `LibreSaveApplication`:

```text
Compose UI (Ledger / Import / Agent / Settings Sub-Screens)
       │  StateFlow (collectAsStateWithLifecycle)
       ▼
LibreSaveViewModel (AndroidViewModel)
  ├─ LedgerDerivedState (computed off-main-thread on Dispatchers.Default)
  ├─ LedgerRepository (Room SQLite + JSON/CSV backup + dedupe)
  ├─ AppSettingsRepository (Jetpack DataStore Preferences)
  ├─ FinancialAgentEngine + AgentActionExecutor (full-DB context, 6 polymorphic tools + BATCH, 1-tap undo)
  │    └─ AiProviderRouter (Gemini BYOK / Groq / ChatGPT Codex / Custom / Native GGUF)
  │         ├─ ChatGptOAuthManager (127.0.0.1:1455 loopback PKCE S256)
  │         └─ LocalModelManager (com.llamatik:core-android:2.6.0 LlamaBridge + GgufHeaderInspector)
  ├─ AlertIngestionManager (NotificationListenerService + BankSmsReceiver + 60d Scanner)
  └─ ServerBackupClient (HTTP/JSON client -> https://libresave.rehmthegreat.me)
```

---

## 2. Data & Persistence Layer

### Room Database (`LibreSaveDatabase`, `version = 1`)
Tables defined in `com.example.data.model.Entities.kt`:
- `transactions`: Amount in minor units (`Long`), `type` (`EXPENSE`/`INCOME`), `merchant`, `rawDescription`, `note`, `categoryId`, `timestampMillis`, `source` (`MANUAL`, `CSV`, `PDF`, `NOTIFICATION`, `SMS`, `AGENT`), unique `dedupeHash`, `needsReview`.
- `categories`: Default expense/income categories + user custom categories.
- `merchant_rules`: Normalized merchant pattern (unique index) → `displayMerchant`, `categoryId`, `explanation`. Used automatically during bank capture and statement imports.
- `raw_alerts`: Recent captured bank notifications/SMS with status (`IMPORTED`, `DUPLICATE`, `NEEDS_REVIEW`, `IGNORED`).
- `chat_messages`: Agent conversation history including optional `proposedActionJson`, `actionApplied`, `actionDismissed`, `modelLabel`, and `tokensPerSec`.
- `local_models`: Built-in uncensored GGUF presets (`lfm3_1_7b_uncensored_q4`, `k2_horizon_0_9b_heretic_q4`) and user-imported `.gguf` files.

> **Upgrade Migration Strategy:** `LedgerRepository.ensureSeeded()` removes obsolete v1.0 preset IDs (`legacyLocalModelIds`), resets interrupted `DOWNLOADING` states, and verifies downloaded `.gguf` file paths on startup without bumping Room DB version or wiping user ledger tables.

### Deduplication (`LedgerRepository.buildDedupeHash`)
- Automatic entries (notifications, SMS, CSV/PDF) hash `auto|<amountMinor>|<type>|<normMerchant_24>|<timestamp / 10min>` with SHA-256 so an identical bank push notification and SMS arriving within 10 minutes collapse into one transaction (`OnConflictStrategy.IGNORE`).
- Manual and Agent entries include `System.nanoTime()` so legitimate back-to-back identical purchases are allowed.

### Settings (`AppSettingsRepository`)
- Backed by Jetpack DataStore (`libresave_settings`).
- Hardcodes `AppSettings.DEFAULT_SERVER_URL = "https://libresave.rehmthegreat.me"`.
- Maps legacy v1.0 provider values (`LOCAL_MEDIAPIPE`, `LOCAL_LLAMA_SERVER`) cleanly to `AiProviderType.LOCAL_GGUF` and updates legacy `gpt-4o-mini` defaults to `gpt-6-luna`.

### Full JSON Backup Schema (`schemaVersion = 2`)
`LedgerRepository.exportFullBackupJson()` / `importFullBackupJson()` serializes the complete unencrypted snapshot:
- `settings` (theme, monthly cap, currency, auto-capture, active provider, BYOK API keys, ChatGPT OAuth tokens + `chatGptAccountId`, local CPU threads & idle timeout)
- `categories`, `merchantRules`, `transactions`, `localModels` (metadata only; large `.gguf` binaries are not uploaded).

---

## 3. Multi-Provider AI & On-Device Inference

### `AiProviderRouter`
Routes `streamChat(...)` across 5 backends with live token streaming and `tok/s` measurement:
1. **Gemini BYOK (`GEMINI_BYOK`)**: `generativelanguage.googleapis.com/v1beta/models/{model}:streamGenerateContent?alt=sse` (`x-goog-api-key`, multimodal JPEG support for scanned PDFs, default `gemini-3.5-flash-lite`).
2. **Groq BYOK (`GROQ_BYOK`)**: `api.groq.com/openai/v1/chat/completions` SSE (default `qwen3.8-27b`).
3. **Login with ChatGPT (`CHATGPT_OAUTH`)**: OpenAI Codex Responses API at `https://chatgpt.com/backend-api/codex/responses`:
   - Headers: `Authorization: Bearer <token>`, `chatgpt-account-id: <account_id>`, `OpenAI-Beta: responses=experimental`, `originator: codex_cli_rs`, `Accept: text/event-stream`.
   - Body: `model` (default `gpt-6-luna`; also `gpt-5.4-mini`, `gpt-5.4`, `o3`), `instructions`, `input` array (`input_text` / `output_text` / `input_image`), `stream: true`, `store: false`.
   - Automatically refreshes tokens on HTTP 401 via `ChatGptOAuthManager.refreshAccessToken()` and retries once.
4. **Custom OpenAI-Compatible (`CUSTOM_OPENAI`)**: User-defined Base URL, API key, and Model ID.
5. **Native On-Device GGUF (`LOCAL_GGUF`)**: Delegates directly to `LocalModelManager`.

### 1-Tap ChatGPT Codex OAuth (`ChatGptOAuthManager`)
1. Generates 64-byte PKCE `code_verifier`, `S256` `code_challenge`, and 24-byte CSRF `state`.
2. Binds an ephemeral `ServerSocket` strictly to `127.0.0.1:1455` (180s timeout, ignores non-callback requests like `/favicon.ico`).
3. Launches browser to `https://auth.openai.com/oauth/authorize` with Codex public client `app_EMoamEEZ73f0CkXaXp7hrann`, `redirect_uri=http://localhost:1455/auth/callback`, `codex_cli_simplified_flow=true`, `id_token_add_organizations=true`.
4. Validates `state`, responds with an HTML page redirecting to `libresave://auth/done` (returning LibreSave to the foreground), and closes port `1455` in `finally`.
5. Exchanges `code` at `https://auth.openai.com/oauth/token`, extracts `chatgpt_account_id` and `email` from JWT claims, and saves to DataStore.

### Native Embedded GGUF Engine (`LocalModelManager`)
- Uses **`com.llamatik:core-android:2.6.0`** (`com.llamatik.core.platform.LlamaBridge`, Dec 2026 `llama.cpp`), which natively supports **`lfm3`** (LFM3-1.7B) and **`k2-horizon`** (K2 Horizon 0.9B) with Flash Attention and dynamic ARMv8.0 / v8.2 dotprod / v8.2 fp16 / v8.6 i8mm / v9.0 SVE / v9.2 SVE2 SIMD CPU backend dispatch.
- **Auto-download:** Queries `https://huggingface.co/api/models/<repo>/tree/main`, picks `Q4_K_M` (falling back to `IQ4_XS` / `Q4_0` / `Q4`), streams to a `.part` file via `DownloadForegroundService` with live progress & cancel support, and validates GGUF v2/v3 header metadata (`GgufHeaderInspector`) before finalizing.
- **SAF Import:** Copies any user-selected `.gguf` file into `filesDir/gguf_models/`, validates the GGUF header & architecture, and registers it in `local_models`.
- **Battery-Saving & Fast Lifecycle:**
  - All native engine access is serialized via a Kotlin `Mutex`.
  - Models stay in `LocalEngineState.Standby` (0 MB RAM, 0 CPU) until actually prompted.
  - Uses RAM-scaled `n_ctx`/`n_batch`, 3-attempt mmap/no-mmap fallback loader, fast direct-answer chat templates, and `StreamingTokenFilter` to strip `<think>` / `<ifm|think>` blocks and stop tokens mid-stream.
  - Unloads automatically (`LlamaBridge.shutdown()`) after `localIdleUnloadSeconds` (default `90s`), on leaving the Agent tab (`viewModel.onTabChanged`), or on app background (`MainActivity.onStop`).

---

## 4. Statement Import, Auto-Capture & Agent Protocol

- **Bank Capture (`capture/`):** `BankNotificationListenerService` and `BankSmsReceiver` feed `AlertIngestionManager`, which parses amount, debit/credit direction, and merchant via `BankAlertParser`, applies learned `MerchantRuleEntity` rules, deduplicates, and logs to `raw_alerts`. `HistoricalSmsScanner` scans the last 60 days of SMS on demand.
- **Statement Import (`parser/StatementParser.kt`):**
  - CSV: Full RFC-4180 parser with automatic column header detection and date/amount normalization.
  - PDF: Extracts text streams heuristically (with password-unlock support) and renders pages via Android `PdfRenderer` into JPEGs when multimodal AI extraction is needed.
  - Interactive Clarification (`FinancialAgentEngine.classifyStatementRowsWithAi`): Applies existing rules first, groups remaining unknown narrations by normalized pattern, asks the active LLM to classify high-confidence items and generate concise questions for cryptic ones, and supports per-item splitting + `Always Ask` rules.
- **Agent Action Protocol (`FinancialAgentEngine` + `AgentActionExecutor`):** System prompt injects full-database telemetry (all-time count, date span, sources, alert logs, rules, memories, subscriptions, and monthly cap stats) with compact mode for on-device GGUF models. Six polymorphic power tools (`TRANSACTIONS`, `RULES`, `SUBSCRIPTIONS`, `CATEGORIES`, `SETTINGS`, `WORKSPACE_RESET`) plus compound `BATCH` execute against the entire Room database with full 1-tap Undo snapshots, rendered as inline **Apply / Dismiss / Undo** cards in `AgentScreen` (with destructive warning styling where applicable).

---

## 5. UI & Performance Invariants

- **Off-Main-Thread Ledger Computation:** `LibreSaveViewModel.ledgerState` uses `combine(...).flowOn(Dispatchers.Default).stateIn(...)` to precompute `LedgerDayGroup`, totals, cap ratio, safe daily pace, and top categories so `LedgerScreen` performs zero `Calendar` or `SimpleDateFormat` work on the UI thread.
- **Zero-Gap Agent Keyboard Handling:** `MainActivity` uses `WindowInsets.systemBars` on its `Scaffold`, hides the bottom `NavigationBar` on phones whenever `selectedTab == 2 && isImeVisible`, and applies `.padding(innerPadding).consumeWindowInsets(innerPadding)`. `AgentScreen` then applies `.imePadding()` so the chat composer sits flush above the keyboard.
- **Adaptive Layout:** Switches automatically from bottom `NavigationBar` to side `NavigationRail` at `maxWidth >= 600.dp`.
- **R8 Release Optimization:** `app/build.gradle.kts` enables `isMinifyEnabled = true` and `isShrinkResources = true` in `release`, paired with JNI/Room/Manifest keep rules in `app/proguard-rules.pro`.

---

## 6. Self-Hosted Backend (`server/`)

- `server/libresave_server.py`: Pure Python 3 `ThreadingHTTPServer` + SQLite (`WAL` mode) listening on `127.0.0.1:8787`.
- `server/install_libresave_server.sh`: Provisions unprivileged `libresave` user, installs hardened `libresave.service` (`NoNewPrivileges`, `ProtectSystem=strict`, `PrivateTmp`), configures Caddy HTTPS when `--domain` is supplied, and runs a signup → backup → restore → delete self-test.
- Production endpoint: `https://libresave.rehmthegreat.me` (auto-synced by GitHub Actions whenever files in `server/` change).
