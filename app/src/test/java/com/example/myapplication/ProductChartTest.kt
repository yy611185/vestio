package com.example.myapplication

import com.example.myapplication.data.LedgerApi
import com.example.myapplication.data.LedgerApiTransport
import com.example.myapplication.ui.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class ProductChartTest {
    private val decimal = "1234567890123456789.000000000000123456789"
    private val data = parseProductChart(JSONObject("""
        {
          "product":{"product_id":7,"market":"US","code":"ABC","name":"示例","kind":"us_stock",
            "currency":"USD","closed":false,"first_trade_date":"2024-01-01","closed_date":null,
            "last_quote_date":"2025-01-01","split_adjusted":true,"post_close_tracking":false},
          "accounts":[{"account_id":4,"ledger_id":3,"account_name":"主账户","platform":"平台","closed":false}],
          "points":[
            {"date":"2025-01-01","price":"$decimal","avg_cost":"0.01","pnl_cny":"-4.2","gain_cny":null,
             "pnl":"-0.6","quantity":"2","stale":true,"events":[{"trade_id":9,"kind":"buy","account_id":4,
             "account_name":"主账户","quantity":"2","price":"$decimal","amount":null,"fee":"0","ratio":null}]},
            {"date":"2025-01-02","price":null,"avg_cost":null,"pnl_cny":null,"gain_cny":"","pnl":null,
             "quantity":"0","stale":false,"events":[]}
          ]
        }
    """))

    @Test fun parsesExactValuesAndNulls() {
        assertTrue(data.product.splitAdjusted)
        assertNull(data.product.closedDate)
        assertFalse(data.product.postCloseTracking)
        assertEquals(ProductChartAccount(4, 3, "主账户", "平台", false), data.accounts.single())
        val event = ProductChartEvent(9, "buy", 4, "主账户", "2", decimal, null, "0", null)
        assertEquals(ProductChartPoint("2025-01-01", decimal, "0.01", "-4.2", null, "-0.6", "2",
            true, listOf(event)), data.points.first())
        assertEquals(ProductChartPoint("2025-01-02", null, null, null, null, null, "0", false, emptyList()),
            data.points.last())
    }

    @Test fun periodsUseInclusiveCutoffsAndClosedDate() {
        val dates = listOf("2024-01-01", "2024-01-02", "2024-10-02", "2024-10-03", "2025-01-01")
        val open = data.copy(points = dates.map { data.points.first().copy(date = it) })
        val closed = open.copy(product = open.product.copy(closed = true, closedDate = dates[2]))
        assertEquals(listOf(ChartPeriod.Holding), availableChartPeriods(data))
        assertEquals(ChartPeriod.entries - ChartPeriod.All, availableChartPeriods(open))
        assertEquals(ChartPeriod.entries, availableChartPeriods(closed))
        assertEquals(open.points, sliceProductChart(open, ChartPeriod.Holding))
        assertEquals(open.points, sliceProductChart(closed, ChartPeriod.All))
        assertEquals(open.points.take(3), sliceProductChart(closed, ChartPeriod.Holding))
        assertEquals(open.points.takeLast(2), sliceProductChart(closed, ChartPeriod.ThreeMonths))
        assertEquals(open.points.drop(1), sliceProductChart(closed, ChartPeriod.OneYear))
        assertEquals(listOf(ChartPeriod.Holding), availableChartPeriods(open.copy(points = emptyList())))
        assertEquals(listOf(ChartPeriod.Holding), availableChartPeriods(open.copy(points = listOf(open.points.first(), open.points.last()))))
    }

    @Test fun gapsPreserveIsolatedPointsAndZeros() {
        val values = listOf(null, BigDecimal.ZERO, BigDecimal.ONE, null, null, BigDecimal.TEN, null)
        assertEquals(listOf(listOf(1, 2), listOf(5)), buildChartSegments(values))
        assertTrue(buildChartSegments(listOf(null, null)).isEmpty())
    }

    @Test fun eventPriority() {
        fun badge(vararg kinds: String) = primaryEventBadge(kinds.map { data.points.first().events.single().copy(kind = it) })
        assertNull(badge())
        assertEquals("×", badge("split"))
        assertEquals("D", badge("split", "dividend"))
        assertEquals("S", badge("dividend", "transfer_out"))
        assertEquals("B", badge("opening", "reinvest", "dividend"))
        assertEquals("B/S", badge("sell", "buy"))
        assertEquals("B/S", badge("transfer_in", "transfer_out"))
    }

    @Test fun chartRoutes() {
        val paths = mutableListOf<String>()
        val api = LedgerApi(LedgerApiTransport { method, path, body ->
            assertEquals("GET", method)
            assertNull(body)
            paths.add(path)
            "{}".toByteArray()
        })
        api.productChart(3, 7)
        api.productChart(3, 7, 4)
        api.productChart(null, 7)
        api.productChart(null, 7, 4)
        assertEquals(listOf(
            "/api/v1/ledgers/3/products/7/chart",
            "/api/v1/ledgers/3/products/7/chart?account_id=4",
            "/api/v1/family/products/7/chart",
            "/api/v1/family/products/7/chart?account_id=4"
        ), paths)
    }
}
