# AGENTS.md — LibreSave Context & Engineering Guide

> **Read this file first before modifying any code in this repository.**
> It captures the product decisions, user preferences, architectural invariants, live infrastructure, and lessons learned from v1.0 → v0.1.1 so future agents stay 100% aligned.

---

## 1. Project Identity

- **App Name:** `LibreSave`
- **Current Version:** `0.1.1` (`versionCode = 2`)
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
   - Cloud backups are intentionally **unencrypted full JSON snapshots** (transactions, categories, rules, monthly cap, UI prefs, user API keys, ChatGPT tokens, and local model choices) so data survives unreliable phones.
3. **Zero-Config On-Device Models Only**
   - Local models MUST be **uncensored / abliterated / heretic 4-bit GGUF** variants running natively inside the app via `io.github.ljcamargo:llamacpp-kotlin:0.4.0` (`org.nehuatl.llamacpp.LlamaAndroid`, `arm64-v8a` `dotprod` + `i8mm`).
   - Built-in presets:
     - **LFM3-1.7B (Uncensored, 4-bit Q4_K_M)** — auto-resolved from `AtomicChat/LFM3-1.7B-Uncensored-GGUF` (with fallbacks).
     - **K2 Horizon 0.9B (Heretic, 4-bit Q4_K_M)** — auto-resolved from `mradermacher/K2-Horizon-0.9B-heretic-i1-GGUF` (with fallbacks).
   - **Never** show localhost URLs (`127.0.0.1:8080`), terminal/`llama-server` commands, MediaPipe `.task` prompts, or manual HuggingFace URL dialogs in Settings.
   - Settings → On-Device Models shows ONLY the download cards, **Import `.gguf` File**, and lightweight CPU thread / auto-unload battery controls.
   - **Automatic battery lifecycle:** Models load lazily when used in Agent/Import and unload (`releaseContext`) automatically after the idle timer (default 90s), when switching away from the Agent tab, or when backgrounding the app (`MainActivity.onStop()`).
4. **1-Tap Login with ChatGPT (OpenAI Codex Auth)**
   - **Never** ask the user for an OpenAI OAuth Client ID or manual Bearer token.
   - Tapping **Login with ChatGPT** starts an ephemeral loopback HTTP listener strictly on `127.0.0.1:1455` (`/auth/callback`), opens `https://auth.openai.com/oauth/authorize` with PKCE `S256` + CSRF `state` using Codex public client `app_EMoamEEZ73f0CkXaXp7hrann`, exchanges the code at `https://auth.openai.com/oauth/token`, extracts `chatgpt_account_id` + email from JWT, closes port `1455`, and redirects back to `libresave://auth/done`.
   - Requests route to `https://chatgpt.com/backend-api/codex/responses` (Responses SSE API) defaulting to **`gpt-6-luna`** (available on free ChatGPT accounts) plus selectable paid models (`gpt-5.4-mini`, `gpt-5.4`, `o3`).
5. **Clean, Concise FOSS Settings (Sub-Screen Architecture)**
   - Keep Settings organized as a clean hub with dedicated sub-screens (*Appearance*, *Account & Backup*, *Cloud AI & ChatGPT*, *On-Device Models*, *Budget & Capture*) and `BackHandler` support.
   - **Do NOT** put an "Active Model" selector in Settings (the Agent screen already has the live model picker pill).
   - Keep UI copy minimal — avoid wordy explanatory paragraphs.
6. **Preserve Existing User Data & Signing Configs**
   - Keep Room database schema backwards-compatible (or write an explicit `Migration`) so upgrading APKs never wipes a user's ledger.
   - **Never** modify `signingConfigs` (`release`, `debugConfig`) or `signingConfig` assignments in `app/build.gradle.kts`, and never modify `debug.keystore.base64`.

---

## 3. Evolution & Lessons Learned (v1.0 → v0.1.1)

