package com.example

import androidx.room.Room
import com.example.ai.AgentActionExecutor
import com.example.ai.ChatGptOAuthManager
import com.example.ai.FinancialAgentEngine
import com.example.ai.GgufHeaderInspector
import com.example.ai.LocalModelManager
import com.example.ai.ProposedAgentAction
import com.example.ai.StreamingTokenFilter
import com.example.capture.BankAlertParser
import com.example.data.local.LibreSaveDatabase
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.RawAlertEntity
import com.example.data.model.SubscriptionCycle
import com.example.data.model.SubscriptionEntity
import com.example.data.model.SubscriptionStatus
import com.example.data.model.TransactionEntity
import com.example.data.model.TxSource
import com.example.data.model.TxType
import com.example.data.prefs.AppSettingsRepository
import com.example.data.repository.LedgerRepository
import com.example.data.repository.TransactionFilter
import com.example.parser.StatementParser
import com.example.ui.components.InlineMarkdownSpan
import com.example.ui.components.MarkdownBlock
import com.example.ui.components.parseInlineMarkdown
import com.example.ui.components.parseMarkdownBlocks
import com.example.updater.VersionComparator
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibreSaveCoreUnitTest {

    // --- 1. Universal Multi-Dialect CSV Statement Parser Tests ---

    @Test
    fun parsesPakistaniBankCsvWithPreambleAndDescriptionColumn() {
        val csv = "\uFEFF" + """
            Meezan Bank Limited - Account Statement
            Account Title: Test User
            Account Number: 01020109998877
            Period: 01-Jan-2026 to 31-Jan-2026

            Transaction Date,Value Date,Description,Cheque No,Debit (PKR),Credit (PKR),Balance (PKR)
            01-Jan-2026,01-Jan-2026,Opening Balance,,,,125000.00
            03-Jan-2026,03-Jan-2026,POS PURCHASE FOODPANDA PK LAHORE,,1850.50,,123149.50
            05-Jan-2026,05-Jan-2026,RAAST TRANSFER TO SADAPAY WALLET,,10000.00,,113149.50
            10-Jan-2026,10-Jan-2026,MONTHLY SALARY CREDIT ACME TECH,,,185000.00,298149.50
            12-Jan-2026,12-Jan-2026,PSO PETROL PUMP JOHAR TOWN,,6500.00,,291649.50
            31-Jan-2026,31-Jan-2026,Closing Balance,,,,291649.50
        """.trimIndent()

        val rows = StatementParser.parseCsvText(csv)
        assertEquals(4, rows.size)

        val food = rows[0]
        assertEquals(185050L, food.amountMinor)
        assertEquals(TxType.EXPENSE, food.type)
        assertEquals("food", food.categoryId)

        val wallet = rows[1]
        assertEquals(1000000L, wallet.amountMinor)
        assertEquals(TxType.NON_EXPENSE, wallet.type)
        assertEquals("wallet_topup", wallet.categoryId)

        val salary = rows[2]
        assertEquals(18500000L, salary.amountMinor)
        assertEquals(TxType.INCOME, salary.type)
        assertEquals("salary", salary.categoryId)

        val fuel = rows[3]
        assertEquals(650000L, fuel.amountMinor)
        assertEquals(TxType.EXPENSE, fuel.type)
        assertEquals("transport", fuel.categoryId)
    }

    @Test
    fun parsesIndianBankCsvWithLakhCommasAndCardBillPayment() {
        val csv = """
            HDFC Bank Statement
            Date,Narration,Chq./Ref.No.,Value Dt,Withdrawal Amt.,Deposit Amt.,Closing Balance
            14/02/2026,UPI-SWIGGY-ORDER123,00001234,14/02/2026,645.00,,1,42,355.00
            15/02/2026,HDFC CREDIT CARD BILL PAYMENT,00005678,15/02/2026,"25,000.00",,"1,17,355.00"
            20/02/2026,NEFT SALARY PAYROLL,"00009999",20/02/2026,,"1,25,000.00","2,42,355.00"
        """.trimIndent()

        val rows = StatementParser.parseCsvText(csv)
        assertEquals(3, rows.size)

        assertEquals(64500L, rows[0].amountMinor)
        assertEquals(TxType.EXPENSE, rows[0].type)
        assertEquals("food", rows[0].categoryId)

        assertEquals(2500000L, rows[1].amountMinor)
        assertEquals(TxType.NON_EXPENSE, rows[1].type)
        assertEquals("card_payment", rows[1].categoryId)

        assertEquals(12500000L, rows[2].amountMinor)
        assertEquals(TxType.INCOME, rows[2].type)
    }

    @Test
    fun parsesEuropeanSemicolonCsvWithCommaDecimals() {
        val csv = """
            Buchungstag;Verwendungszweck;Betrag (EUR)
            18.03.2026;LIDL SAGT DANKE BERLIN;-45,90
            19.03.2026;NETFLIX.COM SUBSCRIPTION;-15,99
            25.03.2026;GEHALT ACME GMBH;3.250,00
        """.trimIndent()

        val rows = StatementParser.parseCsvText(csv)
        assertEquals(3, rows.size)

        assertEquals(4590L, rows[0].amountMinor)
        assertEquals(TxType.EXPENSE, rows[0].type)
        assertEquals("groceries", rows[0].categoryId)

        assertEquals(1599L, rows[1].amountMinor)
        assertEquals(TxType.EXPENSE, rows[1].type)
        assertEquals("subscriptions", rows[1].categoryId)

        assertEquals(325000L, rows[2].amountMinor)
        assertEquals(TxType.INCOME, rows[2].type)
    }

    @Test
    fun parsesUsCsvWithAccountingParenthesesAndSkipsFailedRows() {
        val csv = """
            Post Date,Description,Amount,Status
            04/02/2026,UBER TRIP HELP.UBER.COM,(24.75),Completed
            04/03/2026,STARBUCKS STORE 441,(6.50),Declined
            04/05/2026,DIRECT DEPOSIT EMPLOYER,2400.00,Posted
        """.trimIndent()

        val rows = StatementParser.parseCsvText(csv)
        assertEquals(2, rows.size)
        assertEquals(2475L, rows[0].amountMinor)
        assertEquals(TxType.EXPENSE, rows[0].type)
        assertEquals("transport", rows[0].categoryId)
        assertEquals(240000L, rows[1].amountMinor)
        assertEquals(TxType.INCOME, rows[1].type)
    }

    @Test
    fun parsesHeaderlessCsvViaColumnProfiling() {
        val csv = """
            2026-05-01,IMTIAZ SUPER MARKET,-5400.00
            2026-05-02,LESCO ELECTRICITY BILL,-11200.00
            2026-05-03,UPWORK ESCROW PAYOUT,45000.00
        """.trimIndent()

        val rows = StatementParser.parseCsvText(csv)
        assertEquals(3, rows.size)
        assertEquals(540000L, rows[0].amountMinor)
        assertEquals("groceries", rows[0].categoryId)
        assertEquals(1120000L, rows[1].amountMinor)
        assertEquals("bills", rows[1].categoryId)
        assertEquals(4500000L, rows[2].amountMinor)
        assertEquals(TxType.INCOME, rows[2].type)
    }

    // --- 2. Anti-Spam Promo SMS Rejection & Intelligent Classification Tests ---

    @Test
    fun rejectsZong5gPromotionalSmsAsNonFinancialSpam() {
        val promo1 = BankAlertParser.parse(
            title = "ZONG 5G",
            body = "ZONG 5G Offer! Subscribe now and get Rs. 100 bonus balance + 20GB data for 7 days. Dial *6464#",
            origin = "ZONG"
        )
        assertNull("Zong 5G promo must never be detected as a transaction", promo1)

        val promo2 = BankAlertParser.parse(
            title = "Zong",
            body = "Congratulations! Get Rs 100 credited free on Zong 5G Super Card bundle! Visit https://zong.com.pk",
            origin = "ZONG-5G"
        )
        assertNull("Zong promo with 'credited' wording must still be rejected", promo2)

        val promo3 = BankAlertParser.parse(
            title = "Jazz",
            body = "Weekly Mega Offer: Win Rs. 500 cashback + 15GB 4G internet. Dial *117# now!",
            origin = "JAZZ"
        )
        assertNull("Jazz telecom promo must be rejected", promo3)

        val otp = BankAlertParser.parse(
            title = "Meezan Bank",
            body = "Your OTP is 492817 for transaction of PKR 5,000. Do not share this code with anyone.",
            origin = "MEEZAN"
        )
        assertNull("OTP SMS must be rejected", otp)

        val declined = BankAlertParser.parse(
            title = "HBL",
            body = "Your card transaction of PKR 3,200 at Daraz was declined due to insufficient funds.",
            origin = "HBL"
        )
        assertNull("Declined transaction SMS must be rejected", declined)
    }

    @Test
    fun parsesRealBankAlertsAndDistinguishesNonExpenses() {
        val foodDebit = BankAlertParser.parse(
            title = "Meezan Bank",
            body = "PKR 1,850.00 debited from your A/C ending 4821 at FOODPANDA PK on 12/07. Avail Bal PKR 45,200.00",
            origin = "MEEZAN-BANK"
        )
        assertNotNull(foodDebit)
        assertEquals(185000L, foodDebit!!.amountMinor)
        assertEquals(TxType.EXPENSE, foodDebit.type)
        assertEquals("food", foodDebit.suggestedCategoryId)

        val walletTopup = BankAlertParser.parse(
            title = "HBL",
            body = "Rs. 15,000.00 debited from A/C 8821 for RAAST transfer to SadaPay wallet. Ref 991827.",
            origin = "HBL"
        )
        assertNotNull(walletTopup)
        assertEquals(1500000L, walletTopup!!.amountMinor)
        assertEquals(TxType.NON_EXPENSE, walletTopup.type)
        assertEquals("wallet_topup", walletTopup.suggestedCategoryId)

        val salaryCredit = BankAlertParser.parse(
            title = "Bank Alfalah",
            body = "PKR 150,000.00 credited to your account ending 1122 via IBFT Salary Payroll. Avail Bal PKR 210,000.",
            origin = "ALFALAH"
        )
        assertNotNull(salaryCredit)
        assertEquals(15000000L, salaryCredit!!.amountMinor)
        assertEquals(TxType.INCOME, salaryCredit.type)
        assertEquals("salary", salaryCredit.suggestedCategoryId)
    }

    // --- 3. Semantic Version Comparison Tests (In-App GitHub Updater) ---

    @Test
    fun comparesReleaseVersionTagsAccurately() {
        assertTrue(VersionComparator.isNewer("v0.2.15", "0.2.3"))
        assertTrue(VersionComparator.isNewer("0.2.10", "0.2.2"))
        assertTrue(VersionComparator.isNewer("v1.0.0", "0.9.99"))
        assertFalse(VersionComparator.isNewer("v0.2.0", "0.2.0"))
        assertFalse(VersionComparator.isNewer("0.1.9", "0.2.0"))
    }

    // --- 4. GGUF Binary Header Inspector Tests ---

    @Test
    fun parsesValidGgufV3HeaderAndChecksRuntimeArchitectureSupport() {
        val lfm3Bytes = buildSyntheticGgufV3(
            architecture = "lfm3",
            name = "LFM3-1.7B-Uncensored",
            fileType = 15,
            contextLength = 262144
        )
        val lfm3Res = GgufHeaderInspector.inspectBytes(lfm3Bytes)
        assertTrue("Expected valid LFM3 GGUF parse, got: ${lfm3Res.exceptionOrNull()}", lfm3Res.isSuccess)
        val lfm3Meta = lfm3Res.getOrThrow()
        assertEquals(3, lfm3Meta.version)
        assertEquals("lfm3", lfm3Meta.architecture)
        assertEquals("LFM3-1.7B-Uncensored", lfm3Meta.modelName)
        assertEquals(15, lfm3Meta.fileType)
        assertEquals(262144, lfm3Meta.contextLength)
        assertTrue("LFM3 must be supported by Llamatik 2.6.0", lfm3Meta.isSupportedByEmbeddedRuntime)

        val k2Bytes = buildSyntheticGgufV3(
            architecture = "k2-horizon",
            name = "K2-Horizon-0.9B-heretic",
            fileType = 15,
            contextLength = 131072
        )
        val k2Meta = GgufHeaderInspector.inspectBytes(k2Bytes).getOrThrow()
        assertEquals("k2-horizon", k2Meta.architecture)
        assertEquals(131072, k2Meta.contextLength)
        assertTrue("K2 Horizon must be supported by Llamatik 2.6.0", k2Meta.isSupportedByEmbeddedRuntime)

        // Check supported & unsupported architectures
        assertTrue(GgufHeaderInspector.isArchitectureSupported("lfm3"))
        assertTrue(GgufHeaderInspector.isArchitectureSupported("k2-horizon"))
        assertTrue(GgufHeaderInspector.isArchitectureSupported("k2_horizon"))
        assertTrue(GgufHeaderInspector.isArchitectureSupported("qwen3"))
        assertTrue(GgufHeaderInspector.isArchitectureSupported("llama"))
        assertFalse(GgufHeaderInspector.isArchitectureSupported("unknown_future_arch_v99"))
        assertFalse(GgufHeaderInspector.isArchitectureSupported(null))
    }

    @Test
    fun rejectsMalformedOrTruncatedGgufHeaders() {
        val badMagic = "NOTG00001111222233334444".toByteArray()
        assertTrue(GgufHeaderInspector.inspectBytes(badMagic).isFailure)

        val truncated = "GGUF".toByteArray()
        assertTrue(GgufHeaderInspector.inspectBytes(truncated).isFailure)

        val unsupportedArchBytes = buildSyntheticGgufV3(
            architecture = "unknown_future_arch",
            name = "Unsupported-Model",
            fileType = 15,
            contextLength = 8192
        )
        val parsed = GgufHeaderInspector.inspectBytes(unsupportedArchBytes).getOrThrow()
        assertEquals("unknown_future_arch", parsed.architecture)
        assertFalse(parsed.isSupportedByEmbeddedRuntime)
    }

    @Test
    fun formatsFastDirectPromptsAndSanitizesStreamingThinkAndStopTokens() {
        val msgs = listOf("system" to "Be brief.", "user" to "How much did I spend?")

        val k2Prompt = LocalModelManager.buildFastNativePrompt(
            arch = "k2-horizon",
            messages = msgs,
            applyNativeTemplate = { null }
        )
        assertTrue(k2Prompt.contains("<|ifm|im_start|>user\nHow much did I spend?<|ifm|im_end|>"))
        assertTrue(k2Prompt.endsWith("<ifm|think>\n</ifm|think>\n"))

        val lfm3Prompt = LocalModelManager.buildFastNativePrompt(
            arch = "lfm3",
            messages = msgs,
            applyNativeTemplate = { "<|im_start|>user\nHi<|im_end|>\n<|im_start|>assistant\n<think>" }
        )
        assertTrue(lfm3Prompt.endsWith("<think></think>\n"))

        val emitted = StringBuilder()
        var stopCalled = false
        val filter = StreamingTokenFilter(
            onEmit = { emitted.append(it) },
            onStopDetected = { stopCalled = true }
        )
        // Stream across awkward partial tag splits
        listOf("<ifm|", "think>internal ", "thought</ifm|", "think>\nYou spent ", "Rs 500.", "<|ifm|im_", "end|>ignored").forEach {
            filter.onDelta(it)
        }
        filter.finish()
        assertEquals("You spent Rs 500.", emitted.toString())
        assertTrue(stopCalled)
    }

    // --- 5. Direction-Aware & Always-Ask Merchant Rule Matching Tests ---

    @Test
    fun matchesMerchantRulesWithoutReverseSubstringFalsePositives() {
        val longRule = MerchantRuleEntity(
            id = 1,
            normalizedPattern = "ali raza transfer",
            displayMerchant = "Ali Raza",
            categoryId = "transfer_self",
            targetTxType = TxType.NON_EXPENSE
        )
        val shortRule = MerchantRuleEntity(
            id = 2,
            normalizedPattern = "ali",
            displayMerchant = "Ali",
            categoryId = "food",
            targetTxType = TxType.EXPENSE
        )

        // Regression test: input "ali" MUST NOT match rule "ali raza transfer"
        val matchOnlyLong = LedgerRepository.matchRuleForInput("ali", listOf(longRule))
        assertNull("Short input 'ali' must never reverse-match longer rule 'ali raza transfer'", matchOnlyLong)

        // Longer input containing full pattern prefers the more specific longest pattern
        val matchSpecific = LedgerRepository.matchRuleForInput(
            "RAAST ALI RAZA TRANSFER IBFT",
            listOf(shortRule, longRule)
        )
        assertEquals(longRule.id, matchSpecific?.id)
    }

    @Test
    fun respectsDirectionFilterAndAlwaysAskRules() {
        val debitRule = MerchantRuleEntity(
            id = 10,
            normalizedPattern = "acme corp",
            displayMerchant = "Acme Corp",
            categoryId = "shopping",
            targetTxType = TxType.EXPENSE,
            directionFilter = "DEBIT"
        )
        val creditRule = MerchantRuleEntity(
            id = 11,
            normalizedPattern = "acme corp",
            displayMerchant = "Acme Corp",
            categoryId = "salary",
            targetTxType = TxType.INCOME,
            directionFilter = "CREDIT"
        )
        val alwaysAskRule = MerchantRuleEntity(
            id = 12,
            normalizedPattern = "sara ahmed",
            displayMerchant = "Sara Ahmed",
            categoryId = "other",
            alwaysAsk = true
        )

        val debitMatch = LedgerRepository.matchRuleForInput("POS ACME CORP", listOf(debitRule, creditRule), "DEBIT")
        assertEquals(debitRule.id, debitMatch?.id)

        val creditMatch = LedgerRepository.matchRuleForInput("IBFT ACME CORP", listOf(debitRule, creditRule), "CREDIT")
        assertEquals(creditRule.id, creditMatch?.id)

        val wrongDir = LedgerRepository.matchRuleForInput("IBFT ACME CORP", listOf(debitRule), "CREDIT")
        assertNull("DEBIT-only rule must not match CREDIT transaction", wrongDir)

        val variableContact = LedgerRepository.matchRuleForInput("RAAST TO SARA AHMED", listOf(alwaysAskRule), "DEBIT")
        assertNotNull(variableContact)
        assertTrue(variableContact!!.alwaysAsk)
    }

    // --- 6. Streaming-Safe Markdown Block & Inline Parser Tests ---

    @Test
    fun parsesMarkdownBlocksAndInlineSpansSafelyIncludingUnclosedStream() {
        val md = """
            # Monthly Summary
            ## Highlights
            - Spent **${'$'}42** on *groceries* and ~~snacks~~
            1. Checked `food` category
            > Stay under budget
            ---
            ```json
            {"cap": 500}
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 1 && it.text == "Monthly Summary" })
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 2 && it.text == "Highlights" })
        assertTrue(blocks.any { it is MarkdownBlock.BulletItem })
        assertTrue(blocks.any { it is MarkdownBlock.OrderedItem && it.number == "1" })
        assertTrue(blocks.any { it is MarkdownBlock.Quote && it.text == "Stay under budget" })
        assertTrue(blocks.any { it is MarkdownBlock.Divider })
        val codeBlock = blocks.filterIsInstance<MarkdownBlock.CodeBlock>().firstOrNull()
        assertNotNull(codeBlock)
        assertEquals("json", codeBlock!!.language)
        assertTrue(codeBlock.code.contains("\"cap\""))

        val spans = parseInlineMarkdown("Spent **bold**, *ital*, ***both***, ~~old~~, `code`")
        assertTrue(spans.any { it == InlineMarkdownSpan.Bold("bold") })
        assertTrue(spans.any { it == InlineMarkdownSpan.Italic("ital") })
        assertTrue(spans.any { it == InlineMarkdownSpan.BoldItalic("both") })
        assertTrue(spans.any { it == InlineMarkdownSpan.Strikethrough("old") })
        assertTrue(spans.any { it == InlineMarkdownSpan.Code("code") })

        // Unclosed streaming tokens must never crash or lose text
        val streamingSpans = parseInlineMarkdown("Currently **streaming bold and `code")
        assertTrue(streamingSpans.isNotEmpty())
        val unclosedCode = parseMarkdownBlocks("```kotlin\nval x = 1")
        assertTrue(unclosedCode.single() is MarkdownBlock.CodeBlock)
    }

    // --- 7. Agent Undo Snapshot Serialization & JWT Expiry Helper Tests ---

    @Test
    fun roundTripsAgentUndoSnapshotsAccurately() {
        val tx = TransactionEntity(
            id = 42L,
            amountMinor = 1299L,
            type = TxType.EXPENSE,
            merchant = "Coffee House",
            rawDescription = "POS COFFEE HOUSE 123",
            note = "Morning latte",
            categoryId = "food",
            timestampMillis = 1_750_000_000_000L,
            source = TxSource.SMS,
            dedupeHash = "abc123",
            needsReview = true
        )
        val restoredTx = FinancialAgentEngine.deserializeTransaction(FinancialAgentEngine.serializeTransaction(tx))
        assertEquals(tx, restoredTx)

        val rule = MerchantRuleEntity(
            id = 7L,
            normalizedPattern = "sara ahmed",
            displayMerchant = "Sara Ahmed",
            categoryId = "other",
            targetTxType = TxType.NON_EXPENSE,
            directionFilter = "DEBIT",
            alwaysAsk = true,
            explanation = "Mixed purpose family contact",
            createdFrom = "AGENT",
            matchCount = 4,
            updatedAt = 1_750_000_000_000L
        )
        val restoredRule = FinancialAgentEngine.deserializeRule(FinancialAgentEngine.serializeRule(rule))
        assertEquals(rule, restoredRule)

        val sub = SubscriptionEntity(
            id = 9L,
            name = "Netflix",
            amountMinor = 1599L,
            billingCycle = SubscriptionCycle.MONTHLY,
            customCycleDays = 30,
            isFreeTrial = true,
            trialEndMillis = 1_760_000_000_000L,
            nextBillingMillis = 1_760_000_000_000L,
            remindDaysBefore = 3,
            status = SubscriptionStatus.ACTIVE,
            categoryId = "subscriptions",
            cancelUrl = "https://netflix.com/cancel",
            notes = "Cancel before renewal",
            autoDetected = false,
            lastNotifiedCycleMillis = 0L,
            createdAt = 1_750_000_000_000L
        )
        val restoredSub = FinancialAgentEngine.deserializeSubscription(FinancialAgentEngine.serializeSubscription(sub))
        assertEquals(sub, restoredSub)

        val listJson = JSONObject(FinancialAgentEngine.buildTxListUndoJson(listOf(tx)))
        assertEquals("RESTORE_TX_LIST", listJson.getString("undoType"))
        assertEquals(1, listJson.getJSONArray("items").length())

        val ruleAndTxsJson = JSONObject(
            FinancialAgentEngine.buildRuleAndTxsUndoJson(
                previousRule = rule,
                createdRulePattern = "sara ahmed",
                previousTxs = listOf(tx),
                createdMemoryId = 99L
            )
        )
        assertEquals("RESTORE_RULE_AND_TXS", ruleAndTxsJson.getString("undoType"))
        assertEquals("sara ahmed", ruleAndTxsJson.getString("createdRulePattern"))
        assertEquals(99L, ruleAndTxsJson.getLong("createdMemoryId"))
        assertEquals(true, ruleAndTxsJson.getJSONObject("previousRule").getBoolean("alwaysAsk"))

        // Proactive JWT expiry detection
        val nowSec = 1_800_000_000L
        val expiringJwt = makeFakeJwt(expSeconds = nowSec + 30L)
        val freshJwt = makeFakeJwt(expSeconds = nowSec + 3600L)
        assertTrue(ChatGptOAuthManager.isAccessTokenExpiringSoon(expiringJwt, bufferSeconds = 60L, nowEpochSeconds = nowSec))
        assertFalse(ChatGptOAuthManager.isAccessTokenExpiringSoon(freshJwt, bufferSeconds = 60L, nowEpochSeconds = nowSec))
    }

    // --- 8. Subscription Billing Advancement & Trial Reminder Window Tests ---

    @Test
    fun calculatesSubscriptionMonthlyBurnAdvancementAndReminderWindow() {
        val day = SubscriptionEntity.DAY_MS
        val baseNow = 1_770_000_000_000L

        val monthly = SubscriptionEntity(name = "Spotify", amountMinor = 1000L, billingCycle = SubscriptionCycle.MONTHLY, nextBillingMillis = baseNow + 10 * day)
        val yearly = SubscriptionEntity(name = "Prime", amountMinor = 12000L, billingCycle = SubscriptionCycle.YEARLY, nextBillingMillis = baseNow + 10 * day)
        val freeTrial = SubscriptionEntity(
            name = "Claude Pro",
            amountMinor = 2000L,
            billingCycle = SubscriptionCycle.MONTHLY,
            isFreeTrial = true,
            trialEndMillis = baseNow + 2 * day,
            nextBillingMillis = baseNow + 2 * day,
            remindDaysBefore = 3
        )
        val cancelled = monthly.copy(status = SubscriptionStatus.CANCELLED)

        assertEquals(1000L, monthly.normalizedMonthlyMinor())
        assertEquals(1000L, yearly.normalizedMonthlyMinor())
        assertEquals(0L, freeTrial.normalizedMonthlyMinor())
        assertEquals(0L, cancelled.normalizedMonthlyMinor())

        // Inside 3-day reminder window -> fires
        assertTrue(freeTrial.shouldFireReminder(baseNow))
        // Already notified for this cycle -> does not fire twice
        assertFalse(freeTrial.copy(lastNotifiedCycleMillis = freeTrial.effectiveTargetMillis()).shouldFireReminder(baseNow))
        // Farther away than remindDaysBefore -> does not fire yet
        assertFalse(monthly.copy(remindDaysBefore = 2).shouldFireReminder(baseNow))
        // Cancelled -> never fires
        assertFalse(freeTrial.copy(status = SubscriptionStatus.CANCELLED).shouldFireReminder(baseNow))

        // Overdue billing date advances strictly past baseNow
        val overdue = SubscriptionEntity(
            name = "Gym",
            amountMinor = 5000L,
            billingCycle = SubscriptionCycle.CUSTOM_DAYS,
            customCycleDays = 30,
            nextBillingMillis = baseNow - 65 * day
        )
        val advanced = overdue.advanceBillingPast(baseNow)
        assertTrue("Advanced billing ($advanced) must be strictly after now ($baseNow)", advanced > baseNow)
        assertTrue("Advanced billing should not overshoot by more than 1 cycle", advanced - baseNow <= 30 * day)
    }

    // --- 9. Exclusive LFM3/K2 Presets, Universal Filtering, Polymorphic Agent Tools & Workspace Reset Undo ---

    @Test
    fun shipsOnlyLfm3AndK2HorizonPresetsAndRetiresLegacyModels() {
        val ids = LibreSaveDatabase.defaultLocalModels.map { it.id }
        assertEquals(
            listOf(LibreSaveDatabase.MODEL_LFM3_ID, LibreSaveDatabase.MODEL_K2_ID),
            ids
        )
        assertTrue("Qwen3 preset must be retired", "qwen3_1_7b_uncensored_q4" in LibreSaveDatabase.legacyLocalModelIds)
        assertTrue("LFM2.5 preset must be retired", "lfm2_5_1_2b_uncensored_q4" in LibreSaveDatabase.legacyLocalModelIds)
    }

    @Test
    fun filtersTransactionsAcrossAllDimensionsAndRejectsEmptyFilter() {
        val t1 = TransactionEntity(
            id = 1L, amountMinor = 1500L, type = TxType.EXPENSE,
            merchant = "Coffee House", rawDescription = "POS COFFEE HOUSE",
            categoryId = "food", timestampMillis = 1_750_000_000_000L,
            source = TxSource.CSV, dedupeHash = "h1", needsReview = false
        )
        val t2 = TransactionEntity(
            id = 2L, amountMinor = 9000L, type = TxType.NON_EXPENSE,
            merchant = "Ali Raza", rawDescription = "RAAST ALI RAZA",
            categoryId = "transfer", timestampMillis = 1_755_000_000_000L,
            source = TxSource.SMS, dedupeHash = "h2", needsReview = true
        )
        val t3 = TransactionEntity(
            id = 3L, amountMinor = 50000L, type = TxType.INCOME,
            merchant = "Acme Payroll", rawDescription = "SALARY ACME",
            categoryId = "salary", timestampMillis = 1_760_000_000_000L,
            source = TxSource.PDF, dedupeHash = "h3", needsReview = false
        )
        val all = listOf(t1, t2, t3)

        // Safety: empty filter matches nothing
        assertTrue(LedgerRepository.filterTransactions(all, TransactionFilter()).isEmpty())
        assertEquals(3, LedgerRepository.filterTransactions(all, TransactionFilter(all = true)).size)
        assertEquals(listOf(t2), LedgerRepository.filterTransactions(all, TransactionFilter(pattern = "ali", source = TxSource.SMS)))
        assertEquals(listOf(t2), LedgerRepository.filterTransactions(all, TransactionFilter(needsReview = true)))
        assertEquals(listOf(t1, t2), LedgerRepository.filterTransactions(all, TransactionFilter(maxAmountMinor = 10000L)))
        assertEquals(listOf(t3), LedgerRepository.filterTransactions(all, TransactionFilter(type = TxType.INCOME, fromDateMillis = 1_758_000_000_000L)))
        assertEquals(listOf(t1, t3), LedgerRepository.filterTransactions(all, TransactionFilter(ids = setOf(1L, 3L))))
    }

    @Test
    fun stripsStreamingActionsDetectsDestructiveFlagsAndAutoBatchesMultipleBlocks() {
        val (partialClean, partialHasAction) = FinancialAgentEngine.stripActionBlocksForDisplay(
            "Sure, clearing your ledger now.\n<<<ACTION {\"actionType\":\"WORKSPACE_RESET\""
        )
        assertEquals("Sure, clearing your ledger now.", partialClean)
        assertTrue(partialHasAction)

        val (plainClean, plainHasAction) = FinancialAgentEngine.stripActionBlocksForDisplay("Your budget looks healthy.")
        assertEquals("Your budget looks healthy.", plainClean)
        assertFalse(plainHasAction)

        val resetJson = """{"actionType":"WORKSPACE_RESET","summary":"Clear ledger","payload":{"scope":"LEDGER_AND_LOGS"}}"""
        val addJson = """{"actionType":"TRANSACTIONS","summary":"Log coffee","payload":{"op":"ADD","merchant":"Cafe","amount":5}}"""
        val deleteJson = """{"actionType":"TRANSACTIONS","summary":"Delete SMS","payload":{"op":"DELETE","filter":{"source":"SMS"}}}"""
        assertTrue(FinancialAgentEngine.isDestructiveActionJson(resetJson))
        assertTrue(FinancialAgentEngine.isDestructiveActionJson(deleteJson))
        assertFalse(FinancialAgentEngine.isDestructiveActionJson(addJson))

        val ctx = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(ctx, LibreSaveDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepo = AppSettingsRepository(ctx)
            val repo = LedgerRepository(db, settingsRepo)
            val oauth = ChatGptOAuthManager(settingsRepo)
            val engine = FinancialAgentEngine(
                repo,
                settingsRepo,
                com.example.ai.AiProviderRouter(
                    repository = repo,
                    localModelManager = LocalModelManager(ctx, repo),
                    chatGptOAuthManager = oauth,
                    modelCatalogFetcher = com.example.ai.ModelCatalogFetcher(settingsRepo, oauth)
                )
            )

            val multiBlockResponse = """
                I'll clear your CSV rows and update your cap.
                <<<ACTION
                ```json
                {"actionType":"TRANSACTIONS","summary":"Delete CSV rows","payload":{"op":"DELETE","filter":{"source":"CSV"}}}
                ```
                >>>
                <<<ACTION
                {"actionType":"SETTINGS","summary":"Set cap to 3000","payload":{"monthlyCap":3000}}
                >>>
            """.trimIndent()
            val (cleanText, action) = engine.extractProposedAction(multiBlockResponse)
            assertEquals("I'll clear your CSV rows and update your cap.", cleanText)
            assertNotNull(action)
            assertEquals("BATCH", action!!.actionType)
            assertEquals(2, action.payload.getJSONArray("actions").length())
        } finally {
            db.close()
        }
    }

    @Test
    fun executesPolymorphicToolsAndWorkspaceResetWithFullOneTapUndo() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(ctx, LibreSaveDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val settingsRepo = AppSettingsRepository(ctx)
            val repo = LedgerRepository(db, settingsRepo)
            repo.ensureSeeded()
            val executor = AgentActionExecutor(
                repository = repo,
                settingsRepo = settingsRepo,
                onReclassifyUncategorized = { 0 }
            )

            // 1. Add transactions via polymorphic TRANSACTIONS/ADD
            val add1 = executor.execute(
                ProposedAgentAction(
                    actionType = "TRANSACTIONS",
                    summary = "Log Foodpanda",
                    payload = JSONObject(
                        """{"op":"ADD","merchant":"Foodpanda","amount":12.50,"type":"EXPENSE","categoryId":"food","date":"2026-06-01"}"""
                    )
                )
            ).getOrThrow()
            assertNotNull(add1.undoSnapshotJson)

            repo.addTransaction(
                amountMinor = 4500L, type = TxType.EXPENSE, merchant = "Uber Ride",
                categoryId = "other", source = TxSource.CSV, needsReview = true
            )
            repo.logRawAlert(
                RawAlertEntity(
                    sourceType = "SMS", sourceOrigin = "MEEZAN", title = "Meezan",
                    body = "PKR 45 debited", status = "IMPORTED"
                )
            )
            assertEquals(2, repo.getAllTransactionsOnce().size)
            assertEquals(1, repo.getAllRawAlertsOnce().size)

            // 2. Bulk update via TRANSACTIONS/UPDATE + filter, then undo
            val updateRes = executor.execute(
                ProposedAgentAction(
                    actionType = "TRANSACTIONS",
                    summary = "Categorize Uber as transport",
                    payload = JSONObject(
                        """{"op":"UPDATE","filter":{"pattern":"uber"},"set":{"categoryId":"transport","needsReview":false}}"""
                    )
                )
            ).getOrThrow()
            val uberAfter = repo.getAllTransactionsOnce().first { it.merchant == "Uber Ride" }
            assertEquals("transport", uberAfter.categoryId)
            assertFalse(uberAfter.needsReview)

            executor.undo(updateRes.undoSnapshotJson!!).getOrThrow()
            val uberReverted = repo.getAllTransactionsOnce().first { it.merchant == "Uber Ride" }
            assertEquals("other", uberReverted.categoryId)
            assertTrue(uberReverted.needsReview)

            // 3. Compound BATCH: create custom category + merchant rule + subscription
            val batchRes = executor.execute(
                ProposedAgentAction(
                    actionType = "BATCH",
                    summary = "Setup category, rule & trial",
                    payload = JSONObject().put(
                        "actions",
                        JSONArray()
                            .put(JSONObject("""{"actionType":"CATEGORIES","summary":"Add Pets","payload":{"op":"ADD","name":"Pets","type":"EXPENSE"}}"""))
                            .put(JSONObject("""{"actionType":"RULES","summary":"Save Uber rule","payload":{"target":"MERCHANT","op":"UPSERT","pattern":"uber","displayMerchant":"Uber","categoryId":"transport","txType":"EXPENSE"}}"""))
                            .put(JSONObject("""{"actionType":"SUBSCRIPTIONS","summary":"Add Netflix","payload":{"op":"ADD","name":"Netflix","amount":15.99,"billingCycle":"MONTHLY"}}"""))
                    )
                )
            ).getOrThrow()
            assertTrue(repo.getAllCategoriesOnce().any { it.name == "Pets" && !it.isDefault })
            assertEquals(1, repo.getAllRulesOnce().size)
            assertEquals(1, repo.getAllSubscriptionsOnce().size)

            // 4. WORKSPACE_RESET (LEDGER_AND_LOGS) wipes all transactions + alert logs while preserving rules & subs
            val resetLedgerRes = executor.execute(
                ProposedAgentAction(
                    actionType = "WORKSPACE_RESET",
                    summary = "Clear all ledger and alert logs",
                    payload = JSONObject("""{"scope":"LEDGER_AND_LOGS"}""")
                )
            ).getOrThrow()
            assertEquals(0, repo.getAllTransactionsOnce().size)
            assertEquals(0, repo.getAllRawAlertsOnce().size)
            assertEquals(1, repo.getAllRulesOnce().size)
            assertEquals(1, repo.getAllSubscriptionsOnce().size)

            // 5. 1-tap Undo restores ALL wiped transactions and alert logs!
            executor.undo(resetLedgerRes.undoSnapshotJson!!).getOrThrow()
            assertEquals(2, repo.getAllTransactionsOnce().size)
            assertEquals(1, repo.getAllRawAlertsOnce().size)

            // 6. FULL_FRESH_START wipes everything, and Undo restores everything!
            val fullResetRes = executor.execute(
                ProposedAgentAction(
                    actionType = "WORKSPACE_RESET",
                    summary = "Full fresh start",
                    payload = JSONObject("""{"scope":"FULL_FRESH_START"}""")
                )
            ).getOrThrow()
            assertEquals(0, repo.getAllTransactionsOnce().size)
            assertEquals(0, repo.getAllRawAlertsOnce().size)
            assertEquals(0, repo.getAllRulesOnce().size)
            assertEquals(0, repo.getAllSubscriptionsOnce().size)
            assertFalse(repo.getAllCategoriesOnce().any { !it.isDefault })

            executor.undo(fullResetRes.undoSnapshotJson!!).getOrThrow()
            assertEquals(2, repo.getAllTransactionsOnce().size)
            assertEquals(1, repo.getAllRawAlertsOnce().size)
            assertEquals(1, repo.getAllRulesOnce().size)
            assertEquals(1, repo.getAllSubscriptionsOnce().size)
            assertTrue(repo.getAllCategoriesOnce().any { it.name == "Pets" && !it.isDefault })

            // 7. Undo the earlier BATCH cleanly removes category, rule & subscription
            executor.undo(batchRes.undoSnapshotJson!!).getOrThrow()
            assertEquals(0, repo.getAllRulesOnce().size)
            assertEquals(0, repo.getAllSubscriptionsOnce().size)
            assertFalse(repo.getAllCategoriesOnce().any { it.name == "Pets" })
        } finally {
            db.close()
        }
    }

    // --- Helpers ---

    private fun buildSyntheticGgufV3(
        architecture: String,
        name: String,
        fileType: Int,
        contextLength: Int
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeU32(v: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        fun writeU64(v: Long) {
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        }
        fun writeStr(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeU64(bytes.size.toLong())
            out.write(bytes)
        }
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        writeU32(3) // version 3
        writeU64(0L) // tensor count
        writeU64(4L) // kv count

        // 1. general.architecture (STRING = 8)
        writeStr("general.architecture")
        writeU32(8)
        writeStr(architecture)

        // 2. general.name (STRING = 8)
        writeStr("general.name")
        writeU32(8)
        writeStr(name)

        // 3. general.file_type (UINT32 = 4)
        writeStr("general.file_type")
        writeU32(4)
        writeU32(fileType)

        // 4. <arch>.context_length (UINT32 = 4)
        writeStr("$architecture.context_length")
        writeU32(4)
        writeU32(contextLength)

        return out.toByteArray()
    }

    private fun makeFakeJwt(expSeconds: Long): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"RS256"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":$expSeconds}""".toByteArray())
        return "$header.$payload.sig"
    }
}
