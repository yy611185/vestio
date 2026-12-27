package com.example.myapplication

import com.example.myapplication.data.*
import com.example.myapplication.ui.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LedgerLoadingTest {
    @Test fun valuationWaitsForOpenEditorAndExplicitProductNeverFallsBack() = runBlocking {
        val store = LedgerFlowStore(this)
        store.openAddRoute(AddRoute.Trade(Editor(productId = 7)), 1)
        store.valuationCompleted()
        assertEquals(0, store.revision)
        store.navigateAddRouteTo(null, 1)
        assertEquals(1, store.revision)
        store.openAddRoute(AddRoute.Trade(Editor()), 1)
        store.valuationCompleted()
        store.revision++ // saving the form already triggered a refresh
        store.navigateAddRouteTo(null, 1)
        assertEquals(2, store.revision)
        val products = listOf(Product(6, "FUND", "000006", "甲", AssetKind.fund, "CNY"))
        assertNull(resolveTradeProduct(products, 7))
        assertEquals(6, resolveTradeProduct(products, null)?.id)
    }

    @Test fun deniedReportInvalidatesPortfolioAndInFlightRefreshOnlyForLedgerLoss() {
        val core = loadOverview(DemoLedgerRepository("2026-12-12"), 1, true)
        val state = OverviewState().apply { data = core }
        val request = state.beginRead()
        val noLogout = { fail("read failure should not expire a valid login") }
        state.readFailure(LedgerHttpException(404, "标的不存在"), noLogout) {}
        state.readFailure(IOException("超时"), noLogout) {}
        assertSame(core, state.data)
        state.readFailure(LedgerHttpException(403, "共享已撤回"), noLogout) { fail("must invalidate") }
        state.publish(request, core)
        assertNull(state.data)
        assertEquals("共享已撤回", state.error)
        state.publish(state.beginRead(), core)
        assertSame(core, state.data)
    }

    @Test fun familyReportsCheckMembershipButAcceptLegacyPayloads() {
        val ids = listOf(1, 3)
        var json = """{"days":[]}"""
        val api = LedgerApi { _, _, _ -> json.toByteArray() }
        assertEquals(0, api.analysis(null, 3, ids, compact = true).getJSONArray("days").length())
        json = """{"ledger_ids":[3,1],"days":[]}"""
        assertEquals(0, api.analysis(null, 3, ids).getJSONArray("days").length())
        json = """{"ledger_ids":[1]}"""
        assertThrows(LedgerScopeChanged::class.java) { api.analysis(null, 3, ids) }
        assertThrows(LedgerScopeChanged::class.java) { api.productChart(null, 42, expectedIds = ids) }
        assertThrows(LedgerScopeChanged::class.java) { api.funds(null, ids) }
    }

    @Test fun delayedAccountsKeepPlatformAndExplicitSelection() {
        val editor = Editor(holdingAccounts = listOf(2, 3))
        val accounts = listOf(Account(1, 1, "其他", "A"), Account(3, 1, "持仓", "B"))
        assertEquals(3, editor.resolveAccount(accounts))
        assertEquals(2, editor.copy(accountId = 2).resolveAccount(accounts))
        assertEquals(2, editor.resolveAccount(accounts.take(1)))
    }

    @Test fun familyCoreIsTwoRequestsAndFlowsFailIndependently() = runBlocking {
        for (count in listOf(1, 10)) {
            val calls = mutableListOf<String>()
            val ids = (1..count).toList()
            var fail = true
            val repo = RemoteLedgerRepository(LedgerApi { _, path, _ ->
                calls += path
                when {
                    path == LedgerPaths.LEDGERS -> (ids + 99).joinToString(",", "[", "]") {
                        """{"id":$it,"owner_id":1,"name":"账本$it","role":"viewer"}"""
                    }
                    path == LedgerPaths.FAMILY -> """{
                      "ledger_ids":$ids, "role":"viewer", "positions":[],
                      "totals":{"known_market_value_cny":"789.001"},
                      "usd_cny":{"value":null, "status":"pending_valuation"}
                    }"""
                    path.endsWith("/trades") && fail -> throw IOException("模拟流水超时")
                    else -> "[]"
                }.toByteArray()
            })
            val core = loadOverview(repo, null, true)
            val nav = LedgerFlowStore(this).navigation
            assertTrue(core.requiredRows(nav, false, null).isEmpty())
            assertEquals(listOf(LedgerPaths.LEDGERS, LedgerPaths.FAMILY), calls)
            nav.history()
            val activity = core.requiredRows(nav, false, null)
            assertEquals(setOf(core.accounts, core.products, core.trades), activity)
            activity.forEach { it.load { throw it } }
            assertNotNull(core.trades.error)
            assertNull(core.trades.rows)
            assertNotNull(core.accounts.rows)
            assertEquals("789.001", core.portfolio.totals.known_market_value_cny)
            nav.cash()
            assertFalse(core.trades in core.requiredRows(nav, false, null))
            nav.select(Page.Assets)
            assertTrue(core.requiredRows(nav, false, null).isEmpty())
            fail = false
            core.trades.retry()
            core.trades.load { throw it }
            assertTrue(requireNotNull(core.trades.rows).isEmpty())
            assertEquals(1, calls.count { it == LedgerPaths.LEDGERS })
            assertEquals(count, calls.count { it.endsWith("/accounts") })
            assertEquals(count + 1, calls.count { it.endsWith("/trades") })
            assertTrue(calls.none { it.contains("/99/") })
        }
    }

    @Test fun scopeChangeAndDeniedReadsDoNotKeepPriorResources() = runBlocking {
        val store = LedgerFlowStore(this)
        val nav = store.navigation
        val repo = DemoLedgerRepository("2026-12-12")
        val core = loadOverview(repo, 1, true)
        nav.select(Page.Settings)
        nav.settings = SettingsCategory.FamilySharing
        assertEquals(setOf(core.grants), core.requiredRows(nav, false, null))
        store.selectedProduct = 1
        nav.cash(1)
        assertNull(store.selectedProduct)
        nav.switchTo(family, 1)
        assertNull(nav.transferProduct)
        assertFalse(AddRoute.BatchImport().allowedIn(family))
        assertTrue(AddRoute.SetupForm(Setup.Ledger).allowedIn(family))
        val state = OverviewState().apply { data = core }
        val denied = PageRows<Trade>("流水") { throw LedgerHttpException(403, "授权已撤回") }
        denied.load { ex -> state.deny(ex) { fail("403 must not sign out") } }
        assertNull(state.data)
        assertEquals("授权已撤回", state.error)
    }

    @Test fun typedFundsKeepMissingValuesAndHistoricalEvidence() {
        val report = LedgerApi { _, _, _ ->
            """{
                "totals":{"cash_cny":null,"cash_income_cny":"0"},
                "balances":[{"account_id":2,"currency":"USD","amount":"1.23","amount_cny":null,
                    "start":"2026-01-01","fx":{"value":null,"status":"pending_valuation"}}],
                "entries":[],
                "checks":[{"id":7,"account_id":2,"date":"2026-01-02","recorded_at":"2026-01-03T00:00:00Z",
                    "metric":"market_value","product_id":3,"currency":"USD",
                    "actual":"100.000000001","expected":"100","difference":"0.000000001",
                    "sources":[{"label":"NASDAQ A","value":"100.000000000","source":"fixture",
                        "business_date":"2026-01-01","fetched_at":"2026-01-02T00:00:00Z","status":"stale_fallback"}]}]
            }""".toByteArray()
        }.funds(null)
        assertNull(report.cashCny)
        assertNull(report.balances.single().amountCny)
        assertNull(report.balances.single().fx.value)
        val check = report.checks.single()
        assertEquals("0.000000001", check.difference)
        assertEquals("原账户待核实", originalCheckLabel(check))
        val quote = check.sources.single().quote
        assertEquals("stale_fallback", quote.status)
        assertEquals("100.000000000", quote.value)
        assertEquals("2026-01-01", quote.business_date)
        assertEquals("2026-01-02T00:00:00Z", quote.fetched_at)
    }
}
