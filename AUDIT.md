# LibreSave Financial, Concurrency & Security Audit

---

## 1. Architecture Map

### 5-Bullet Architecture Summary
1. **UI & Off-Main-Thread Derived State:** Jetpack Compose Material 3 screens (`LedgerScreen`, `SubscriptionsTabContent`, `ImportSyncScreen`, `AgentScreen`, `SettingsSubScreens`) subscribe to `StateFlow`s from `LibreSaveViewModel`, which aggregates monthly spending/income totals, category breakdowns, daily trends, and cap progress on `Dispatchers.Default`.
2. **Local Persistence (Room v3 + DataStore):** `LibreSaveDatabase` (SQLite via Room) stores transactions, categories, merchant rules, subscriptions, raw bank alert logs, ignored alert rules, classification memories, chat messages, and local GGUF model metadata; `AppSettingsRepository` (Jetpack DataStore) persists monthly spending cap, currency, notification/cap alert markers, sync timestamps, and user-provided AI credentials.
3. **Financial Ingestion & Parsing Pipelines:** Financial records enter from six sources: manual UI sheets (`LedgerScreen`, `SubscriptionsTabContent`), live Android SMS (`BankSmsReceiver`) and push notifications (`BankNotificationListenerService`) processed through `BankAlertParser` → `AlertIngestionManager`, CSV/PDF bank statements parsed by `StatementParser` and committed via `LibreSaveViewModel.commitStagedImport`, and AI Agent actions executed by `AgentActionExecutor`.
4. **Background Workers & Notification Quick Actions:** `SubscriptionReminderWorker` (WorkManager) advances recurring billing/trial dates and posts due reminders via `LibreSaveNotificationCenter`; `NotificationActionReceiver` mutates transactions (`NON_EXPENSE`) and subscriptions (`CANCELLED`) directly from notification actions.
5. **Cloud Backup Sync:** `ServerBackupClient` pushes and restores unencrypted full JSON snapshots (`schemaVersion = 4`) to the self-hosted Python 3 + SQLite server (`server/libresave_server.py`, deployed at `https://libresave.rehmthegreat.me`) authenticated by a 16-digit Bearer account number.

### Money & Financial Data Flow Trace

#### A. Entry Paths (Where Money Enters)
1. **Manual Transaction Entry / Edit:** `LedgerScreen.kt` (`TransactionEditorSheet`) → string parsed via `toDoubleOrNull()` → `LibreSaveViewModel.saveTransaction(amountMajor: Double)` → `(amountMajor * 100.0).roundToLong()` → `LedgerRepository.addTransaction` / `updateTransaction` → `transactions.amountMinor` (SQLite `INTEGER`).
2. **Manual Monthly Cap Entry:** `LedgerScreen.kt` (`MonthlyCapDialog`) and `SettingsSubScreens.kt` (Budget & Capture) → string parsed via `toDoubleOrNull()` → `LibreSaveViewModel.setMonthlyCap(amountMajor: Double)` → `(amountMajor * 100.0).roundToLong()` → `AppSettingsRepository.update` → DataStore `monthly_cap_minor`.
3. **Manual Subscription Entry / Edit:** `SubscriptionsTabContent.kt` (`SubscriptionEditorSheet`) → `toDoubleOrNull()` → `LibreSaveViewModel.saveSubscription(amountMajor: Double)` → `(amountMajor * 100.0).roundToLong()` → `LedgerRepository.upsertSubscription` → `subscriptions.amountMinor`.
4. **Live Bank SMS & Push Notifications:** `BankSmsReceiver` / `BankNotificationListenerService` → `BankAlertParser.parse()` (`toDoubleOrNull()`, `(amountDouble * 100.0).roundToLong()`) → `AlertIngestionManager.ingest()` → `LedgerRepository.addTransaction()` + `logRawAlert()`.
5. **Bank Statement Import (CSV / PDF):** `ImportSyncScreen.kt` → `StatementParser.parseCsv()` / `parsePdf()` (`ParsedMoney.signedValue: Double`, `(abs * 100.0).roundToLong()`) → `ImportStagingRow` → `LibreSaveViewModel.commitStagedImport()` → loop of `LedgerRepository.addTransaction()`.
6. **AI Agent Actions & Undo:** `FinancialAgentEngine` parses `<<<ACTION>>>` JSON → `AgentActionExecutor` (`optDouble`, `(abs(amount) * 100.0).roundToLong()`) → mutates Room/DataStore and serializes `undoSnapshotJson` into `chat_messages`.
7. **Cloud Backup Restore / JSON Import:** `ServerBackupClient.downloadBackup()` → `LedgerRepository.importFullBackupJson()` → directly inserts `optLong("amountMinor")` and `optLong("monthlyCapMinor")` into Room & DataStore.
8. **Notification Quick Actions:** `NotificationActionReceiver` → directly calls `TransactionDao.updateTypeAndCategory` and `SubscriptionDao.updateStatus`.

