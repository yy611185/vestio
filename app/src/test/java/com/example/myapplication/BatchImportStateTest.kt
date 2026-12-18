package com.example.myapplication

import com.example.myapplication.data.*
import com.example.myapplication.ui.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class BatchImportStateTest {
    private fun samplePreview(
        previewId: String? = "tok-1",
        canCommit: Boolean = true,
        skipDuplicates: Boolean = false,
        errorRows: Int = 0
    ) = ImportPreview(
        previewId = previewId,
        canCommit = canCommit,
        skipDuplicates = skipDuplicates,
        summary = ImportSummary(
            totalRows = 1,
            validRows = 1 - errorRows,
            importableRows = if (errorRows == 0) 1 else 0,
            errorRows = errorRows,
            duplicateRows = 0,
            warningRows = 0,
            newAccountCount = 0,
            newProductCount = 0
        ),
        newAccounts = emptyList(),
        newProducts = emptyList(),
        rows = listOf(
            ImportRow(
                rowNumber = 2,
                date = "2026-10-01",
                platform = "IBKR",
                accountName = "主账户",
                kind = "us_stock",
                productCode = "AAPL",
                productName = "苹果",
                tradeKind = "buy",
                summary = "份额 10 · 单价 200",
                status = if (errorRows > 0) "error" else "ok",
                isDuplicate = false,
                willSkip = false,
                warnings = emptyList(),
                errors = if (errorRows > 0) listOf("卖出份额超过可用持仓") else emptyList()
            )
        )
    )

    @Test
    fun excelValidationMatchesBackendStrictXlsxContract() {
        val validZip = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, -1)
        assertNull(validateImportExcel("交易记录.xlsx", validZip))
        assertNull(validateImportExcel("TRADES.XLSX", validZip))

        // Arbitrary .zip with PK header must be rejected because backend requires .xlsx
        assertNotNull(validateImportExcel("archive.zip", validZip))
        assertNotNull(validateImportExcel("doc.docx", validZip))
        assertNotNull(validateImportExcel("notes.txt", validZip))
        // Renamed non-zip .xlsx must be rejected
        assertNotNull(validateImportExcel("fake.xlsx", "not-a-zip".toByteArray()))
        assertNotNull(validateImportExcel("empty.xlsx", ByteArray(0)))
        assertNotNull(validateImportExcel("huge.xlsx", ByteArray(MAX_IMPORT_BYTES + 1) { 'P'.code.toByte() }))
    }

    @Test
    fun defaultOptionsAndAtomicFileSwitchNeverLeaveStalePreview() {
        val session = BatchImportSession()
        assertFalse(session.skipDuplicates)
        assertNull(session.selectedFile)
        assertNull(session.preview)
        assertFalse(session.canCommitCurrentSelection())

        val validBytes = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)
        val firstOutcome = executeLoadAndPreview(
            loadFile = { SelectedImportFile("first.xlsx", validBytes) },
            requestPreview = { _, skip ->
                assertFalse(skip)
                samplePreview(previewId = "tok-first", skipDuplicates = skip)
            },
            skipDuplicates = session.skipDuplicates
        )
        session.applyLoadAndPreview(firstOutcome) { fail("unexpected error: $it") }
        assertEquals("first.xlsx", session.selectedFile?.name)
        assertEquals("tok-first", session.preview?.previewId)
        assertTrue(session.canCommitCurrentSelection())

        // Toggling skipDuplicates clears stale preview immediately so mismatched option cannot be committed
        session.beginSkipToggle(true)
        assertTrue(session.skipDuplicates)
        assertNull(session.preview)
        assertFalse(session.canCommitCurrentSelection())

        // Even if an old preview with skipDuplicates=false were present, mismatch blocks commit
        session.preview = samplePreview(previewId = "tok-old", skipDuplicates = false)
        assertFalse(session.canCommitCurrentSelection())

        // Switching to a second file whose preview fails must atomically clear the stale preview
        var capturedError: String? = null
        val secondOutcome = executeLoadAndPreview(
            loadFile = { SelectedImportFile("broken.xlsx", validBytes) },
            requestPreview = { _, _ -> throw LedgerHttpException(422, "工作簿表头不匹配") },
            skipDuplicates = session.skipDuplicates
        )
        session.applyLoadAndPreview(secondOutcome) { capturedError = it.message }
        assertEquals("broken.xlsx", session.selectedFile?.name)
        assertNull(session.preview)
        assertEquals("工作簿表头不匹配", capturedError)
    }

    @Test
    fun uncertainErrorsAnd504Then401KeepPreviewIdAndRetryLock() {
        val session = BatchImportSession()
        val file = SelectedImportFile("batch.xlsx", byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4))
        session.selectedFile = file
        session.skipDuplicates = true
        session.applyPreviewOnly(samplePreview(previewId = "tok-retry", skipDuplicates = true))
        assertTrue(session.canCommitCurrentSelection())

        // Pre-locking before network call ensures interruption never unlocks re-preview
        session.beginCommit()
        assertTrue(session.commitUncertain)
        session.beginSkipToggle(false)
        assertTrue(session.skipDuplicates) // Locked while commitUncertain is true

        listOf(
            SocketTimeoutException("timeout"),
            IOException("connection reset"),
            LedgerHttpException(408, "Request Timeout"),
            LedgerHttpException(502, "Bad Gateway"),
            LedgerHttpException(503, "Service Unavailable"),
            LedgerHttpException(504, "Gateway Timeout")
        ).forEach { uncertain ->
            assertTrue(isUncertainImportError(uncertain))
            var seen: Exception? = null
            session.applyCommitFailure(uncertain) { seen = it }
            assertSame(uncertain, seen)
            assertTrue("Expected commitUncertain for $uncertain", session.commitUncertain)
            assertFalse(session.previewExpired)
            assertEquals("tok-retry", session.preview?.previewId)
            assertEquals(file, session.selectedFile)
            assertTrue(session.skipDuplicates)
        }

        // Retrying after 504 and hitting 401, 403, or 524 MUST keep commitUncertain locked
        listOf(
            LedgerHttpException(401, "请登录"),
            LedgerHttpException(403, "无权限"),
            LedgerHttpException(524, "Origin Time-out")
        ).forEach { nonDefinite ->
            assertTrue(isUncertainImportError(nonDefinite))
            var seen: Exception? = null
            session.applyCommitFailure(nonDefinite) { seen = it }
            assertEquals(nonDefinite.status, (seen as LedgerHttpException).status)
            assertTrue("Expected lock retained on HTTP ${nonDefinite.status}", session.commitUncertain)
            assertEquals("tok-retry", session.preview?.previewId)
            assertTrue(session.canCommitCurrentSelection())
        }

        // 409 proves batch did not commit / expired -> unlocks re-preview
        session.applyCommitFailure(LedgerHttpException(409, "预览已过期")) {}
        assertFalse(session.commitUncertain)
        assertTrue(session.previewExpired)
        assertFalse(session.canCommitCurrentSelection())

        // 422 structured preview refreshes rows and clears uncertain lock
        val raw422 = """{"detail":{
            "can_commit":false,"skip_duplicates":true,
            "summary":{"total_rows":1,"valid_rows":0,"importable_rows":0,"error_rows":1,"duplicate_rows":0,"warning_rows":0,"new_account_count":0,"new_product_count":0},
            "new_accounts":[],"new_products":[],
            "rows":[{"row_number":2,"date":"2026-10-01","platform":"IBKR","account_name":"主账户","kind":"us_stock","product_code":"AAPL","product_name":"苹果","trade_kind":"sell","summary":"份额 99","status":"error","is_duplicate":false,"will_skip":false,"warnings":[],"errors":["卖出份额超过可用持仓"]}]
        }}"""
        session.applyCommitFailure(LedgerHttpException(422, "预检未通过", raw422)) {}
        assertFalse(session.commitUncertain)
        assertEquals(1, session.preview?.summary?.errorRows)
        assertEquals(RowFilter.Errors, session.filter)
    }

    @Test
    fun flowStoreSurvivesRotationPreservesRequestIdAndCleansNormalPreviews() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = LedgerFlowStore(scope)
            store.bindSession("https://a.example|alice")

            // Activity recreation preserves TradeEditor route and exact requestId
            val ledger1 = LedgerContext("默认账本", 1, "owner")
            val ledger2 = LedgerContext("美股专户", 2, "owner")
            val ledger2ReadOnly = LedgerContext("美股专户", 2, "viewer")
            val tradeRoute = AddRoute.Trade(Editor(), fromHub = true)
            store.openAddRoute(tradeRoute, ledger1.ledgerId)
            store.bindSession("https://a.example|alice")
            val restoredTrade = store.resolveActiveAddRoute(ledger1, canRecord = true) as AddRoute.Trade
            assertEquals(tradeRoute.request.requestId, restoredTrade.request.requestId)

            // Non-default ledger 401 re-login preserves selectedLedger=2 and binds BatchImport strictly to ledger 2
            store.switchTo(ledger2, ledger1.ledgerId)
            assertEquals(2, store.selectedLedger)
            assertTrue(store.selectedExplicitly)
            store.openAddRoute(AddRoute.BatchImport(fromHub = true), ledger2.ledgerId)
            val uncertain = store.importSession(2)
            uncertain.selectedFile = SelectedImportFile("pending.xlsx", byteArrayOf('P'.code.toByte(), 'K'.code.toByte()))
            uncertain.applyPreviewOnly(samplePreview(previewId = "tok-pending"))
            uncertain.beginCommit()

            // Re-binding same session after 401 re-login restores ledger 2 & route, and never mounts on ledger 1 or viewer
            store.bindSession("https://a.example|alice")
            assertEquals(2, store.selectedLedger)
            assertTrue(store.resolveActiveAddRoute(ledger2, canRecord = true) is AddRoute.BatchImport)
            assertNull(store.resolveActiveAddRoute(ledger1, canRecord = true))
            assertNull(store.resolveActiveAddRoute(ledger2ReadOnly, canRecord = false))

            // Normal uncommitted preview is cleared on exit, while uncertain batch stays preserved
            val normal = store.importSession(10)
            normal.selectedFile = SelectedImportFile("normal.xlsx", byteArrayOf('P'.code.toByte(), 'K'.code.toByte()))
            normal.applyPreviewOnly(samplePreview(previewId = "tok-normal"))
            store.clearImportSessionIfNotUncertain(10)
            assertNull(store.importSession(10).selectedFile)

            store.clearImportSessionIfNotUncertain(2)
            assertTrue(store.hasUncertainImport(2))
            assertEquals("tok-pending", store.importSession(2).preview?.previewId)

            // Rotation-safe switchTo updates ViewModel state directly and clears route + selectedProduct
            store.selectedProduct = 99
            store.switchTo(ledger1, 2)
            assertEquals(1, store.selectedLedger)
            assertNull(store.selectedProduct)
            assertNull(store.addRoute)
            assertTrue(store.hasUncertainImport(2))

            // Switching account clears all prior routes, selectedLedger, and sessions
            store.bindSession("https://a.example|bob")
            assertNull(store.selectedLedger)
            assertFalse(store.selectedExplicitly)
            assertNull(store.addRoute)
            assertFalse(store.hasUncertainImport(2))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun privacyModeMasksImportRowSummary() {
        assertEquals("份额 10 · 单价 200", formatImportRowSummary("份额 10 · 单价 200", hidden = false))
        assertEquals("****", formatImportRowSummary("份额 10 · 单价 200", hidden = true))
        assertEquals("", formatImportRowSummary("", hidden = true))
    }

    @Test
    fun fundsDraftPersistsRequestIdAcrossRotationAndClearsOnSaveOrAccountSwitch() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = LedgerFlowStore(scope)
            store.bindSession("https://a.example|alice")
            val first = store.fundsDraft(1, checking = false, defaultKind = "deposit", defaultAccountId = 10, defaultDate = "2026-12-18")
            first.amount = "5000"
            first.note = "补录入金"
            val sameSession = store.fundsDraft(1, checking = false, defaultKind = "deposit", defaultAccountId = 10, defaultDate = "2026-12-18")
            assertEquals(first.requestId, sameSession.requestId)
            assertEquals("5000", sameSession.amount)

            val checkDraft = store.fundsDraft(1, checking = true, defaultKind = "cash", defaultAccountId = 10, defaultDate = "2026-12-18")
            assertNotEquals(first.requestId, checkDraft.requestId)

            store.clearFundsDraft(1, checking = false)
            val afterClear = store.fundsDraft(1, checking = false, defaultKind = "deposit", defaultAccountId = 10, defaultDate = "2026-12-18")
            assertNotEquals(first.requestId, afterClear.requestId)
            assertEquals("", afterClear.amount)

            store.bindSession("https://a.example|bob")
            val afterSwitch = store.fundsDraft(1, checking = true, defaultKind = "cash", defaultAccountId = 10, defaultDate = "2026-12-18")
            assertNotEquals(checkDraft.requestId, afterSwitch.requestId)
        } finally {
            scope.cancel()
        }
    }
}
