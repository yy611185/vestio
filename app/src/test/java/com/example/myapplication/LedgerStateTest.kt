package com.example.myapplication

import androidx.compose.ui.graphics.Color
import com.example.myapplication.data.*
import com.example.myapplication.ui.displayedRateSign
import com.example.myapplication.ui.formatTradeNote
import com.example.myapplication.ui.hasCashSummary
import com.example.myapplication.ui.history
import com.example.myapplication.ui.valuationAlerts
import com.example.myapplication.ui.normalizeDismissedAlerts
import com.example.myapplication.ui.historyFields
import com.example.myapplication.ui.resolveFundsDraftAccount
import com.example.myapplication.ui.STATUS_PREVIEW_LIMIT
import com.example.myapplication.ui.SettingsCategory
import com.example.myapplication.ui.StatusScope
import com.example.myapplication.ui.resolveExportAccountState
import com.example.myapplication.ui.resolveInitialServerAddress
import com.example.myapplication.ui.settingsCapabilities
import com.example.myapplication.ui.shouldPromptInitialConnection
import com.example.myapplication.ui.visibleStatusRows
import com.example.myapplication.ui.tradeKindColors
import com.example.myapplication.ui.theme.ledgerColors
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.util.zip.ZipInputStream

class LedgerStateTest {
    @Test fun rateBadgeUsesRoundedSignWithGrouping() {
        for ((value, sign) in listOf("1000.01" to 1, "-1000" to -1, "-0.004" to 0, "0.005" to 1)) {
            assertEquals(sign, displayedRateSign(formatAmount(value, false, signed = true) + "%"))
        }
    }

    @Test fun groupedDecimalInputsPreservePrecision() {
        val value = "123,456,789,012,345,678,901,234,567,890.123456789012345678901234"
        assertEquals(value.replace(",", ""), exactDecimal(normalizeDecimalText(value))?.toPlainString())
        assertEquals("-1234567.80", normalizeDecimalText("-1，234，567.80"))
        assertEquals("1234", normalizeDecimalText("1 234"))
        for (bad in listOf("12,34", "1 2", "1.234,56", "1,234 567", ",", value + "5")) {
            assertNull(exactDecimal(normalizeDecimalText(bad)))
        }
        assertNull(exactDecimal("1,234"))
    }

    private val owner = LedgerContext("我的账本", 1, "owner")
    private val viewer = LedgerContext("配偶账本", 2, "viewer")
    private val family = LedgerContext("家庭总览", null, "viewer")

    @Test fun valuationAccessAndWireFormat() {
        val demo = DemoLedgerRepository("2026-12-12")
        val complete = demo.requestValuation(owner)
        assertEquals("completed", complete.status)
        assertEquals(complete, demo.valuationStatus(owner, complete.id))
        val requests = mutableListOf<String>()
        val remote = RemoteLedgerRepository(LedgerApi { method, path, _ ->
            requests.add("$method $path")
            val status = if (method == "POST") "queued" else "completed"
            """{"id":9,"status":"$status","message":"估值","targets_total":4,
                "updated_count":2,"missing_count":1,"history_fx_count":3}""".toByteArray()
        })
        assertEquals("queued", remote.requestValuation(owner).status)
        assertEquals(ValuationJob(9, "completed", "估值", 4, 2, 1, 3), remote.valuationStatus(owner, 9))
        for (repo in listOf(demo, remote)) for (context in listOf(viewer, family)) {
            assertThrows(IllegalArgumentException::class.java) { repo.requestValuation(context) }
            assertThrows(IllegalArgumentException::class.java) { repo.valuationStatus(context, 9) }
        }
        assertEquals(listOf("POST /api/v1/ledgers/1/valuations", "GET /api/v1/ledgers/1/valuations/9"), requests)
    }