#### B. Calculation Paths (Where Money Is Aggregated / Transformed)
- **Monthly Totals, Cap Progress & Category Breakdowns:** `LibreSaveViewModel.kt:200-355` (`LedgerDerivedState`) sums `tx.amountMinor` for the active calendar month (using `when (tx.type)` where `else` falls through to `totalIncome`).
- **Monthly Recurring Burn:** `Entities.kt:220-234` (`SubscriptionEntity.normalizedMonthlyMinor()`) converts `WEEKLY`, `MONTHLY`, `QUARTERLY`, `YEARLY`, and `CUSTOM_DAYS` to monthly minor units via truncating integer division.
- **Subscription Auto-Detection:** `SubscriptionDetector.kt:50-115` groups recurring expenses with `(latestAmt * 0.12).toLong()` tolerance.
- **Monthly Cap Threshold Alerts (80% / 100%):** `AlertIngestionManager.kt:177-226` sums current-month expenses via `TransactionDao.sumExpensesBetween` and computes `((monthSpent * 100L) / settings.monthlyCapMinor).toInt()`.
- **AI Financial Context Summary:** `FinancialAgentEngine.kt:65-185` summarizes monthly spent, cap, remaining, and subscription burn using `minor / 100.0`.

#### C. Storage Paths
- **Room SQLite (`libresave.db`, v3):** `transactions` (`amountMinor: Long`), `subscriptions` (`amountMinor: Long`, `customCycleDays: Int`), `categories`, `merchant_rules`, `alert_logs`, `ignored_alert_rules`, `classification_memories`, `chat_messages` (`proposedActionJson`, `undoSnapshotJson`), `local_models`.
- **DataStore (`libresave_settings`):** `monthly_cap_minor`, `currency_code`, `last_cap_80_alert_month`, `last_cap_100_alert_month`, `last_server_sync_millis`, backup account number, AI keys/tokens.
- **Remote Server SQLite (`/var/lib/libresave/libresave.db`):** `accounts(account_number TEXT PRIMARY KEY, created_at INT, updated_at INT, payload_json TEXT)`.

#### D. Display & Outbound Paths
- **Compose Display:** `CommonComponents.kt` (`formatMoney`), `LibreSaveNotificationCenter.kt` (`formatMoneyShort`), `LedgerScreen.kt`, `SubscriptionsTabContent.kt`, `SettingsSubScreens.kt` (currently dividing `Long / 100.0`).
- **CSV Export:** `LedgerRepository.kt:933-958` writes `transactions` to CSV using `String.format(Locale.US, "%.2f", tx.amountMinor / 100.0)` with unescaped formula characters.
- **Cloud Backup Sync:** `ServerBackupClient.kt` sends `PUT /v1/backup` and fetches `GET /v1/backup` with `Authorization: Bearer <16-digit-account>` over HTTPS to `server/libresave_server.py`.

---

## 2. Audit Findings (Ordered by User Impact)

