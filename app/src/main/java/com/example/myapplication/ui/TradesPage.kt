package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*

private enum class TradeFilter(val label: String, vararg val kinds: TradeKind) {
    All("全部"), Opening("买入与期初", TradeKind.buy, TradeKind.opening),
    Sell("卖出", TradeKind.sell), Dividend("分红", TradeKind.dividend),
    Adjust("分红再投与拆股", TradeKind.reinvest, TradeKind.split), Money("货基更新", TradeKind.money_update)
}

@Composable
internal fun TradesPage(
    trades: List<Trade>, accounts: List<Account>, products: List<Product>,
    context: LedgerContext, hidden: Boolean, closed: List<Position>,
    initialClosed: Boolean = false, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(TradeFilter.All) }
    var accountId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showClosed by rememberSaveable(initialClosed) { mutableStateOf(initialClosed) }
    var productId by rememberSaveable { mutableStateOf<Int?>(null) }
    val visible = trades.filter {
        (productId == null || it.input.product_id == productId) &&
            (filter == TradeFilter.All || it.input.kind in filter.kinds) &&
            (accountId == null || it.input.account_id == accountId)
    }
    val accountNames = accounts.associate { it.id to it.name }
    val productNames = products.associateBy { it.id }
    val colors = LocalLedgerColors.current
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            SectionTitle("交易历史")
            Chips(listOf(false, true), showClosed,
                { if (it) "已清仓标的 · ${closed.size}" else "全部交易" }, { showClosed = it })
        }
        if (showClosed) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (closed.isEmpty()) item { Meta("暂无已清仓标的") }
                items(closed, key = { it.product_id }) { p ->
                    LedgerCard {
                        Badge("已清仓", colors.info, colors.infoBg)
                        SectionTitle("${p.name} · ${p.code} · ${p.kind.label}")
                        Meta(p.accounts.joinToString("、") { "${it.platform} / ${it.account_name}" })
                        HistoryAmounts(p.metrics, hidden)
                        Meta("${p.trade_count ?: "—"} 笔 · 最后交易 ${p.last_trade_date ?: "—"}")
                        Row {
                            LedgerTextButton(onClick = {
                                accountId = null
                                filter = TradeFilter.All
                                productId = p.product_id
                                showClosed = false
                            }) { Text("查看该标的交易") }
                            LedgerTextButton(onClick = { onInspect(p.product_id) }) { Text("核对详情") }
                        }
                    }
                }
            }
            return@Column
        }
        TradeList(visible, context, hidden, accountNames, productNames, onEdit) {
            Chips(TradeFilter.entries, filter, { it.label }, { filter = it })
            Chips(listOf(null) + accounts.map { it.id }, accountId, { accountNames[it] ?: "全部账户" }, { accountId = it })
            val ids = trades.map { it.input.product_id }.distinct().sortedByDescending { it == productId }
            Chips(listOf(null) + ids, productId, { id ->
                productNames[id]?.let { "${it.name} · ${it.code}" } ?: "全部标的"
            }, { productId = it })
        }
    }
}

@Composable
internal fun HistoryAmounts(amount: Metrics, hidden: Boolean) {
    ValueRow("已实现盈亏", formatAmount(amount.realized_cny, hidden, "CNY", signed = true), if (hidden) Color.Unspecified else pnlColor(amount.realized_cny))
    ValueRow("累计净分红", formatAmount(amount.dividends_cny, hidden, "CNY", signed = true))
    ValueRow("总盈亏", formatAmount(amount.total_pnl_cny, hidden, "CNY", signed = true), if (hidden) Color.Unspecified else pnlColor(amount.total_pnl_cny))
}

@Composable
private fun TradeList(
    visible: List<Trade>, context: LedgerContext, hidden: Boolean, accountNames: Map<Int, String>,
    productNames: Map<Int, Product>, onEdit: (Editor) -> Unit, filters: @Composable () -> Unit
) {
    val colors = LocalLedgerColors.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Column { filters() } }
        if (visible.isEmpty()) item { LedgerCard { Text("此筛选范围内暂无交易") } }
        items(visible, key = { it.id }) { trade ->
            val input = trade.input
            val product = productNames[input.product_id]
            LedgerCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (ink, bg) = when (input.kind) {
                        TradeKind.dividend, TradeKind.reinvest -> colors.info to colors.infoBg
                        TradeKind.split, TradeKind.sell -> colors.warn to colors.warnBg
                        else -> MaterialTheme.colorScheme.onPrimaryContainer to MaterialTheme.colorScheme.primaryContainer
                    }
                    Badge(input.kind.label, ink, bg)
                    Column(Modifier.weight(1f)) {
                        SectionTitle(listOfNotNull(product?.code, product?.name).joinToString("  "))
                        Meta("${accountNames[input.account_id].orEmpty()} · ${input.date}")
                    }
                    if (context.permits(LedgerAction.Correct)) LedgerTextButton(onClick = { onEdit(Editor(trade = trade)) }) { Text("更正") }
                }
                input.quantity?.let { ValueRow("份额", formatQuantity(it, hidden)) }
                input.price?.let { ValueRow("原币单价", formatAmount(it, hidden, trade.currency, digits = priceDigits(product?.kind ?: AssetKind.us_stock))) }
                input.ratio?.let { ValueRow("拆股比例", formatQuantity(it, hidden)) }
                input.balance?.let { ValueRow("平台余额", formatAmount(it, hidden, trade.currency)) }
                if (input.kind != TradeKind.split && input.kind != TradeKind.money_update) {
                    ValueRow("费用 / 税费", formatAmount(input.fee, hidden, trade.currency))
                }
                if (trade.cash != null) {
                    ValueRow("原币发生额 · ${trade.currency}", formatAmount(trade.cash, hidden, trade.currency, signed = true))
                    ValueRow(if (trade.currency == "CNY") "业务日汇率" else "业务日 ${trade.currency}/CNY", formatAmount(trade.fx_rate, false, digits = 4) +
                        if (trade.business_fx.status == "stale_fallback") " · 沿用历史参考汇率" else "")
                    ValueRow("人民币折算金额", formatAmount(trade.cash_cny, hidden, "CNY", signed = true))
                }
                if (input.kind == TradeKind.sell) ValueRow("人民币已实现盈亏",
                    formatAmount(trade.realized_cny, hidden, "CNY", signed = true), if (hidden) Color.Unspecified else pnlColor(trade.realized_cny))
            }
        }
    }
}