    @Test fun valuationAlertsAreScopedSortedAndDeduplicated() {
        val apple = DemoLedgerRepository("2026-12-12").portfolio(owner).positions.first { it.code == "AAPL" }
        val account = apple.accounts.first()
        val valid = account.valuation.copy(status = "fresh")
        val stale = account.fx.copy(status = "stale_fallback", business_date = "2026-12-11")
        val missing = valid.copy(status = "pending_valuation", value = null)
        val old = account.copy(valuation = valid, fx = stale)
        val positions = listOf(
            apple.copy(accounts = listOf(old, old)),
            apple.copy(product_id = 99, accounts = listOf(old.copy(valuation = missing))),
            apple.copy(product_id = 100, accounts = listOf(old.copy(fx = valid)))
        )
        val alerts = valuationAlerts(positions, 1, emptySet()).visible
        assertEquals(2, alerts.size)
        assertTrue(alerts.first().pending)
        assertEquals("USD/CNY 汇率 · 沿用 12-11", alerts.last().reasons.single().text)
        val ignored = alerts.map { it.key }.toSet()
        assertEquals(listOf(alerts.last()), valuationAlerts(positions, 1, setOf(alerts.first().key)).visible)
        assertTrue(valuationAlerts(positions, 1, ignored).visible.isEmpty())
        assertEquals(2, valuationAlerts(positions, null, ignored).visible.size)
        assertTrue(valuationAlerts(positions, 11, ignored).ignored.isEmpty())
        val changed = old.copy(valuation = missing, fx = stale.copy(business_date = "2026-12-12"))
        val refreshed = listOf(apple.copy(accounts = listOf(changed)), positions[1].copy(accounts = listOf(old.copy(fx = valid))))
        val hidden = valuationAlerts(refreshed, 1, ignored)
        assertTrue(hidden.visible.isEmpty())
        assertEquals(2, hidden.ignored.size)
        assertTrue(hidden.ignored.first().pending)
        assertTrue(hidden.ignored.last().reasons.isEmpty())
        val restored = valuationAlerts(refreshed, 1, ignored - hidden.ignored.first().key)
        assertEquals(listOf(hidden.ignored.first()), restored.visible)
        assertEquals(listOf(hidden.ignored.last()), restored.ignored)
        val closed = valuationAlerts(emptyList(), 1, ignored, listOf(apple)).ignored.single { it.position != null }
        assertEquals(apple, closed.position)
        assertFalse(closed.held)
        assertTrue(closed.reasons.isEmpty())
    }

    @Test fun legacyAlertKeysMigrateAndRemainRestorableAfterClosingPositions() {
        val keys = normalizeDismissedAlerts(setOf(
            "1|12|估值:stale_fallback:2026-12-11", "1|12|估值:pending_valuation:null",
            "1|15", "null|12|USD/CNY 汇率:stale_fallback:2026-12-12", "11|12", "invalid"
        ))
        assertEquals(setOf("1|12", "1|15", "null|12", "11|12"), keys)
        assertEquals(keys, normalizeDismissedAlerts(keys))
        val closed = valuationAlerts(emptyList(), 1, keys)
        assertTrue(closed.visible.isEmpty())
        assertEquals(setOf("1|12", "1|15"), closed.ignored.map { it.key }.toSet())
        val restored = keys - closed.ignored.map { it.key }.toSet()
        assertEquals(setOf("null|12", "11|12"), restored)
        assertEquals("null|12", valuationAlerts(emptyList(), null, restored).ignored.single().key)
    }

    @Test fun hongKongHistory() {
        val repo = DemoLedgerRepository("2026-12-12")
        val input = ProductInput("HK", "0700.HK", "腾讯", AssetKind.hk_stock, "HKD")
        val hk = repo.addProduct(owner, input)
        assertEquals("00700", hk.code)
        assertEquals(hk, repo.addProduct(owner, input.copy(code = "00700")))
        repo.save(owner, TradeInput(1, hk.id, repo.today, TradeKind.buy, "2", "100"))
        repo.save(owner, TradeInput(1, hk.id, repo.today, TradeKind.split, ratio = "2"))
        val position = repo.portfolio(owner).positions.single { it.code == hk.code }
        assertEquals(2, position.history(repo.trades(owner)).size)
        assertEquals("HK$100.00", formatAmount("100", false, "HKD"))
        assertEquals("0.9250", repo.previewFx("HKD", repo.today))
    }

