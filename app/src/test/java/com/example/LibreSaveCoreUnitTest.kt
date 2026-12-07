package com.example

import com.example.capture.BankAlertParser
import com.example.data.model.TxType
import com.example.parser.StatementParser
import com.example.updater.VersionComparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
