package com.example.myapplication

import com.example.myapplication.data.*
import com.example.myapplication.ui.HoldingField
import com.example.myapplication.ui.HoldingSort
import com.example.myapplication.ui.visibleHoldings
import org.junit.Assert.assertEquals
import org.junit.Test

class HoldingSortTest {
    private fun position(id: Int, value: String?, name: String = "P$id", date: String? = null,
                         cost: String = "100", profit: String? = value): Position {
        val metrics = Metrics(market_value_cny = value, cost_cny = cost, unrealized_cny = profit)
        val quote = Quote("1", null, "CNY")
        val account = AccountPosition(id, "账户", 1, "平台", metrics, null, "fifo", emptyList(),
            emptyList(), quote, quote, null, true, null, last_trade_date = date)
        return Position(id, "FUND", "$id", name, AssetKind.fund, "CNY", metrics, listOf(account))
    }

    private fun List<Position>.ids(field: HoldingField, ascending: Boolean = false, pins: Set<Int> = emptySet(),
                                   platform: String? = null) =
        visibleHoldings(platform, null, HoldingSort(field, ascending), pins).map { it.product_id }

    @Test fun exactValuesPinsAndMissingLastInEachGroup() {
        val rows = listOf(position(1, null), position(2, "2"), position(3, "2.0000000000000000001"),
            position(4, "10"), position(5, "0"), position(6, null))
        val pins = setOf(1, 2, 3)
        assertEquals(listOf(2, 4, 1, 3, 5, 6),
            rows.visibleHoldings(null, null, null, setOf(4, 2)).map { it.product_id })
        assertEquals(listOf(3, 2, 1, 4, 5, 6), rows.ids(HoldingField.Value, pins = pins))
        assertEquals(listOf(2, 3, 1, 5, 4, 6), rows.ids(HoldingField.Value, true, pins))
        assertEquals(HoldingSort(HoldingField.Value, false), HoldingSort.restore("invalid"))
        HoldingSort.choices.flatten().forEach { assertEquals(it, HoldingSort.restore(it.key)) }
    }

    @Test fun pinyinCaseAndStableTies() {
        val rows = listOf(position(3, "1", "中"), position(2, "1", "阿"))
        assertEquals(listOf(2, 3), rows.ids(HoldingField.Name, true))
        assertEquals(listOf(3, 2), rows.ids(HoldingField.Name))
        val same = position(1, "1", "abc")
        val english = listOf(position(3, "1", "Apple"), position(2, "1", "ABC"), same.copy(product_id = 4), same)
        assertEquals(listOf(1, 4, 2, 3), english.ids(HoldingField.Value))
        assertEquals(listOf(3, 1, 4, 2), english.ids(HoldingField.Name))
    }

    @Test fun profitUsesMoneyIncomeAndRateUsesPositiveCostWithoutRounding() {
        val money = position(4, "999").copy(kind = AssetKind.money, metrics = Metrics(realized = "3"))
        val rows = listOf(position(1, "1", cost = "10"), position(2, "2", cost = "19.99999999999999"),
            position(3, "-1", cost = "0"), money)
        assertEquals(listOf(2, 1, 3, 4), rows.ids(HoldingField.Rate))
        assertEquals(listOf(1, 2, 3, 4), rows.ids(HoldingField.Rate, true))
        assertEquals(listOf(4, 2, 1, 3), rows.ids(HoldingField.Profit))
        assertEquals(listOf(3, 1, 2, 4), rows.ids(HoldingField.Profit, true))
    }

    @Test fun platformChangesValueAndLatestBusinessDate() {
        val first = position(1, "1", date = "2026-01-01")
        val other = position(4, "10", date = "2026-03-01").accounts.single().copy(platform = "其他")
        val rows = listOf(first.copy(accounts = first.accounts + other, metrics = Metrics(market_value_cny = "11")),
            position(2, "2", date = "2026-02-01"), position(3, null))
        for (field in listOf(HoldingField.Value, HoldingField.Date)) {
            assertEquals(listOf(1, 2, 3), rows.ids(field))
            assertEquals(listOf(2, 1, 3), rows.ids(field, platform = "平台"))
            assertEquals(listOf(1, 2, 3), rows.ids(field, true, platform = "平台"))
        }
    }
}