    @Test fun historyUsesPositionAccountsAndPreservesOriginalValues() {
        val repo = DemoLedgerRepository("2026-12-12")
        val apple = repo.portfolio(owner).positions.first { it.code == "AAPL" }
        val history = apple.history(repo.trades(owner))
        assertEquals(listOf(TradeKind.sell, TradeKind.dividend, TradeKind.buy, TradeKind.opening, TradeKind.opening),
            history.map { it.first.input.kind })
        assertEquals(listOf(2, 1, 1, 2, 1), history.map { it.second.account_id })
        val sale = history.first().first
        assertEquals("USD", sale.currency)
        assertEquals("1.00", sale.historyFields(false).toMap()["费用 / 税费"])
        assertTrue(sale.historyFields(true).all { it.second == "****" })
        val fund = repo.portfolio(viewer).positions.single()
        assertEquals(listOf(5), fund.history(repo.trades(family)).map { it.second.account_id })
    }

    @Test fun themeSwapsBothForegroundAndBackgroundInEachMode() {
        listOf(false, true).forEach { dark ->
            val redUp = ledgerColors(dark, true)
            val greenUp = ledgerColors(dark, false)
            assertEquals(redUp.pnlPositive, greenUp.pnlNegative)
            assertEquals(redUp.pnlNegative, greenUp.pnlPositive)
            assertEquals(redUp.pnlPositiveBg, greenUp.pnlNegativeBg)
            assertEquals(redUp.pnlNegativeBg, greenUp.pnlPositiveBg)
            assertEquals(redUp.warn, greenUp.warn)
            assertEquals(redUp.infoBg, greenUp.infoBg)
            TradeKind.entries.forEach { kind ->
                val badge = tradeKindColors(kind, redUp)
                assertEquals(badge, tradeKindColors(kind, greenUp))
                assertFalse(badge.first in listOf(redUp.pnlPositive, redUp.pnlNegative))
            }
        }
        assertEquals(Color(0xFF117358), ledgerColors(false, true).pnlNegative)
        assertEquals(Color(0xFF45B98B), ledgerColors(true, true).pnlNegative)
        assertEquals(Color(0xFFE9E8E2), ledgerColors(false, true).heroDivider)
        assertEquals(Color(0xFF383832), ledgerColors(true, true).heroDivider)
        assertEquals(Color(0xFFB33E2D), ledgerColors(false, true).pnlPositive)
        assertEquals(Color(0xFFF0706A), ledgerColors(true, true).pnlPositive)
    }

    @Test fun onlyOwnerSeesMutatingAndExportActions() {
        LedgerAction.entries.forEach {
            assertTrue(owner.permits(it))
            assertFalse(viewer.permits(it))
            assertFalse(family.permits(it))
            assertFalse(family.copy(role = "owner").permits(it))
        }
    }

    @Test fun maskingShieldsValuesAndPreservesMissingValuation() {
        assertEquals("****", formatAmount("1234.567", true, "USD", signed = true))
        assertEquals("****", formatQuantity("0.000000000000000012", true))
        assertEquals("0.000000000000000012", formatQuantity("0.000000000000000012", false))
        assertEquals("-¥1,234.57", formatAmount("-1234.567", false, "CNY", signed = true))
        assertEquals("7.2480", formatAmount("7.248", false, digits = 4))
        assertEquals("待估值", formatAmount(null, true, "CNY"))
        assertEquals("****", formatAmount("7.2480", true, digits = 4))
        assertEquals("备注：****", formatTradeNote("加仓 5000 美元", true))
        assertEquals("备注：加仓 5000 美元", formatTradeNote("加仓 5000 美元", false))

        val demoPortfolio = DemoLedgerRepository("2026-12-12").portfolio(owner)
        assertFalse(hasCashSummary(demoPortfolio, remote = false))
        assertTrue(hasCashSummary(demoPortfolio, remote = true))
        assertFalse(hasCashSummary(demoPortfolio.copy(totals = demoPortfolio.totals.copy(cash = "0", cashIncome = "0", netAssets = "100")), remote = true))
        assertTrue(hasCashSummary(demoPortfolio.copy(totals = demoPortfolio.totals.copy(cash = "100", cashIncome = "0", netAssets = "200")), remote = true))
        assertTrue(hasCashSummary(demoPortfolio.copy(totals = demoPortfolio.totals.copy(cash = null, cashIncome = "0", netAssets = null)), remote = true))

        val activeAccounts = listOf(Account(2, 1, "IBKR", "IBKR"), Account(3, 1, "支付宝", "支付宝"))
        assertNull(resolveFundsDraftAccount(1, activeAccounts))
        assertEquals(2, resolveFundsDraftAccount(2, activeAccounts)?.id)
    }