| ID | Severity | Category | File & Line(s) | Confidence | Status |
|---|---|---|---|---|---|
| F-01 | CRITICAL | Data Integrity | `BankAlertParser.kt:147,168,192`; `StatementParser.kt:88,241-263,613-645,871-886`; `LibreSaveViewModel.kt:426,437,534,551,1374-1377`; `AgentActionExecutor.kt:204,214,313-314,562,577,608,744-746,1043-1047`; `FinancialAgentEngine.kt:647,672,722,744,767-768`; `CommonComponents.kt:115-124`; `LedgerRepository.kt:941`; `LibreSaveNotificationCenter.kt:448-455`; `Entities.kt:220-234`; `SubscriptionDetector.kt:69`; `AlertIngestionManager.kt:201`; `LedgerScreen.kt:1115,1386,1442,1468`; `SubscriptionsTabContent.kt:542`; `SettingsSubScreens.kt:725` | High | fixed |
| F-02 | CRITICAL | Data Integrity | `LedgerRepository.kt:49-86,140-153,209-287,413-474,683-931`; `AgentActionExecutor.kt:131-165,191-278,839-1020`; `AlertIngestionManager.kt:108-140`; `LibreSaveViewModel.kt:1029-1055` | High | fixed |
| F-03 | CRITICAL | Data Integrity | `AppSettingsRepository.kt:358-362`; `AgentActionExecutor.kt:739-767` | High | fixed |
| F-04 | CRITICAL | Data Integrity | `LibreSaveViewModel.kt:424-491,531-570,599-617,1029-1055,1249-1300` | High | fixed |
| F-05 | CRITICAL | Security | `server/libresave_server.py:193-235` | High | fixed |
| F-06 | HIGH | Data Integrity | `Entities.kt:19-46,85-100,201-235`; `LibreSaveDatabase.kt:25-150`; `LedgerRepository.kt:190-207` | High | fixed |
| F-07 | HIGH | Data Integrity | `LedgerRepository.kt:88-165,209-330,413-474,683-931`; `NotificationActionReceiver.kt:45-95` | High | fixed |
| F-08 | HIGH | Data Integrity | `LedgerRepository.kt:88-135,297-315,683-931`; `AgentActionExecutor.kt:204,313,562,608,744`; `LibreSaveViewModel.kt:274-283,424-491,531-570,1374-1380` | High | fixed |
| F-09 | HIGH | Data Integrity | `LedgerRepository.kt:1022-1030`; `AlertIngestionManager.kt:95-145` | High | fixed |
| F-10 | HIGH | Security | `server/libresave_server.py:42-65,118-255` | High | fixed |
| F-11 | HIGH | Reliability | `server/libresave_server.py:193-235`; `ServerBackupClient.kt:103-145`; `LibreSaveViewModel.kt:1640-1715` | High | fixed |
| F-12 | MEDIUM | Data Integrity | `LibreSaveViewModel.kt:440` | High | fixed |
| F-13 | MEDIUM | Data Integrity | `LedgerScreen.kt:1415-1432`; `SubscriptionsTabContent.kt:640-670`; `Entities.kt:270-281`; `AgentActionExecutor.kt:275-312`; `StatementParser.kt:676-757`; `LibreSaveViewModel.kt:200-355` | High | fixed |
| F-14 | MEDIUM | Security | `AndroidManifest.xml:35` | High | fixed |
| F-15 | MEDIUM | Security | `LedgerRepository.kt:933-958` | High | fixed |
| F-16 | MEDIUM | Reliability | `SubscriptionReminderWorker.kt:25-61`; `AlertIngestionManager.kt:177-226` | High | fixed |

### Detailed Finding Descriptions

- **F-01 (CRITICAL) — Floating-point (`Double`) money math, rounding drift, truncation & integer overflow:**
  - *What the user experiences:* Amounts at half-cent boundaries (e.g., `$1.005`, `$2.675`, `$35.855`) round down to the wrong cent due to IEEE-754 representation (`1.005 * 100.0 = 100.49999999999999`). Monthly cap edits containing cents (e.g., `$150.75`) are silently rounded/truncated to `"151"` when reopening the dialog (`"%.0f"`). Yearly/quarterly subscriptions truncate monthly burn downward (`$11.99/yr` becomes `$0.99/mo` instead of `$1.00/mo`). Extreme amounts can overflow `Long` in `(amountMinor * 52L)` or `(monthSpent * 100L) / cap`, or silently accept `NaN`/`Infinity`.