| Issue Found on Real Device (v1.0) | Root Cause | Permanent Fix in v0.1.1 |
|---|---|---|
| Noticeable scrolling lag across app | Unoptimized `debug` APK in CI; `Calendar.getInstance()` & `SimpleDateFormat` called inside `LedgerScreen` composition; entire `SettingsAiSection` nested inside one `LazyColumn` item | Enabled R8 minification & resource shrinking (`assembleRelease`) in CI; moved all ledger filtering/grouping/totals off the main thread onto `Dispatchers.Default` (`LedgerDerivedState`); split Settings into dedicated sub-screens |
| Wide empty bar above keyboard in Agent chat | `MainActivity` `Scaffold` kept bottom `NavigationBar` visible while `AgentScreen` also applied `.imePadding()` without `consumeWindowInsets(innerPadding)` | Changed `Scaffold` to `WindowInsets.systemBars`, hid `NavigationBar` when `selectedTab == 2 && isImeVisible`, and applied `.padding(innerPadding).consumeWindowInsets(innerPadding)` |
| Confusing On-Device Models UI | v1.0 used MediaPipe `.task` + localhost `llama-server` command cards & HuggingFace URL inputs | Replaced MediaPipe with `io.github.ljcamargo:llamacpp-kotlin:0.4.0`; added automatic HuggingFace Tree API Q4_K_M resolution, 1-tap Download/Cancel/Delete, SAF `.gguf` import, and automatic lazy-load/idle-unload |
| ChatGPT Login asked for Client ID / Bearer token | Generic OIDC config instead of OpenAI Codex flow | Implemented 1-tap Codex OAuth loopback on `127.0.0.1:1455` + `chatgpt.com/backend-api/codex/responses` SSE streaming with `gpt-6-luna` default |
| Settings cluttered & asked for Server URL | Exposed self-hosting URL field, active model selector, and long explanatory text | Hardcoded `https://libresave.rehmthegreat.me`, removed redundant controls, rebuilt Settings into 5 clean FOSS sub-screens |

---

## 4. Build, CI/CD & Server Deployment

### GitHub Actions (`.github/workflows/build-apk.yml`)
- **Trigger:** Push to `main`/`master` or `workflow_dispatch`.
- **Job `detect-changes`:** Checks if `server/**` changed in the commit (`git diff --name-only HEAD~1 HEAD`).
- **Job `build-apk`:**
  - Runs on `ubuntu-latest`, JDK 21 (`actions/setup-java@v5`), Gradle 9.3.1 (`gradle/actions/setup-gradle@v4`).
  - Uses persistent release signing secrets (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) if set, or auto-generates a free self-signed `app/my-upload-key.jks` (`alias upload`) as fallback.
  - Builds `gradle :app:assembleRelease --no-daemon` and uploads `LibreSave-v0.1.1-apk`.