    @Test fun decimalInputMatchesBackendPrecisionLimits() {
        val exact = "123456789012345678901234567890.123456789012345678901234"
        assertEquals(BigDecimal(exact), exactDecimal(exact))
        listOf("1e-7", "+1", ".5", "1.", "NaN", "1,000", "1 ".repeat(3),
            "1$exact", "${exact}5").forEach { assertNull(it, exactDecimal(it)) }
        val today = "2026-12-09"
        val input = TradeInput(1, 1, today, TradeKind.buy, "0.000000000000000001", "2")
        assertNull(input.validationError(today))
        assertNotNull(input.copy(quantity = "0").validationError(today))
        assertNotNull(input.copy(ratio = "2").validationError(today))
        assertNotNull(input.copy(date = "2026-02-30").validationError(today))
        assertNotNull(input.copy(date = "2027-01-01").validationError(today))
        val dividend = TradeInput(1, 1, today, TradeKind.dividend, amount = "1", fee = "2")
        assertNotNull(dividend.validationError(today))
        assertNull(TradeInput(3, 4, today, TradeKind.money_update, balance = "5",
            income = "-0.12", income_mode = "incremental").validationError(today))
    }

    @Test fun valuationFallbackRetainsProvenanceAndPendingIsExcludedFromKnownTotal() {
        val portfolio = DemoLedgerRepository("2026-12-09").portfolio(owner)
        val fallback = portfolio.positions.first { it.code == "000179" }.accounts.single().valuation
        assertEquals("stale_fallback", fallback.status)
        assertEquals("2026-12-05", fallback.business_date)
        assertNotNull(fallback.fetched_at)
        val missing = portfolio.positions.first { it.code == "270048" }.accounts.single()
        assertEquals("pending_valuation", missing.valuation.status)
        assertNull(missing.metrics.market_value_cny)
        assertNull(portfolio.totals.market_value_cny)
        assertTrue(portfolio.totals.known_market_value_cny.toBigDecimal().signum() > 0)
    }

    @Test fun newTradeReplaysSplitDividendReinvestmentAndMoneyUpdate() {
        val repository = DemoLedgerRepository("2026-12-09")
        val day = repository.today
        repository.save(owner, TradeInput(1, 1, day, TradeKind.split, ratio = "2"))
        val apple = repository.portfolio(owner).positions.first { it.code == "AAPL" }.accounts.first()
        assertEquals("130", apple.metrics.quantity)
        assertEquals("12151.25", apple.metrics.cost)
        repository.save(owner, TradeInput(1, 1, day, TradeKind.dividend, amount = "5", fee = "1"))
        assertEquals("27.4", repository.portfolio(owner).positions.first { it.code == "AAPL" }.metrics.dividends)
        repository.save(owner, TradeInput(3, 2, day, TradeKind.reinvest, quantity = "0.000000000000000001", amount = "2"))
        val fund = repository.portfolio(owner).positions.first { it.code == "270002" }.accounts.single()
        assertEquals("50055.052600000000000001", fund.metrics.quantity)
        assertEquals("2", fund.reinvestments.last().amount)
        repository.save(owner, TradeInput(3, 4, day, TradeKind.money_update, balance = "86600",
            income = "-0.25", income_mode = "incremental"))
        val money = repository.portfolio(owner).positions.first { it.code == "000198" }.accounts.single()
        assertEquals("86600", money.metrics.market_value_cny)
        assertEquals("156.5", money.money_income)
    }

    @Test fun demoUsesFifoBusinessFxAndRollsBackFailedCorrection() {
        val repository = DemoLedgerRepository("2026-12-09")
        val apple = repository.portfolio(owner).positions.first { it.code == "AAPL" }
        assertEquals(2, apple.accounts.size)
        val ibkr = apple.accounts.first { it.account_id == 2 }
        assertEquals("85", ibkr.lots.single().quantity)
        assertEquals("434", ibkr.metrics.realized)
        val sale = repository.trades(owner).first { it.input.kind == TradeKind.sell }
        val expectedCny = BigDecimal("3209") * BigDecimal("7.2110") - BigDecimal("2775") * BigDecimal("7.1860")
        assertEquals(0, expectedCny.compareTo(sale.realized_cny!!.toBigDecimal()))
        assertThrows(IllegalArgumentException::class.java) {
            repository.save(owner, sale.input.copy(quantity = "101"), sale.id)
        }
        assertEquals(sale, repository.trades(owner).first { it.id == sale.id })
        repository.save(owner, sale.input.copy(quantity = "12"), sale.id)
        assertEquals("88", repository.portfolio(owner).positions.first { it.code == "AAPL" }
            .accounts.first { it.account_id == 2 }.lots.single().quantity)
    }

