package com.example.myapplication.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*

@Composable
internal fun VerifyPage(
    portfolio: Portfolio, trades: List<Trade>, selectedId: Int?, hidden: Boolean, context: LedgerContext,
    repository: LedgerRepository, revision: Int, onError: (Exception, (String) -> Unit) -> Unit,
    ledgerNames: Map<Int, String> = emptyMap(),
    onSelect: (Int) -> Unit, onEdit: (Editor) -> Unit
) {
    val choices = (portfolio.positions + portfolio.closed_positions).associateBy { it.product_id }
    val id = selectedId?.takeIf { it in choices } ?: choices.keys.firstOrNull()
    val active = portfolio.positions.find { it.product_id == id }
    val closed = portfolio.closed_positions.find { it.product_id == id }
    val position = active ?: closed
    val accounts = active?.accounts.orEmpty() + closed?.accounts.orEmpty()
    val history = remember(position, accounts, trades) { position?.copy(accounts = accounts)?.history(trades).orEmpty() }
    val limit = rememberSaveable(position?.product_id) { mutableIntStateOf(5) }
    val showLedgerName = context.ledgerId == null
    LazyColumn(Modifier.fillMaxSize(), state = pageListState(), contentPadding = LocalPagePadding.current,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (position == null) {
            item { LedgerCard { Text("录入交易后可在这里核对标的与估值溯源") } }
            return@LazyColumn
        }
        if (choices.size > 1) {
            item {
                Chips(choices.keys.toList(), position.product_id, { key ->
                    choices.getValue(key).code + if (portfolio.positions.none { it.product_id == key }) " · 已清仓" else ""
                }, onSelect)
            }
        }
        item {
            LedgerCard {
                SectionTitle("${position.name}  ${position.code}")
                Meta("${position.kind.label} · ${position.kind.costLabel}")
                val colors = LocalLedgerColors.current
                if (active == null) Badge("已清仓", colors.info, colors.infoBg)
                else if (closed != null) Meta("持仓账户")
                val amount = position.metrics
                NumberText(formatAmount(amount.market_value_cny, hidden, "CNY"), NumericTextStyles.Amount)
                ValueRow("原币市值", formatAmount(amount.market_value, hidden, position.currency))
                ValueRow("未实现盈亏", formatAmount(amount.unrealized_cny, hidden, "CNY", signed = true), if (hidden) androidx.compose.ui.graphics.Color.Unspecified else pnlColor(amount.unrealized_cny))
                HistoryAmounts(amount, hidden)
                if (active != null && closed != null) {
                    Badge("已清仓", colors.info, colors.infoBg)
                    HistoryAmounts(closed.metrics, hidden)
                }
                if (context.permits(LedgerAction.Record)) {
                    val kind = if (position.kind == AssetKind.money) TradeKind.money_update else TradeKind.buy
                    LedgerTextButton(onClick = { onEdit(Editor(kind, position.product_id, position.accounts.first().account_id)) }) {
                        AppIcon(VestioIcon.Plus, tier = IconTier.Xs, strokeWidth = 2.1f)
                        Spacer(Modifier.width(4.dp))
                        Text(if (position.kind == AssetKind.money) "更新余额" else "记录该标的")
                    }
                }
            }
        }
        if (!hidden && position.kind != AssetKind.money) {
            item {
                if (repository is RemoteLedgerRepository) {
                    androidx.compose.runtime.key(repository.api, context.ledgerId, position.product_id) {
                        ProductChartCard(repository.api, context, position, revision, ledgerNames, onError)
                    }
                } else LedgerCard { Meta("走势与收益曲线需要连接在线账本。请在设置中切换数据源。") }
            }
        }
        item { SectionTitle("投资历史 · ${history.size} 笔") }
        if (history.isEmpty()) item { Meta("暂无交易记录") }
        items(history.take(limit.intValue), key = { "history-${it.first.id}" }) { (trade, account) ->
            LedgerCard {
                SectionTitle("${trade.input.kind.label} · ${trade.input.date} · ${trade.currency}")
                val ledgerSuffix = if (showLedgerName) " · ${ledgerNames[account.ledger_id] ?: "账本"}" else ""
                Meta("${account.platform} / ${account.account_name}$ledgerSuffix")
                trade.historyFields(hidden).forEach { (label, value) -> ValueRow(label, value) }
            }
        }
        if (history.size > limit.intValue) item {
            LedgerTextButton(onClick = { limit.intValue += 20 }) {
                Text("查看更多交易（剩余 ${history.size - limit.intValue} 笔）")
            }
        }
        item { SectionTitle("跨账户持仓与成本") }
        items(accounts, key = { it.account_id }) { account ->
            LedgerCard {
                val amount = account.metrics
                val currency = position.currency
                SectionTitle(account.account_name)
                if (closed?.accounts?.contains(account) == true) Meta("已清仓")
                if (position.kind != AssetKind.money) {
                    ValueRow("持仓份额", formatQuantity(amount.quantity, hidden))
                    ValueRow("原币均价", account.average_cost?.let {
                        formatAmount(it, hidden, currency, digits = priceDigits(position.kind))
                    } ?: "—")
                }
                ValueRow("原币市值", formatAmount(amount.market_value, hidden, currency))
                ValueRow("人民币市值", formatAmount(amount.market_value_cny, hidden, "CNY"))
                ValueRow("未实现盈亏 · 原币", formatAmount(amount.unrealized, hidden, currency, signed = true), if (hidden) androidx.compose.ui.graphics.Color.Unspecified else pnlColor(amount.unrealized))
                ValueRow("未实现盈亏 · 人民币", formatAmount(amount.unrealized_cny, hidden, "CNY", signed = true), if (hidden) androidx.compose.ui.graphics.Color.Unspecified else pnlColor(amount.unrealized_cny))
                ValueRow("已实现盈亏 · 原币", formatAmount(amount.realized, hidden, currency, signed = true), if (hidden) androidx.compose.ui.graphics.Color.Unspecified else pnlColor(amount.realized))
                ValueRow("已实现盈亏 · 人民币", formatAmount(amount.realized_cny, hidden, "CNY", signed = true), if (hidden) androidx.compose.ui.graphics.Color.Unspecified else pnlColor(amount.realized_cny))
                if (currency != "CNY") {
                    ValueRow("净分红 · 原币", formatAmount(amount.dividends, hidden, currency))
                }
                ValueRow("净分红 · 人民币", formatAmount(amount.dividends_cny, hidden, "CNY"))
                ValueRow("总盈亏 · 人民币", formatAmount(amount.total_pnl_cny, hidden, "CNY", signed = true), if (hidden) androidx.compose.ui.graphics.Color.Unspecified else pnlColor(amount.total_pnl_cny))
                if (position.kind == AssetKind.money) {
                    ValueRow("最近平台校对", account.valuation.business_date ?: "待校对")
                    ValueRow("累计收益", formatAmount(account.money_income, hidden, currency))
                    account.public_yield?.let { yield ->
                        ValueRow("万份收益 · 公开参考", formatAmount(yield.value, hidden, "CNY", digits = 4))
                        ValueRow("七日年化 · 公开参考", yield.annualized?.let { "$it%" } ?: "待更新")
                    }
                }
                if (account.lots.isNotEmpty()) {
                    var showLots by rememberSaveable(account.account_id) { mutableStateOf(true) }
                    val chevronAngle by animateFloatAsState(if (showLots) 180f else 0f, animationSpec = VestioMotion.switch(), label = "LotsChevron")
                    LedgerTextButton(onClick = { showLots = !showLots }) {
                        AppIcon(
                            VestioIcon.ChevronDown,
                            tier = IconTier.Xs,
                            modifier = Modifier.graphicsLayer { rotationZ = chevronAngle }
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (position.kind == AssetKind.us_stock || position.kind == AssetKind.hk_stock) "FIFO 剩余成本批次 (${account.lots.size})" else "加权平均成本池")
                    }
                    AnimatedVisibility(
                        visible = showLots,
                        enter = VestioMotion.expand,
                        exit = VestioMotion.collapse
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            account.lots.forEach { lot ->
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                val kind = TradeKind.entries.firstOrNull { it.name == lot.kind }?.label ?: "平均成本池"
                                Meta("$kind · ${lot.date} · 剩余 ${formatQuantity(lot.quantity, hidden)}")
                                ValueRow("单位成本 · 业务日汇率",
                                    "${formatAmount(lot.unit_cost, hidden, currency, digits = priceDigits(position.kind))} · ${formatAmount(lot.fx_rate, false, digits = 4)}")
                                ValueRow("剩余人民币成本", formatAmount(lot.cost_cny, hidden, "CNY"))
                            }
                        }
                    }
                }
                account.reinvestments.forEach {
                    Meta("${it.date} · 分红再投新增 ${formatQuantity(it.quantity, hidden)} 份")
                }
            }
        }
        if (active == null) return@LazyColumn
        item { SectionTitle("估值溯源") }
        items(active.accounts, key = { "valuation-${it.account_id}" }) { account ->
            LedgerCard {
                val quote = account.valuation
                SectionTitle(account.account_name)
                ValueRow("当前采用价格/净值",
                    formatAmount(quote.value, hidden, position.currency, digits = priceDigits(position.kind)))
                if (quote.splitFactor != null) Meta("已按拆股比例调整历史报价")
                ValueRow("来源与所属时间", listOfNotNull(quote.session, quote.source?.let { if (it == "manual") "平台手填" else it },
                    quote.business_date, quote.as_of?.let(::displayTimestamp)).joinToString(" · ").ifBlank { "等待下次拉取" })
                ValueRow("服务端获取时间", quote.fetched_at?.let(::displayTimestamp) ?: "待获取")
                ValueRow(if (position.currency == "CNY") "人民币折算汇率" else "${position.currency}/CNY", if (position.currency == "CNY") "原币无需折算" else
                    "${formatAmount(account.fx.value, false, digits = 4)} · ${account.fx.source ?: "等待参考汇率"} · ${account.fx.label}")
                if (position.currency != "CNY") {
                    ValueRow("汇率业务日", account.fx.business_date ?: "待获取")
                    ValueRow("汇率获取时间", account.fx.fetched_at?.let(::displayTimestamp) ?: "待获取")
                }
                ValueRow("每日快照状态", if (account.snapshot_ready) "今日已记录" else "今日待记录")
                if (quote.status != "fresh") StatusBanner(
                    if (quote.value == null) "待估值 · 正在等待下次行情或净值拉取" else "沿用历史有效值 · ${quote.business_date.orEmpty()}",
                    warn = true
                )
            }
        }
    }
}