- **Job `deploy-server`:**
  - Runs **only when `server/**` changes** (and skips gracefully if SSH secrets aren't set).
  - Uses `A1_SSH_HOST`, `A1_SSH_USER`, `A1_SSH_KEY` (optional `A1_SSH_PORT`) to SCP `server/libresave_server.py` to `a1`, install to `/opt/libresave/libresave_server.py`, restart `libresave.service`, and verify `https://libresave.rehmthegreat.me/health`.

### Important Build & Library Notes
- **Always use `gradle` (not `./gradlew`)** inside the AI Studio build sandbox.
- **`io.github.ljcamargo:llamacpp-kotlin:0.4.0` gotchas:**
  - Its Kotlin package is **`org.nehuatl.llamacpp`** (`LlamaAndroid`, `LlamaHelper`, `LlamaContext`), NOT `io.github.ljcamargo`.
  - Keep `-keep class org.nehuatl.** { *; }` in `app/proguard-rules.pro` or R8 will strip JNI callbacks in Release builds.
  - `LlamaAndroid.startEngine(...)` and `LlamaAndroid.launchCompletion(...)` return nullable `Map<String, Any>?` — always use safe calls (`res?.get(...)`).
  - `LlamaAndroid.startEngine` checks `isGGUF(Uri.parse(params["model"]))`, so pass `"model" to Uri.fromFile(file).toString()` alongside `"model_fd" to ParcelFileDescriptor.open(file, MODE_READ_ONLY).detachFd()`.
- Verify both Debug (`compile_applet`) and R8 Release (`gradle :app:minifyReleaseWithR8`) after modifying dependencies or JNI/reflection code.

---

## 5. Repository File Map

```text
├── AGENTS.md                           # This file — primary agent context & constraints
├── README.md                           # Public project overview & setup guide
├── docs/ARCHITECTURE.md                # Detailed technical architecture & data flows
├── .github/workflows/build-apk.yml     # CI: R8 Release APK + conditional a1 server sync
├── gradle/libs.versions.toml           # Version catalog (Compose, Room, OkHttp, llamacpp-kotlin)
├── app/
│   ├── build.gradle.kts                # v0.1.1, R8 minify/shrink, signingConfigs (do not touch)
│   ├── proguard-rules.pro              # R8 keep rules for org.nehuatl.**, Room, services
│   └── src/main/
│       ├── AndroidManifest.xml         # Permissions (INTERNET, SMS), NotifListener, deep link
│       └── java/com/example/
│           ├── LibreSaveApplication.kt # Manual DI container & DB seeding
│           ├── MainActivity.kt         # Adaptive NavBar/Rail, zero-gap IME handling, onStop unload
│           ├── data/
│           │   ├── model/Entities.kt           # Room entities & constants
│           │   ├── local/LibreSaveDao.kt       # Room DAOs
│           │   ├── local/LibreSaveDatabase.kt  # Room DB v1 + default categories & GGUF presets
│           │   ├── prefs/AppSettingsRepository.kt # DataStore settings & DEFAULT_SERVER_URL
│           │   ├── repository/LedgerRepository.kt # CRUD, dedupe, JSON/CSV backup & migration
│           │   └── sync/ServerBackupClient.kt  # HTTP client for 16-digit server API
│           ├── capture/
│           │   ├── BankAlertParser.kt          # Regex/heuristic parser for bank SMS & notifs
│           │   ├── AlertIngestionManager.kt    # Rule matching + 10-min SHA-256 deduplication
│           │   ├── BankNotificationListenerService.kt # Android NotificationListenerService
│           │   └── BankSmsReceiver.kt          # BroadcastReceiver + 60-day inbox scanner
│           ├── parser/
│           │   └── StatementParser.kt          # RFC-4180 CSV parser + PdfRenderer/text PDF reader
│           ├── ai/
│           │   ├── LocalModelManager.kt        # Native LlamaAndroid GGUF engine + HF auto-fetch
│           │   ├── ChatGptOAuthManager.kt      # 1-tap Codex OAuth loopback (127.0.0.1:1455)
│           │   ├── AiProviderRouter.kt         # Multi-provider SSE/streaming router
│           │   └── FinancialAgentEngine.kt     # Ledger context builder, <<<ACTION>>> & classifier
│           └── ui/
│               ├── theme/{Color,Type,Theme}.kt # Material You + AMOLED pure black + bundled fonts
│               ├── viewmodel/LibreSaveViewModel.kt # Off-main-thread LedgerDerivedState + actions
│               ├── components/CommonComponents.kt  # Cap bar, money format, ModelPickerBottomSheet
│               └── screens/
│                   ├── LedgerScreen.kt         # Monthly cap hero, top categories, grouped ledger
│                   ├── ImportSyncScreen.kt     # CSV/PDF AI clarification + Notif/SMS capture
│                   ├── AgentScreen.kt          # Streaming finance agent + inline action cards
│                   ├── SettingsScreen.kt       # Clean FOSS Settings hub + BackHandler router
│                   ├── SettingsSubScreens.kt   # Appearance, Account & Backup, Budget & Capture
│                   └── SettingsAiSection.kt    # Cloud AI (Codex/BYOK) + On-Device GGUF sub-screens
└── server/
    ├── libresave_server.py             # Zero-dependency Python 3 + SQLite 16-digit vault server
    ├── install_libresave_server.sh     # Hardened systemd + Caddy HTTPS one-command installer
    └── README.md                       # Server API contract & deploy guide
```