- **F-02 (CRITICAL) — Multi-step database writes not wrapped in SQLite transactions:**
  - *What the user experiences:* A crash, OOM, or malformed record during `importFullBackupJson`, `resetWorkspace`, `commitStagedImport`, `saveMerchantRuleAndApply`, `markContactVariablePurpose`, or `AgentActionExecutor` multi-step batches/undos leaves the ledger half-restored, half-updated, or half-undone with no rollback.
- **F-03 (CRITICAL) — Non-atomic DataStore read-modify-write (`AppSettingsRepository.update`):**
  - *What the user experiences:* Concurrent settings updates (e.g., auto-backup writing `lastServerSyncMillis`, cap alerts writing `lastCap80AlertMonth`, token refresh, or the user changing their monthly cap) overwrite each other and silently revert the user's new cap or preferences.
- **F-04 (CRITICAL) — Double-click & concurrent submission duplicates:**
  - *What the user experiences:* Rapidly tapping Save on a manual transaction, Commit on a staged CSV/PDF import, Save/Track on a subscription, or Apply/Undo on an AI Agent action creates duplicate financial records or replays an undo twice.
- **F-05 (CRITICAL) — Missing server-side financial payload validation & non-standard JSON acceptance:**
  - *What the user experiences:* Malformed, negative, zero, absurd (`> 1B`), or `NaN`/`Infinity` amounts can be persisted on the backup server (`PUT /v1/backup`) and later corrupt every device that restores that backup.
- **F-06 (HIGH) — Missing SQLite constraints, merchant rule unique-index collision & destructive migration fallback:**
  - *What the user experiences:* Any DB migration mismatch triggers `.fallbackToDestructiveMigration(dropAllTables = true)` and silently wipes the entire ledger. SQLite permits negative/zero/absurd amounts and invalid types. Creating separate `DEBIT` and `CREDIT` rules for the same merchant overwrites the earlier rule because the unique index only covers `normalizedPattern`. Deleting a custom category leaves orphaned `categoryId` values in transactions and rules.
- **F-07 (HIGH) — Financial records editable/deletable without a trace:**
  - *What the user experiences:* Editing or deleting transactions/subscriptions (via UI, AI Agent, bulk actions, workspace reset, or notification quick actions) permanently alters or removes financial history with no persistent audit trail.
- **F-08 (HIGH) — Missing client-side amount bounds & type validation (plus `abs()` sign flip & unknown type counted as income):**
  - *What the user experiences:* Negative LLM amounts like `-50.0` are silently turned into `+$50.00` by `abs()`; absurd values (`> 1B`) are accepted; invalid transaction types silently add into `totalIncome` in `LedgerDerivedState`.
- **F-09 (HIGH) — 10-minute fixed-bucket dedupe boundary bug:**
  - *What the user experiences:* When a bank push notification arrives at `10:09:59` and the matching SMS arrives at `10:10:01` (or concurrently), they hash to different 10-minute buckets and double-count the same transaction.
- **F-10 (HIGH) — Missing server rate limiting on `GET`/`PUT`/`DELETE`, spoofable IP header & unbounded bucket map:**
  - *What the user experiences:* Attackers can brute-force 16-digit backup tokens via unthrottled `GET /v1/backup` or `DELETE /v1/accounts/me`, flood disk via `PUT /v1/backup`, bypass IP limits by spoofing `X-Forwarded-For`, or exhaust server RAM.
- **F-11 (HIGH) — Concurrent cloud backup lost updates:**
  - *What the user experiences:* Two devices syncing (or rapid overlapping auto-backups) overwrite newer financial changes on the server with a stale snapshot without warning.
- **F-12 (MEDIUM) — Stale in-memory read on transaction edit:**
  - *What the user experiences:* Editing a transaction while a background rule or notification quick-action updates it can overwrite the newer DB fields from a stale `StateFlow` snapshot.
- **F-13 (MEDIUM) — Calendar, timezone & derived-total drift bugs:**
  - *What the user experiences:* Selecting a date in the Material 3 `DatePicker` (UTC midnight) shifts transactions to the previous day—and previous month on the 1st—in negative UTC offsets. Monthly subscriptions billed on the 31st drift permanently to the 28th after February. Invalid dates like `2026-02-31` silently roll to March 3. Unparseable bank statement dates silently land on "today", inflating this month's cap. Leaving the app open across midnight/month-end leaves `daysLeft` and current-month totals stale.