private val timeZoneSuffix = Regex("(Z|[+-][0-9]{2}:[0-9]{2})$")

private fun displayTimestamp(value: String): String {
    if ('T' !in value) return value
    val zone = timeZoneSuffix.find(value)?.value
    return listOfNotNull(value.take(16).replace('T', ' '), zone).joinToString(" ")
}

// Both repositories return trades in descending date and id order.
internal fun Position.history(trades: List<Trade>): List<Pair<Trade, AccountPosition>> {
    val byAccount = accounts.associateBy { it.account_id }
    return trades.mapNotNull { trade ->
        if (trade.input.product_id != product_id) null
        else byAccount[trade.input.account_id]?.let { trade to it }
    }
}

internal fun Trade.historyFields(hidden: Boolean): List<Pair<String, String>> = buildList {
    fun field(label: String, value: String?) {
        if (value != null) add(label to formatQuantity(value, hidden))
    }
    with(input) {
        field("份额", quantity)
        field("单价", price)
        field(if (kind == TradeKind.opening) "期初总成本" else "分红金额", amount)
        field("拆股倍数", ratio)
        field("平台余额", balance)
        field(if (income_mode == "incremental") "新增收益" else "累计收益", income)
        if (kind != TradeKind.split && kind != TradeKind.money_update) {
            field("费用 / 税费", fee)
            field(if (kind == TradeKind.reinvest) "净再投金额" else "原币发生额", cash)
            if (currency != "CNY") {
                add("$currency/CNY · ${business_fx.label}" to formatAmount(fx_rate, hidden, digits = 4))
                add("人民币折算" to formatAmount(cash_cny, hidden, "CNY"))
                if (kind == TradeKind.sell) add("人民币已实现盈亏" to formatAmount(realized_cny, hidden, "CNY", signed = true))
            }
        }
    }
}