    @Test fun familyAndViewerStayReadOnlyAndUseSeparateLedgerScopes() {
        val repository = DemoLedgerRepository("2026-12-09")
        assertEquals(listOf(1, 2), repository.portfolio(family).ledger_ids)
        assertEquals(listOf(2), repository.portfolio(viewer).ledger_ids)
        assertEquals("viewer", repository.portfolio(family).role)
        assertTrue(repository.trades(viewer).all { it.input.account_id == 5 })
        assertThrows(IllegalArgumentException::class.java) { repository.invite(viewer) }
        assertThrows(IllegalArgumentException::class.java) { repository.invite(viewer.copy(role = "owner")) }
        assertThrows(IllegalArgumentException::class.java) { repository.revoke(family, 2) }
        assertThrows(IllegalArgumentException::class.java) {
            repository.export(family, ExportFilter(null, null, null, ExportFormat.Csv))
        }
        assertThrows(IllegalArgumentException::class.java) {
            repository.save(viewer, TradeInput(5, 2, "2026-12-09", TradeKind.buy, "1", "1"))
        }
    }

    @Test fun exportsHonorAccountAndInclusiveDatesAndExcelHasTwoSheets() {
        val repository = DemoLedgerRepository("2026-12-09")
        val filter = ExportFilter(2, "2026-11-25", "2026-11-25", ExportFormat.Csv)
        val csv = repository.export(owner, filter).decodeToString()
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("2026-11-25"))
        assertFalse(csv.contains("2026-10-15"))
        assertFalse(csv.contains("长桥证券"))
        val xlsx = repository.export(owner, filter.copy(format = ExportFormat.Excel))
        val members = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(xlsx)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                members[entry.name] = zip.readBytes().decodeToString()
            }
        }
        assertTrue(members.getValue("xl/workbook.xml").contains("name=\"持仓\""))
        assertTrue(members.getValue("xl/workbook.xml").contains("name=\"交易\""))
        assertTrue(members.getValue("xl/worksheets/sheet1.xml").contains("AAPL"))
        assertTrue(members.getValue("xl/worksheets/sheet2.xml").contains("2026-11-25"))
        assertFalse(members.getValue("xl/worksheets/sheet2.xml").contains("2026-10-15"))
    }

    @Test fun presetServerAddressReplacesEmptyOrOfflineEmulatorAndPromptsOnce() {
        val preset = "https://finance.example.com"
        assertEquals(preset, resolveInitialServerAddress(null, online = false, configured = "$preset/", debug = true))
        assertEquals(preset, resolveInitialServerAddress(HttpLedgerApiTransport.EMULATOR_ADDRESS, online = false, configured = preset, debug = true))
        assertEquals(HttpLedgerApiTransport.EMULATOR_ADDRESS, resolveInitialServerAddress(HttpLedgerApiTransport.EMULATOR_ADDRESS, online = true, configured = preset, debug = true))
        assertEquals("https://custom.example.com", resolveInitialServerAddress("https://custom.example.com", online = false, configured = preset, debug = true))
        assertEquals(HttpLedgerApiTransport.EMULATOR_ADDRESS, resolveInitialServerAddress(null, online = false, configured = "", debug = true))
        assertEquals("", resolveInitialServerAddress(null, online = false, configured = "", debug = false))
        assertTrue(shouldPromptInitialConnection(preset, online = false, demoChosen = false))
        assertFalse(shouldPromptInitialConnection(preset, online = true, demoChosen = false))
        assertFalse(shouldPromptInitialConnection(preset, online = false, demoChosen = true))
        assertFalse(shouldPromptInitialConnection("", online = false, demoChosen = false))
    }

    @Test fun settingsCategoriesOrderMatchesExpectedVerticalLayout() {
        assertEquals(
            listOf("显示与隐私", "登录与安全", "账本与账户", "家庭共享", "数据与导出", "系统状态", "AI 与 MCP"),
            SettingsCategory.entries.map { it.title }
        )
    }

    @Test fun settingsCapabilitiesRespectOwnershipAndDataSourceMode() {
        val ownerRemote = settingsCapabilities(owner, remote = true)
        assertTrue(ownerRemote.showRemoteSecurity)
        assertTrue(ownerRemote.showLedgerMaintenance)
        assertTrue(ownerRemote.showAccountTools)
        assertTrue(ownerRemote.showInviteManagement)
        assertTrue(ownerRemote.showPendingInvites)
        assertTrue(ownerRemote.showExport)
        assertTrue(ownerRemote.showLedgerEvents)
        assertTrue(ownerRemote.showRemoteSystemStatus)

        val ownerDemo = settingsCapabilities(owner, remote = false)
        assertFalse(ownerDemo.showRemoteSecurity)
        assertTrue(ownerDemo.showLedgerMaintenance)
        assertFalse(ownerDemo.showAccountTools)
        assertTrue(ownerDemo.showInviteManagement)
        assertFalse(ownerDemo.showPendingInvites)
        assertTrue(ownerDemo.showExport)
        assertFalse(ownerDemo.showLedgerEvents)
        assertFalse(ownerDemo.showRemoteSystemStatus)

        for (readonlyContext in listOf(viewer, family)) {
            val readonlyRemote = settingsCapabilities(readonlyContext, remote = true)
            assertTrue(readonlyRemote.showRemoteSecurity)
            assertFalse(readonlyRemote.showLedgerMaintenance)
            assertFalse(readonlyRemote.showAccountTools)
            assertFalse(readonlyRemote.showInviteManagement)
            assertFalse(readonlyRemote.showPendingInvites)
            assertFalse(readonlyRemote.showExport)
            assertFalse(readonlyRemote.showLedgerEvents)
            assertTrue(readonlyRemote.showRemoteSystemStatus)

            val readonlyDemo = settingsCapabilities(readonlyContext, remote = false)
            assertFalse(readonlyDemo.showRemoteSecurity)
            assertFalse(readonlyDemo.showLedgerMaintenance)
            assertFalse(readonlyDemo.showAccountTools)
            assertFalse(readonlyDemo.showInviteManagement)
            assertFalse(readonlyDemo.showPendingInvites)
            assertFalse(readonlyDemo.showExport)
            assertFalse(readonlyDemo.showLedgerEvents)
            assertFalse(readonlyDemo.showRemoteSystemStatus)
        }
    }

    @Test fun exportAccountStateDetectsMergedOrDeletedSelection() {
        val accounts = DemoLedgerRepository("2026-12-12").accounts(owner)
        val first = accounts.first()
        val allState = resolveExportAccountState(null, accounts)
        assertNull(allState.selectedAccountId)
        assertFalse(allState.isStale)

        val validState = resolveExportAccountState(first.id, accounts)
        assertEquals(first.id, validState.selectedAccountId)
        assertFalse(validState.isStale)

        val staleState = resolveExportAccountState(first.id, accounts.filterNot { it.id == first.id })
        assertNull(staleState.selectedAccountId)
        assertTrue(staleState.isStale)
    }

    @Test fun statusRowsCollapseLongEventLogsAndKeepSystemServicesFull() {
        val rows = (1..12).map { "row-$it" }
        assertEquals(rows.take(STATUS_PREVIEW_LIMIT), visibleStatusRows(rows, StatusScope.AuthEvents, expanded = false))
        assertEquals(rows, visibleStatusRows(rows, StatusScope.AuthEvents, expanded = true))
        assertEquals(rows.take(STATUS_PREVIEW_LIMIT), visibleStatusRows(rows, StatusScope.LedgerEvents, expanded = false))
        assertEquals(rows, visibleStatusRows(rows, StatusScope.LedgerEvents, expanded = true))
        assertEquals(rows, visibleStatusRows(rows, StatusScope.SystemServices, expanded = false))
        val shortRows = listOf("a", "b")
        assertEquals(shortRows, visibleStatusRows(shortRows, StatusScope.AuthEvents, expanded = false))
    }
}