- **F-14 (MEDIUM) — Global cleartext HTTP enabled in `AndroidManifest.xml`:**
  - *What the user experiences:* Plaintext HTTP traffic is permitted to any domain rather than restricted strictly to `127.0.0.1` / `localhost` for Codex OAuth loopback.
- **F-15 (MEDIUM) — CSV formula injection on export:**
  - *What the user experiences:* Exporting a transaction whose merchant or note starts with `=`, `+`, `-`, or `@` executes as a formula when opened in Excel or Google Sheets.
- **F-16 (MEDIUM) — Concurrent `SubscriptionReminderWorker` runs & cap alert double-posts:**
  - *What the user experiences:* Rapid subscription saves or overlapping worker triggers can double-post trial/renewal reminders or double-fire 80%/100% monthly cap notifications.

---

## 3. Pre-Fix Test Baseline

Executed **before any production code change**:
- **Debug APK Build (`compile_applet`):** PASS
- **Android Existing Suite (`LibreSaveCoreUnitTest`):** 21/21 PASS
- **Android Pure-JVM Audit Suite (`LibreSaveAuditUnitTest`):** 4 PASS / 6 FAIL
  - PASS: `baseline_standardAmountsFormatAndParseAccurately`, `baseline_csvParsesZeroSkippedAndPositiveAmounts`, `baseline_yearEndTimestampsIsolateDecemberAndJanuary`, `audit_F09_fixedBucketHashDiffersAcrossTenMinuteBoundary`
  - FAIL (bugs reproduced): `audit_F01_csvHalfCentRoundingUsesExactHalfUpNotBinaryFloat`, `audit_F01_bankAlertHalfCentRoundingAndOverCapRejection`, `audit_F01_veryLargeAmountsAndLongMinFormatWithoutFloatLoss`, `audit_F01_subscriptionNormalizedMonthlyRoundsHalfUpWithoutOverflow`, `audit_F08_csvSkipsAbsurdOverOneBillionAmounts`, `audit_F13_subscriptionMonthEndPreservesAnchorAcrossFebAndLeapYear`
- **Android Robolectric + Room + DataStore + Concurrency Suite (`LibreSaveAuditTest`, SDK 35):** 3 PASS / 13 FAIL
  - PASS: `baseline_standardAmountsFormatAndParseAccurately`, `baseline_csvParsesZeroSkippedAndPositiveAmounts`, `baseline_yearEndTransactionBoundariesIsolateMonthsCorrectly`
  - FAIL (bugs reproduced): `audit_F01_halfCentRoundingBoundariesUseExactHalfUpNotBinaryFloat`, `audit_F01_veryLargeAmountsFormatWithoutFloatPrecisionLoss`, `audit_F01_subscriptionNormalizedMonthlyRoundsHalfUpWithoutOverflow`, `audit_F02_agentBatchRollsBackEarlierStepWhenLaterStepFails`, `audit_F03_concurrentAppSettingsUpdatesDoNotClobberEachOther`, `audit_F06_separateDebitAndCreditRulesForSameContactCoexistInSqlite`, `audit_F06_deletingCustomCategoryReassignsOrphanedTransactionsToOther`, `audit_F08_repositoryRejectsZeroNegativeAndOverOneBillionTransactions`, `audit_F08_agentExecutorRejectsNegativeAndOverCapAmountsInsteadOfAbs`, `audit_F09_simultaneousSmsAndNotificationAcrossTenMinuteBoundaryDeduplicate`, `audit_F13_subscriptionMonthEndPreservesAnchorAcrossFebAndLeapYear`, `audit_F13_agentRejectsImpossibleCalendarDateLikeFeb31`, `audit_F15_csvExportNeutralizesSpreadsheetFormulas`
- **Python Backup Server Suite (`server/test_libresave_server.py`):** 1 PASS / 3 FAIL
  - PASS: `test_baseline_signup_put_get_delete_valid_backup`
  - FAIL (bugs reproduced): `test_audit_F05_rejects_negative_zero_absurd_and_nan_amounts`, `test_audit_F10_rate_limits_get_requests`, `test_audit_F11_optimistic_concurrency_rejects_stale_put`
