package com.example.myapplication

import com.example.myapplication.data.*
import org.junit.Assert.*
import org.junit.Test

class ClosedPositionsTest {
    @Test fun parseClosedPositionsAndLegacyResponse() {
        val quote = """{"status":"pending_valuation"}"""
        val metrics = """"quantity":"0","cost":"0","realized":"5","dividends":"2","trade_count":3,"last_trade_date":"2026-12-09""""
        val closed = """[{$metrics,"product_id":5,"market":"FUND","code":"270048","name":"基金",
            "kind":"fund","currency":"CNY","accounts":[{$metrics,"account_id":4,"ledger_id":1,
            "account_name":"账户","platform":"平台","cost_method":"weighted_average","lots":[],
            "reinvestments":[],"valuation":$quote,"fx":$quote,"snapshot_ready":true}]}]"""
        fun parse(extra: String) = LedgerApi { _, _, _ ->
            """{"role":"owner","ledger_ids":[1],"totals":{"known_market_value_cny":"0"},
                "usd_cny":$quote,"positions":[]$extra}""".toByteArray()
        }.portfolio(1)
        assertTrue(parse("").closed_positions.isEmpty())
        val result = parse(""","closed_positions":$closed""").closed_positions.single()
        assertEquals(3, result.trade_count)
        assertEquals("2026-12-09", result.last_trade_date)
        assertEquals(result.trade_count, result.accounts.single().trade_count)
        assertEquals(result.last_trade_date, result.accounts.single().last_trade_date)
    }

    @Test fun demoSeparatesZeroSharesAndBalanceWithoutLosingPnl() {
        val day = "2026-12-09"
        val repo = DemoLedgerRepository(day)
        val owner = LedgerContext("我的账本", 1, "owner")
        repo.save(owner, TradeInput(4, 5, day, TradeKind.dividend, amount = "5"))
        repo.save(owner, TradeInput(4, 5, day, TradeKind.sell, quantity = "5500", price = "2"))
        val fund = repo.portfolio(owner, 4)
        assertEquals(5, fund.closed_positions.single().product_id)
        assertEquals(3, fund.closed_positions.single().trade_count)
        assertEquals("5445", fund.totals.realized_cny)
        assertEquals("5", fund.totals.dividends_cny)
        assertEquals("5450", fund.closed_positions.single().metrics.total_pnl_cny)
        assertEquals(1, fund.positions.size)
        assertEquals(0, fund.totals.total_pnl_cny!!.toBigDecimal().compareTo(
            fund.positions.single().metrics.total_pnl_cny!!.toBigDecimal() + "5450".toBigDecimal()))
        repo.save(owner, TradeInput(3, 4, day, TradeKind.money_update, balance = "0",
            income = "160", income_mode = "cumulative"))
        repo.save(owner, TradeInput(1, 1, day, TradeKind.sell, quantity = "65", price = "200"))
        val report = repo.portfolio(owner)
        assertEquals(listOf(5, 4, 1), report.closed_positions.map { it.product_id })
        assertEquals("160", report.closed_positions[1].metrics.total_pnl_cny)
        assertEquals(1, report.closed_positions.last().accounts.single().account_id)
        assertEquals(2, report.positions.single { it.product_id == 1 }.accounts.single().account_id)
    }
}
