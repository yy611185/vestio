package com.example.myapplication.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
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
    context: LedgerContext, hidden: Boolean, compact: Boolean, closed: List<Position>,
    initialClosed: Boolean = false, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(TradeFilter.All) }
    var accountId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showClosed by rememberSaveable(initialClosed) { mutableStateOf(initialClosed) }
    var productId by rememberSaveable { mutableStateOf<Int?>(null) }
    val bottomPadding = if (!compact && context.permits(LedgerAction.Record)) 92.dp else 16.dp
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
        AnimatedContent(
            targetState = showClosed,
            transitionSpec = { fadeIn(VestioMotion.switch()) togetherWith fadeOut(VestioMotion.dismiss()) },
            label = "TradesScopeSwitch"
        ) { closedMode ->
            if (closedMode) {
                LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (closed.isEmpty()) item { Meta("暂无已清仓标的") }
                    items(closed, key = { it.product_id }) { p ->
                        LedgerCard(Modifier.animateItem()) {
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
                                }) { Text("筛选交易") }
                                LedgerTextButton(onClick = { onInspect(p.product_id) }) { Text("查看详情") }
                            }
                        }
                    }
                }
            } else {
                val hasFilter = filter != TradeFilter.All || accountId != null || productId != null
                val ids = trades.map { it.input.product_id }.distinct().sortedByDescending { it == productId }
                TradeList(visible, context, hidden, bottomPadding, accountNames, productNames, hasFilter,
                    onResetFilters = { filter = TradeFilter.All; accountId = null; productId = null },
                    onInspect = onInspect, onEdit = onEdit) {
                    if (trades.isNotEmpty()) {
                        Chips(TradeFilter.entries, filter, { it.label }, {
                            filter = if (it != TradeFilter.All && it == filter) TradeFilter.All else it
                        })
                        if (accounts.size > 1) {
                            Chips(listOf(null) + accounts.map { it.id }, accountId, { accountNames[it] ?: "全部账户" }, {
                                accountId = if (it != null && it == accountId) null else it
                            })
                        }
                        if (ids.size > 1) {
                            Chips(listOf(null) + ids, productId, { id ->
                                productNames[id]?.let { "${it.name} · ${it.code}" } ?: "全部标的"
                            }, {
                                productId = if (it != null && it == productId) null else it
                            })
                        }
                        if (hasFilter) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically) {
                                Meta("筛选结果共 ${visible.size} 笔")
                                LedgerTextButton(onClick = { filter = TradeFilter.All; accountId = null; productId = null }) {
                                    Text("重置筛选")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun HistoryAmounts(amount: Metrics, hidden: Boolean) {
    ValueRow("已实现盈亏", formatAmount(amount.realized_cny, hidden, "CNY", signed = true), if (hidden) Color.Unspecified else pnlColor(amount.realized_cny))
    ValueRow("累计净分红", formatAmount(amount.dividends_cny, hidden, "CNY", signed = false))
    ValueRow("总盈亏", formatAmount(amount.total_pnl_cny, hidden, "CNY", signed = true), if (hidden) Color.Unspecified else pnlColor(amount.total_pnl_cny))
}

@Composable
private fun TradeList(
    visible: List<Trade>, context: LedgerContext, hidden: Boolean, bottomPadding: androidx.compose.ui.unit.Dp,
    accountNames: Map<Int, String>, productNames: Map<Int, Product>, hasFilter: Boolean,
    onResetFilters: () -> Unit, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit,
    filters: @Composable () -> Unit
) {
    val colors = LocalLedgerColors.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Column { filters() } }
        if (visible.isEmpty()) item {
            LedgerCard {
                Text(if (hasFilter) "没有符合筛选条件的交易" else "还没有交易记录")
                if (hasFilter) LedgerTextButton(onClick = onResetFilters) { Text("重置筛选") }
                else if (context.permits(LedgerAction.Record)) PrimaryButton(onClick = { onEdit(Editor()) }) { Text("记一笔") }
            }
        }
        items(visible, key = { it.id }) { trade ->
            val input = trade.input
            val product = productNames[input.product_id]
            val note = input.note.trim()
            val longNote = note.length > 36
            var expanded by rememberSaveable(note) { mutableStateOf(false) }
            LedgerCard(
                if (longNote) Modifier.animateContentSize(VestioMotion.reveal()) else Modifier
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (ink, bg) = when (input.kind) {
                        TradeKind.dividend, TradeKind.reinvest -> colors.info to colors.infoBg
                        TradeKind.split, TradeKind.sell -> colors.warn to colors.warnBg
                        else -> MaterialTheme.colorScheme.onPrimaryContainer to MaterialTheme.colorScheme.primaryContainer
                    }
                    Badge(input.kind.label, ink, bg)
                    Spacer(Modifier.weight(1f))
                    when (input.kind) {
                        TradeKind.sell -> Column(horizontalAlignment = Alignment.End) {
                            Meta("人民币已实现盈亏")
                            NumberText(
                                formatAmount(trade.realized_cny, hidden, "CNY", signed = true),
                                NumericTextStyles.Body,
                                if (hidden) Color.Unspecified else pnlColor(trade.realized_cny)
                            )
                        }
                        TradeKind.split -> Badge("${formatQuantity(input.ratio ?: "0", hidden)}×", colors.warn, colors.warnBg)
                        TradeKind.money_update -> NumberText(formatAmount(input.balance, hidden, trade.currency), NumericTextStyles.Body)
                        else -> NumberText(
                            formatAmount(trade.cash_cny ?: trade.cash, hidden, if (trade.cash_cny != null) "CNY" else trade.currency),
                            NumericTextStyles.Body
                        )
                    }
                }
                SectionTitle(product?.name ?: "标的 #${input.product_id}")
                Meta(listOfNotNull(product?.code, accountNames[input.account_id], input.date).joinToString(" · "))
                input.quantity?.let { qty ->
                    val priceText = input.price?.let {
                        " · ${formatAmount(it, hidden, trade.currency, digits = priceDigits(product?.kind ?: AssetKind.us_stock))}"
                    }.orEmpty()
                    ValueRow("份额 · 单价", formatQuantity(qty, hidden) + " 份" + priceText)
                }
                input.ratio?.let { ValueRow("拆股比例", formatQuantity(it, hidden) + " 倍") }
                input.balance?.let { ValueRow("平台余额", formatAmount(it, hidden, trade.currency)) }
                input.income?.let {
                    ValueRow(if (input.income_mode == "incremental") "新增收益" else "累计收益",
                        formatAmount(it, hidden, trade.currency, signed = true))
                }
                if (input.kind != TradeKind.split && input.kind != TradeKind.money_update) {
                    ValueRow("费用 / 税费", formatAmount(input.fee, hidden, trade.currency))
                }
                if (trade.cash != null && input.kind != TradeKind.money_update) {
                    val label = if (input.kind == TradeKind.reinvest) "净再投金额" else "原币发生额"
                    ValueRow("$label · ${trade.currency}", formatAmount(trade.cash, hidden, trade.currency, signed = true))
                    if (trade.currency != "CNY") {
                        ValueRow("业务日 ${trade.currency}/CNY", formatAmount(trade.fx_rate, hidden, digits = 4) +
                            if (trade.business_fx.status == "stale_fallback") " · 沿用" else "")
                    }
                    ValueRow("人民币折算", formatAmount(trade.cash_cny, hidden, "CNY", signed = true))
                }
                if (note.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            note,
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = NumericTextStyles.Meta,
                            maxLines = if (longNote && !expanded) 1 else Int.MAX_VALUE,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (longNote) LedgerTextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起" else "展开")
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    LedgerTextButton(onClick = { onInspect(input.product_id) }) { Text("查看详情") }
                    if (context.permits(LedgerAction.Correct)) LedgerTextButton(onClick = { onEdit(Editor(trade = trade)) }) { Text("更正") }
                }
            }
        }
    }
}