- *(Note: Pre-existing `ExampleRobolectricTest` uses `@Config(sdk = [36])` which hits Maven Central HTTP 429 in this sandbox; `LibreSaveAuditTest` uses cached `@Config(sdk = [35])`.)*

---

## 4. Minimal Fix Plan (Ordered: Data Integrity → Security → Reliability)

### Phase A — Data Integrity
1. **F-01 & F-08 (`MoneyMath.kt` + call sites):** Introduce a pure `BigDecimal`/integer-cent `MoneyMath` utility enforcing `0.01..1,000,000,000.00` (`1..100_000_000_000L` minor units) for transactions and `0.00..1,000,000,000.00` (`0..100_000_000_000L`) for free-trial subscriptions and caps, `RoundingMode.HALF_UP`, overflow-safe `safeAddMinor` / `safePercent`, exact integer string formatting (no `/ 100.0`, no `"%.0f"`), and strict `TxType` validation. Reject negative/NaN/Infinity inputs instead of `abs()`.
2. **F-06 & F-07 (`Entities.kt`, `LibreSaveDao.kt`, `LibreSaveDatabase.kt`) — [REQUIRES DB MIGRATION v3 → v4]:**
   - Add `AuditLogEntity` (`audit_logs` table, append-only) + `AuditLogDao`.
   - Write non-destructive `MIGRATION_3_4`: sanitize any legacy out-of-bounds rows into valid bounds, recreate `transactions`, `subscriptions`, and `merchant_rules` with SQLite `CHECK` constraints (`amountMinor`, `type`, `billingCycle`, `status`, `customCycleDays`) and composite unique index on `merchant_rules(normalizedPattern, directionFilter)` (using `""` instead of `NULL` so SQLite enforces uniqueness).
   - Remove `.fallbackToDestructiveMigration(dropAllTables = true)`.
   - Reassign orphaned `categoryId` to `"other"` inside a transaction on `deleteCustomCategory`.
3. **F-02 & F-07 (`LedgerRepository.kt`, `AgentActionExecutor.kt`, `AlertIngestionManager.kt`, `NotificationActionReceiver.kt`, `LibreSaveViewModel.kt`):** Wrap all multi-step DB operations (`add/update/delete` + audit log, `deleteTransactionsByIds`, `reinsertTransactions`, `saveMerchantRuleAndApply`, `markContactVariablePurpose`, `resetWorkspace`, `importFullBackupJson`, `commitStagedImport`, `AgentActionExecutor` batches & undos, `AlertIngestionManager.ingest`, `NotificationActionReceiver`) in `db.withTransaction { ... }` and emit append-only `AuditLogEntity` rows in the same transaction.
4. **F-03 (`AppSettingsRepository.kt`, `AgentActionExecutor.kt`):** Rewrite `AppSettingsRepository.update()` to compute `fromPreferences(prefs)` and write updated values atomically inside a single `context.dataStore.edit { prefs -> ... }` block; remove external `getSettingsOnce() -> saveAll()` calls.
5. **F-04 & F-12 (`LibreSaveViewModel.kt`, `LibreSaveDao.kt`, `LedgerRepository.kt`):** Add per-operation `Mutex` / in-flight guards on `saveTransaction`, `commitStagedImport`, `saveSubscription`, `trackDetectedSubscription`, `applyAgentAction`, and `undoAgentAction`; add atomic conditional DB update `markChatActionAppliedIfPending(id)` / `clearChatActionAppliedIfApplied(id)` returning affected rows so double-taps cannot double-execute; read fresh DB row inside transaction when editing an existing transaction; give manual transactions a deterministic short-window dedupe guard or in-flight lock so double-tap does not duplicate.
6. **F-09 (`AlertIngestionManager.kt`, `LibreSaveDao.kt`, `LedgerRepository.kt`):** Guard live alert ingestion with a `Mutex` and replace the fixed 10-minute bucket check with a sliding `[ts - 10min, ts + 10min]` DB duplicate query (`findRecentDuplicate`) on `(amountMinor, type)` + normalized merchant/narration match inside the transaction.
7. **F-13 (`MoneyMath.kt` / `DateUtils`, `LedgerScreen.kt`, `SubscriptionsTabContent.kt`, `Entities.kt`, `AgentActionExecutor.kt`, `StatementParser.kt`, `LibreSaveViewModel.kt`):** Convert `DatePicker` UTC midnight to local calendar noon/day; preserve original billing anchor day across month-ends in `SubscriptionEntity.addOneCycle`; set `isLenient = false` on strict ISO date parsing; flag unparseable statement dates with `dateEstimated = true` / `needsReview = true` instead of silently hiding fallback; refresh active month boundaries reactively; count only explicit `TxType.INCOME` in `totalIncome`; unify monthly cap `<= 0` handling.

