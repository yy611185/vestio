package com.example.myapplication.ui

import com.example.myapplication.data.AssetKind
import com.example.myapplication.data.Position
import com.example.myapplication.data.sumMetrics
import java.math.BigDecimal
import java.text.Collator
import java.util.Locale

internal enum class HoldingField(val label: String) {
    Name("标的名称"), Value("持仓金额"), Rate("收益率"), Profit("收益金额"), Date("最近交易日期")
}

internal data class HoldingSort(val field: HoldingField = HoldingField.Value, val ascending: Boolean = false) {
    val direction get() = when (field) {
        HoldingField.Name -> if (ascending) "A → Z" else "Z → A"
        HoldingField.Date -> if (ascending) "旧 → 新" else "新 → 旧"
        else -> if (ascending) "低 → 高" else "高 → 低"
    }
    val key get() = "${field.name}:${if (ascending) "asc" else "desc"}"

    companion object {
        val choices = HoldingField.entries.map { field ->
            val first = HoldingSort(field, ascending = field == HoldingField.Name)
            listOf(first, first.copy(ascending = !first.ascending))
        }

        fun restore(key: String?) = choices.flatten().firstOrNull { it.key == key } ?: HoldingSort()
    }
}

internal val Position.holdingProfit: String?
    get() = if (kind == AssetKind.money) metrics.realized else metrics.unrealized_cny

internal val Position.pendingValuation: Boolean
    get() = accounts.any { it.valuation.status == "pending_valuation" || it.fx.status == "pending_valuation" }

// Cross multiplication keeps the ordering independent of display rounding.
private data class Rate(val profit: BigDecimal, val cost: BigDecimal) : Comparable<Rate> {
    override fun compareTo(other: Rate) = (profit * other.cost).compareTo(other.profit * cost)
}

private fun Position.rate(): Rate? {
    if (kind == AssetKind.money || pendingValuation) return null
    val profit = metrics.unrealized_cny?.toBigDecimalOrNull() ?: return null
    val cost = metrics.cost_cny?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    return Rate(profit, cost)
}

private fun <T : Comparable<T>> HoldingSort.byValue(rows: List<Position>, selector: (Position) -> T?): Comparator<Position> {
    val order = if (ascending) naturalOrder<T>() else reverseOrder<T>()
    val values = rows.associate { it.product_id to selector(it) }
    return compareBy(nullsLast(order)) { values[it.product_id] }
}

internal fun List<Position>.visibleHoldings(
    platform: String?, category: AssetKind?, sort: HoldingSort?, pinned: Set<Int>
): List<Position> {
    val filtered = mapNotNull { position ->
        if (category != null && category != position.kind) return@mapNotNull null
        if (platform == null) return@mapNotNull position
        val slices = position.accounts.filter { it.platform == platform }
        if (slices.isEmpty()) null else position.copy(
            accounts = slices, metrics = sumMetrics(slices.map { it.metrics })
        )
    }
    val groups = compareByDescending<Position> { it.product_id in pinned }
    if (sort == null) return filtered.sortedWith(groups)
    // Mainland Chinese uses pinyin by default. Some JVMs fall back to Unicode
    // code point order when given the explicit "u-co-pinyin" extension.
    val collator = Collator.getInstance(Locale.CHINA).apply {
        strength = Collator.PRIMARY
    }
    val name = compareBy<Position, String>(collator) { it.name }
    val primary = when (sort.field) {
        HoldingField.Name -> if (sort.ascending) name else name.reversed()
        HoldingField.Value -> sort.byValue(filtered) { it.metrics.market_value_cny?.toBigDecimalOrNull() }
        HoldingField.Profit -> sort.byValue(filtered) { it.holdingProfit?.toBigDecimalOrNull() }
        HoldingField.Rate -> sort.byValue(filtered) { it.rate() }
        HoldingField.Date -> sort.byValue(filtered) { it.accounts.mapNotNull { account -> account.last_trade_date }.maxOrNull() }
    }
    return filtered.sortedWith(groups.then(primary).then(name).thenBy(collator) { it.code }.thenBy { it.product_id })
}
