# AGENTS.md — LibreSave Context & Engineering Guide

> **Read this file first before modifying any code in this repository.**
> It captures the product decisions, user preferences, architectural invariants, live infrastructure, and lessons learned through the Durable v1.0 architecture so future agents stay 100% aligned.

---

## 1. Project Identity

- **App Name:** `LibreSave`
- **Platform:** Native Android (Kotlin + Jetpack Compose + Material 3 / Material You, Android 12+ dynamic color, `minSdk` / `targetSdk` configured in `app/build.gradle.kts`)
- **Android IDs:**
  - `namespace = "com.example"` (DO NOT rename source package folders)
  - `applicationId = "com.aistudio.libresave.xkmqvr"` (DO NOT change)
- **GitHub Repository:** `RehmTheGreat/LibreSave`
- **Production Backup Backend:** `https://libresave.rehmthegreat.me` (self-hosted Python 3 + SQLite + systemd service on owner's ARM64 Ubuntu server `a1`, routed via Cloudflare/Caddy)

---

## 2. Hard Constraints (DO NOT VIOLATE)

These rules come directly from explicit product owner requirements:

1. **Zero Firebase / Zero Google Sign-In / Zero Developer-Funded AI Quotas**
   - This app ships to live production for multiple users. The owner must never pay for other users' LLM tokens.
   - **Never** add Firebase, Firestore, Firebase AI Logic, Google Sign-In OAuth, or hardcoded `GEMINI_API_KEY`.
   - All AI inference is strictly **100% BYOK (Bring Your Own Key)**, **User's own ChatGPT account (Codex Auth)**, or **On-Device Native GGUF**.
2. **No Server URL Input in Settings**
   - `AppSettings.DEFAULT_SERVER_URL = "https://libresave.rehmthegreat.me"` is built into the app automatically.
   - Users must only see optional **Sign Up** (generates 16-digit account number) and **Sign In** (accepts 16-digit account number) under *Settings → Account & Backup*.
   - Cloud backups are intentionally **unencrypted full JSON snapshots** (`schemaVersion = 4`, covering transactions, categories, rules with `directionFilter`/`alwaysAsk`, memories, ignored alert rules, subscriptions, monthly cap, typography/notification/UI prefs, user API keys, ChatGPT tokens, and local model choices) so data survives unreliable phones.
3. **Zero-Config On-Device Models Only**
   - Local models MUST be **uncensored / abliterated 4-bit GGUF** variants running natively inside the app via `io.github.ljcamargo:llamacpp-kotlin:0.4.0` (`org.nehuatl.llamacpp.LlamaAndroid`, `arm64-v8a` `dotprod` + `i8mm`), validated against `GgufHeaderInspector.SUPPORTED_ARCHITECTURES` before loading.
   - Verified built-in presets (100% compatible with the shipped `librnllama*.so` 43-architecture set):
     - **Qwen3-1.7B (Abliterated, 4-bit Q4_K_M, arch `qwen3`)** — auto-resolved from `mradermacher/Qwen3-1.7B-abliterated-GGUF` (with fallbacks).
     - **LFM2.5-1.2B (Abliterated, 4-bit Q4_K_M, arch `lfm2`)** — auto-resolved from `mradermacher/LFM2.5-1.2B-Instruct-abliterated-GGUF` (with fallbacks).
   - Old preset IDs (`lfm3-1.7b-uncensored`, `k2-horizon-0.9b-heretic`) are cleaned up on migration if undownloaded; user-imported `.gguf` files are always preserved.
   - **Never** show localhost URLs (`127.0.0.1:8080`), terminal/`llama-server` commands, MediaPipe `.task` prompts, or manual HuggingFace URL dialogs in Settings.
   - Settings → On-Device Models shows ONLY the download cards (plus 32-bit device warning with Cloud AI shortcut), **Import `.gguf` File**, and lightweight CPU thread / auto-unload battery controls.
   - **Automatic battery lifecycle & adaptive init:** Models check 64-bit ABI + GGUF binary header metadata (`GgufHeaderInspector`), scale `n_ctx`/`n_batch` to available RAM, use a 3-attempt mmap/ctx fallback ladder with zero FD leaks, load lazily when used in Agent/Import, and unload (`releaseContext`) automatically after the idle timer (default 90s), when switching away from the Agent tab, or when backgrounding the app (`MainActivity.onStop()`).
4. **1-Tap Login with ChatGPT (OpenAI Codex Auth)**
   - **Never** ask the user for an OpenAI OAuth Client ID or manual Bearer token.
   - Tapping **Login with ChatGPT** starts an ephemeral loopback HTTP listener strictly on `127.0.0.1:1455` (`/auth/callback`), opens `https://auth.openai.com/oauth/authorize` with PKCE `S256` + CSRF `state` using Codex public client `app_EMoamEEZ73f0CkXaXp7hrann`, exchanges the code at `https://auth.openai.com/oauth/token`, extracts `chatgpt_account_id` + email from JWT, closes port `1455`, and redirects back to `libresave://auth/done`.
   - Requests proactively refresh access tokens within 60s of JWT `exp` (plus retry on `401` and token-expired `403`) and route to `https://chatgpt.com/backend-api/codex/responses` (Responses SSE API).
5. **Clean, Concise FOSS Settings (Sub-Screen Architecture)**
   - Keep Settings organized as a clean hub with dedicated sub-screens (*Appearance*, *Notifications*, *Account & Backup*, *Cloud AI & ChatGPT*, *On-Device Models*, *Budget & Capture*, *App Updates*) with directional slide transitions and `BackHandler` support.
   - **Do NOT** put an "Active Model" selector in Settings (the Agent screen already has the live model picker pill).
   - Keep UI copy minimal — avoid wordy explanatory paragraphs.
6. **Preserve Existing User Data & Signing Configs**
   - Room database is at **version 3** with explicit non-destructive `MIGRATION_1_2` and `MIGRATION_2_3` (`merchant_rules.directionFilter`, `merchant_rules.alwaysAsk`, `chat_messages.undoSnapshotJson`, `subscriptions` table) so upgrading APKs never wipes a user's ledger.
   - **Never** modify `signingConfigs` (`release`, `debugConfig`) or `signingConfig` assignments in `app/build.gradle.kts`, and never modify `debug.keystore.base64`.

---

## 3. Evolution & Lessons Learned

| Issue Found on Real Device | Root Cause | Permanent Fix |
|---|---|---|
| Native GGUF init failed on `K2 Horizon 0.9B` & `LFM3-1.7B` | `llamacpp-kotlin:0.4.0` `.so` lacked `k2_horizon` & `lfm3` architectures; hardcoded `n_ctx=4096`/`use_mmap=true` leaked detached FDs | Built `GgufHeaderInspector` to validate GGUF v2/v3 headers against the binary's 43 supported architectures; switched presets to verified `Qwen3-1.7B` (`qwen3`) & `LFM2.5-1.2B` (`lfm2`); added 64-bit ABI check, RAM-adaptive context, and 3-attempt mmap/no-mmap fallback ladder |
| Noticeable scrolling lag across app | Unoptimized `debug` APK in CI; date formatting in composition; monolithic Settings LazyColumn item | Enabled R8 minification/shrinking in CI; moved ledger grouping/totals onto `Dispatchers.Default` (`LedgerDerivedState`); split Settings into dedicated sub-screens |
| Wide empty bar above keyboard | Bottom `NavigationBar` stayed visible alongside `.imePadding()` without `consumeWindowInsets` | Hid `NavigationBar` whenever `isImeVisible`, applied `.padding(innerPadding).consumeWindowInsets(innerPadding)` |
| Blanket grouping misclassified mixed-purpose person transfers; Agent claimed rules changed without real actions | Reverse substring `rule.normalizedPattern.contains(normalized)` matched `"ali"` to `"ali raza transfer"`; no per-item import splitting or `alwaysAsk` flag | Removed reverse substring match; added `directionFilter`, `alwaysAsk`, expandable per-row Import splitting, grounded Agent capabilities + honesty rule, `MARK_CONTACT_VARIABLE_PURPOSE` / `DELETE_MERCHANT_RULE` / `BATCH_UPDATE_TRANSACTIONS`, and persisted `undoSnapshotJson` reversal |
| Raw `**markdown**` asterisks, cramped text, noisy `tok/s` | Plain `Text()` in Agent chat, `13.sp` body typography, always-on `tok/s` badge | Added streaming-safe `MarkdownText`, lifted base typography + multiplicative `appFontScale` + `16.sp` Agent chat customizer, hid timestamps & `tok/s` by default with Settings toggles |
| Background downloads & budget/trial reminders needed reliable Android alerts | No foreground download service or multi-channel notification center | Added `DownloadForegroundService` (`dataSync`), unified 5-channel `LibreSaveNotificationCenter`, `NotificationActionReceiver`, `SubscriptionReminderWorker`, and Settings → Notifications |

---

## 4. Build, CI/CD & Server Deployment

### GitHub Actions (`.github/workflows/build-apk.yml`)
- **Trigger:** Push to `main`/`master` or `workflow_dispatch`.
- **Job `detect-changes`:** Checks if `server/**` changed in the commit (`git diff --name-only HEAD~1 HEAD`).
- **Job `build-apk`:**
  - Runs on `ubuntu-latest`, JDK 21 (`actions/setup-java@v5`), Gradle 9.3.1 (`gradle/actions/setup-gradle@v4`).
  - Uses persistent release signing secrets (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) if set, or auto-generates a free self-signed `app/my-upload-key.jks` (`alias upload`) as fallback.
  - Builds `gradle :app:assembleRelease --no-daemon`.
- **Job `deploy-server`:**
  - Runs **only when `server/**` changes** (and skips gracefully if SSH secrets aren't set).
  - Uses `A1_SSH_HOST`, `A1_SSH_USER`, `A1_SSH_KEY` (optional `A1_SSH_PORT`) to SCP `server/libresave_server.py` to `a1`, install to `/opt/libresave/libresave_server.py`, restart `libresave.service`, and verify `https://libresave.rehmthegreat.me/health`.

### Important Build & Library Notes
- **Always use `gradle` (not `./gradlew`)** inside the AI Studio build sandbox.
- **`io.github.ljcamargo:llamacpp-kotlin:0.4.0` gotchas:**
  - Its Kotlin package is **`org.nehuatl.llamacpp`** (`LlamaAndroid`, `LlamaHelper`, `LlamaContext`), NOT `io.github.ljcamargo`.
  - Keep `-keep class org.nehuatl.** { *; }` plus keep rules for `DownloadForegroundService`, `NotificationActionReceiver`, and `SubscriptionReminderWorker` in `app/proguard-rules.pro`.
  - `LlamaAndroid.startEngine(...)` and `LlamaAndroid.launchCompletion(...)` return nullable `Map<String, Any>?` — always use safe calls (`res?.get(...)`).
  - `LlamaAndroid.startEngine` checks `isGGUF(Uri.parse(params["model"]))`, so pass `"model" to Uri.fromFile(file).toString()` alongside `"model_fd" to pfd.detachFd()` (and close the PFD cleanly on error).
- Verify Unit Tests (`gradle :app:testDebugUnitTest --tests "com.example.LibreSaveCoreUnitTest" --no-daemon`), Debug (`compile_applet`), and R8 Release (`gradle :app:minifyReleaseWithR8 --no-daemon`) after significant changes.

---

## 5. Repository File Map

```text
├── AGENTS.md                           # This file — primary agent context & constraints
├── README.md                           # Public project overview & setup guide
├── docs/ARCHITECTURE.md                # Detailed technical architecture & data flows
├── .github/workflows/build-apk.yml     # CI: R8 Release APK + conditional a1 server sync
├── gradle/libs.versions.toml           # Version catalog (Compose, Room, WorkManager, OkHttp, llamacpp-kotlin)
├── app/
│   ├── build.gradle.kts                # R8 minify/shrink, signingConfigs (do not touch)
│   ├── proguard-rules.pro              # R8 keep rules for org.nehuatl.**, Room, WorkManager, services/receivers
│   └── src/
│       ├── test/java/com/example/
│       │   └── LibreSaveCoreUnitTest.kt # Unit/Robolectric tests (CSV, SMS, GGUF, Rules, Markdown, Undo, Subs)
│       └── main/
│           ├── AndroidManifest.xml     # Permissions (INTERNET, SMS, FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS)
│           └── java/com/example/
│               ├── LibreSaveApplication.kt # Manual DI container, DB seeding, notification channels, WorkManager
│               ├── MainActivity.kt         # Adaptive NavBar/Rail, deep-link routing, Undo Snackbar, fontScale
│               ├── data/
│               │   ├── model/Entities.kt           # Room entities (Transactions, Rules, Subscriptions, Chat, Models)
│               │   ├── local/LibreSaveDao.kt       # Room DAOs
│               │   ├── local/LibreSaveDatabase.kt  # Room DB v3 + MIGRATION_1_2/2_3 + Qwen3/LFM2.5 presets
│               │   ├── prefs/AppSettingsRepository.kt # DataStore settings, locale currency, typography & notif prefs
│               │   ├── repository/LedgerRepository.kt # CRUD, direction/alwaysAsk rules, subscriptions, JSON v4 backup
│               │   ├── repository/SubscriptionDetector.kt # Recurring charge & known-merchant subscription detector
│               │   └── sync/ServerBackupClient.kt  # HTTP client for 16-digit server API
│               ├── capture/
│               │   ├── BankAlertParser.kt          # Regex/heuristic parser for bank SMS & notifs
│               │   ├── AlertIngestionManager.kt    # Rule matching, 10-min dedupe, live tx & cap alerts
│               │   ├── BankNotificationListenerService.kt # Android NotificationListenerService
│               │   └── BankSmsReceiver.kt          # BroadcastReceiver + 60-day inbox scanner
│               ├── notifications/
│               │   ├── LibreSaveNotificationCenter.kt # Unified 5-channel notification center
│               │   ├── DownloadForegroundService.kt   # Persistent dataSync foreground download service
│               │   ├── NotificationActionReceiver.kt  # Notification quick actions (Cancel DL, Not Expense, Cancel Sub)
│               │   └── SubscriptionReminderWorker.kt  # Daily WorkManager trial/renewal alerts & cycle advancement
│               ├── parser/
│               │   └── StatementParser.kt          # RFC-4180 CSV parser + password-aware PDF reader
│               ├── updater/
│               │   └── AppUpdateManager.kt         # GitHub Releases updater + foreground APK download
│               ├── ai/
│               │   ├── GgufHeaderInspector.kt      # Binary GGUF v2/v3 metadata & 43-arch compatibility checker
│               │   ├── LocalModelManager.kt        # Native LlamaAndroid GGUF engine, RAM-adaptive 3-attempt loader
│               │   ├── ChatGptOAuthManager.kt      # 1-tap Codex OAuth loopback + JWT expiry helper
│               │   ├── AiProviderRouter.kt         # Multi-provider SSE/streaming router + proactive token refresh
│               │   └── FinancialAgentEngine.kt     # Honest context prompt, <<<ACTION>>>, undo snapshots, classifier
│               └── ui/
│                   ├── theme/{Color,Type,Theme}.kt # Material You + AMOLED + multiplicative fontScale + instant snap
│                   ├── viewmodel/LibreSaveViewModel.kt # Off-main-thread derived state, undo, subscriptions, AI jobs
│                   ├── components/
│                   │   ├── CommonComponents.kt     # Cap bar, money format, ModelPickerBottomSheet
│                   │   ├── MotionSystem.kt         # 10-rule tactile Jetpack Compose motion system
│                   │   └── MarkdownText.kt         # Pure streaming-safe Markdown block & inline renderer
│                   └── screens/
│                       ├── LedgerScreen.kt         # 3-tab Ledger (Spending/Transfers/Subs), review triage, DatePicker
│                       ├── SubscriptionsTabContent.kt # Monthly burn hero, trials, auto-detected suggestions, editor
│                       ├── ImportSyncScreen.kt     # Password PDF unlock, expandable per-row clarification, SMS/Notifs
│                       ├── AgentScreen.kt          # Streaming Markdown, stop button, edit+undo revert, clean metadata
│                       ├── SettingsScreen.kt       # Clean FOSS Settings hub + directional slide router
│                       ├── SettingsSubScreens.kt   # Appearance/Typography, Notifications, Account, Budget, Updates
│                       └── SettingsAiSection.kt    # Cloud AI (Codex/BYOK) + On-Device GGUF sub-screens
└── server/
    ├── libresave_server.py             # Zero-dependency Python 3 + SQLite 16-digit vault server
    ├── install_libresave_server.sh     # Hardened systemd + Caddy HTTPS one-command installer
    └── README.md                       # Server API contract & deploy guide
```