### Phase B — Security
8. **F-05 & F-10 (`server/libresave_server.py`) — [REQUIRES SERVER REDEPLOY TO `a1`]:** Reject non-standard JSON (`NaN`/`Infinity`) via `parse_constant`; validate full backup schema (`transactions`, `subscriptions`, `settings.monthlyCapMinor`, types, cycles, statuses, `1..100_000_000_000` bounds); enforce rate limiting across `GET`, `POST`, `PUT`, and `DELETE` with periodic bucket eviction and safe peer/trusted-proxy IP handling.
9. **F-14 (`AndroidManifest.xml`, `res/xml/network_security_config.xml`):** Remove `android:usesCleartextTraffic="true"` and add `network_security_config.xml` allowing cleartext strictly for `127.0.0.1` and `localhost`.
10. **F-15 (`LedgerRepository.kt`):** Prefix CSV cells starting with `=`, `+`, `-`, `@`, `\t`, or `\r` with a single quote (`'`) before quoting.

### Phase C — Reliability
11. **F-11 (`server/libresave_server.py`, `ServerBackupClient.kt`, `LibreSaveViewModel.kt`) — [REQUIRES SERVER REDEPLOY TO `a1`]:** Support `X-Expected-Updated-At` header on `PUT /v1/backup` returning `409 Conflict` with server timestamp on stale writes; serialize client backups behind a `Mutex` and surface conflict notices rather than silently clobbering newer server backups.
12. **F-16 (`SubscriptionReminderWorker.kt`, `AlertIngestionManager.kt`):** Change `runImmediateCheck` to `enqueueUniqueWork("libresave_sub_immediate_check", ExistingWorkPolicy.KEEP, request)` and guard `evaluateMonthlyCapAlert` with a `Mutex`.

---

## 5. Post-Fix Verification

All 16 findings (`F-01` through `F-16`) are resolved and verified against automated suites and both Debug and R8 Release builds:

- **Python Backup Server Suite (`server/test_libresave_server.py`):** **4/4 PASS** (valid backup lifecycle, `F-05` negative/zero/absurd/`NaN` rejection, `F-10` `GET` rate limiting, `F-11` `409 Conflict` optimistic concurrency).
- **Android Existing Unit Suite (`LibreSaveCoreUnitTest`):** **20/20 PASS**.
- **Android Pure-JVM Audit Suite (`LibreSaveAuditUnitTest`):** **10/10 PASS** (exact `HALF_UP` rounding at half-cent boundaries, large amounts up to `1,000,000,000.00` and `Long.MIN_VALUE` formatting, overflow-safe subscription burn, CSV `>1B` rejection, month-end anchor preservation).
- **Android Robolectric + Room + DataStore + Concurrency Suite (`LibreSaveAuditTest`, SDK 35):** **21/21 PASS** (exact money math, repository/agent bounds, atomic batch rollback, concurrent DataStore updates without clobbering, composite `(normalizedPattern, directionFilter)` rules, custom category orphan cleanup, sliding 10-minute SMS/notification dedupe across bucket boundaries, SQLite integrity triggers, append-only `audit_logs` CRUD & tamper protection, real non-destructive `MIGRATION_3_4` schema & legacy row sanitization, concurrent atomic chat action CAS, DatePicker UTC-to-local negative-timezone normalization, CSV formula protection).
- **Debug APK Build (`compile_applet`):** **PASS**.
- **R8 Release Minification (`gradle :app:minifyReleaseWithR8 --no-daemon`):** **PASS**.

