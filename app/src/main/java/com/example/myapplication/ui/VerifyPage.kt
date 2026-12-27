package com.example.myapplication.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun VerifyPage(
    portfolio: Portfolio, trades: PageRows<Trade>, selectedId: Int?, hidden: Boolean, context: LedgerContext,
    repository: LedgerRepository, revision: Int, onError: (Exception, (String) -> Unit) -> Unit,
    ledgerNames: Map<Int, String> = emptyMap(), onTransfers: (Int) -> Unit,
    onSelect: (Int) -> Unit, onEdit: (Editor) -> Unit
) {
    val choices = (portfolio.positions + portfolio.closed_positions).associateBy { it.product_id }
    val id = selectedId ?: choices.keys.firstOrNull()
    val active = portfolio.positions.find { it.product_id == id }
    val closed = portfolio.closed_positions.find { it.product_id == id }
    val position = active ?: closed
    val accounts = active?.accounts.orEmpty() + closed?.accounts.orEmpty()
    val rows = trades.rows
    val history = remember(position, accounts, rows) { position?.copy(accounts = accounts)?.history(rows.orEmpty()).orEmpty() }
    val limit = rememberSaveable(position?.product_id) { mutableIntStateOf(5) }
    val showLedgerName = context.ledgerId == null
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current

    LazyColumn(
        Modifier.fillMaxSize().navigationBarsPadding(),
        state = pageListState(),
        contentPadding = LocalPagePadding.current,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (position == null) {
            item { BentoCard { Text("录入交易后可在这里核对标的与估值溯源", style = NumericTextStyles.Body) } }
            return@LazyColumn
        }

        // 1. Compact Asset Switcher Segmented Bar
        if (choices.size > 1) {
            item {
                val keys = choices.keys.toList()
                BentoSegmentedBar(
                    options = keys,
                    selected = position.product_id,
                    label = { key ->
                        val item = choices.getValue(key)
                        val base = if (item.kind == AssetKind.money) item.name.take(4) else item.code
                        base + if (portfolio.positions.none { it.product_id == key }) "·清" else ""
                    },
                    onSelect = onSelect,
                    modifier = Modifier.fillMaxWidth(),
                    scrollable = keys.size > 4 || keys.any { choices.getValue(it).code.length > 7 }
                )
            }
        }

        // 2. Bento Overview Zone (Full-Width Hero + 2x2 KPI Mini-Cards)
        item {
            val amount = position.metrics
            val primaryAccount = position.accounts.firstOrNull { it.valuation.status == "pending_valuation" }
                ?: position.accounts.firstOrNull { it.valuation.status == "stale_fallback" }
                ?: position.accounts.firstOrNull()
            val primaryQuote = primaryAccount?.valuation
            val rate = if (hidden || active == null || position.kind == AssetKind.money) null else run {
                val cost = amount.cost_cny?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return@run null
                val profit = amount.unrealized_cny?.toBigDecimalOrNull() ?: return@run null
                val pct = profit.multiply(BigDecimal("100")).divide(cost, 2, RoundingMode.HALF_UP)
                formatAmount(pct.toPlainString(), hidden = false, signed = true) + "%"
            }
            val mergedAvg = remember(accounts, position) {
                if (position.kind == AssetKind.money) null
                else {
                    val qty = amount.quantity?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
                    val costOrig = accounts.mapNotNull { it.metrics.cost?.toBigDecimalOrNull() }
                        .takeIf { it.size == accounts.size }?.fold(BigDecimal.ZERO, BigDecimal::add)
                    if (qty != null && costOrig != null && costOrig.signum() > 0) {
                        costOrig.divide(qty, priceDigits(position.kind), RoundingMode.HALF_UP).toPlainString()
                    } else primaryAccount?.average_cost
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BentoCard(padding = PaddingValues(16.dp), spacing = 8.dp) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "合并市值（CNY）",
                            style = NumericTextStyles.Label,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        when {
                            active == null -> Badge("已清仓", extended.info, extended.infoBg)
                            rate != null -> {
                                val sign = amount.unrealized_cny?.toBigDecimalOrNull()?.signum() ?: 0
                                Badge(
                                    "未实现 $rate",
                                    pnlColor(amount.unrealized_cny).takeOrElse { colors.onSurface },
                                    if (sign > 0) extended.pnlPositiveBg else if (sign < 0) extended.pnlNegativeBg else colors.background
                                )
                            }
                        }
                    }

                    NumberText(
                        text = formatAmount(amount.market_value_cny, hidden, "CNY"),
                        style = NumericTextStyles.Hero,
                        color = colors.onSurface
                    )

                    Meta("${position.kind.label} · ${position.kind.costLabel} · ${accounts.size} 个账户")
                    if (position.currency != "CNY" || position.kind != AssetKind.money) {
                        BentoDivider()
                        if (position.currency != "CNY") {
                            ValueRow("原币市值", formatAmount(amount.market_value, hidden, position.currency))
                        }
                        if (position.kind != AssetKind.money) {
                            ValueRow("持有份额", formatQuantity(amount.quantity, hidden))
                            ValueRow("持仓均价", mergedAvg?.let {
                                formatAmount(it, hidden, position.currency, digits = priceDigits(position.kind))
                            } ?: "—")
                        }
                    }
                    if (active != null && primaryQuote != null && primaryQuote.status != "fresh") {
                        StatusBanner(
                            if (primaryQuote.value == null) "待估值，尚无可用报价" else "沿用前值 · ${primaryQuote.business_date ?: "日期待更新"}",
                            warn = true
                        )
                    }
                    if (active != null && closed != null) {
                        BentoDivider()
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Badge("含已清仓账户", extended.info, extended.infoBg)
                            NumberText(
                                "已清仓总盈亏 ${formatAmount(closed.metrics.total_pnl_cny, hidden, "CNY", signed = true)}",
                                NumericTextStyles.Meta,
                                if (hidden) colors.onSurfaceVariant else pnlColor(closed.metrics.total_pnl_cny).takeOrElse { colors.onSurface }
                            )
                        }
                    }
                }

                // 2x2 Bento KPI Mini-Cards
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VerifyKpiCard(
                        label = "未实现盈亏",
                        value = formatAmount(amount.unrealized_cny, hidden, "CNY", signed = true),
                        valueColor = if (hidden) colors.onSurface else pnlColor(amount.unrealized_cny).takeOrElse { colors.onSurface },
                        sub = if (position.currency != "CNY") formatAmount(amount.unrealized, hidden, position.currency, signed = true) else "人民币口径",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    VerifyKpiCard(
                        label = "已实现盈亏",
                        value = formatAmount(amount.realized_cny, hidden, "CNY", signed = true),
                        valueColor = if (hidden) colors.onSurface else pnlColor(amount.realized_cny).takeOrElse { colors.onSurface },
                        sub = position.kind.costLabel,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VerifyKpiCard(
                        label = "累计净分红",
                        value = formatAmount(amount.dividends_cny, hidden, "CNY"),
                        valueColor = colors.onSurface,
                        sub = if (position.currency != "CNY") formatAmount(amount.dividends, hidden, position.currency) else "税后净额",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    VerifyKpiCard(
                        label = if (position.kind == AssetKind.money) "最近平台校对" else "最新采用价",
                        value = if (position.kind == AssetKind.money) (primaryQuote?.business_date ?: "待校对")
                        else formatAmount(primaryQuote?.value, hidden, position.currency, digits = priceDigits(position.kind)),
                        valueColor = colors.onSurface,
                        sub = listOfNotNull(
                            primaryQuote?.business_date?.takeUnless { position.kind == AssetKind.money },
                            primaryQuote?.session,
                            primaryQuote?.source?.let { if (it == "manual") "平台手填" else it }
                        ).joinToString(" · ").ifBlank { "等待行情" },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            }
        }

        // 3. Price & Return Chart Card
        if (!hidden && position.kind != AssetKind.money) {
            item {
                if (repository is RemoteLedgerRepository) {
                    key(repository.api, context.ledgerId, portfolio.ledger_ids, position.product_id) {
                        ProductChartCard(repository.api, context, position, revision, portfolio.ledger_ids, ledgerNames, onError)
                    }
                } else {
                    BentoCard { Meta("走势与收益曲线需要连接在线账本。请在设置中切换数据源。") }
                }
            }
        }

        // 4. Cross-Account Breakdown & Collapsible Cost Lots
        item {
            Text(
                "账户持仓与成本批次 · ${accounts.size} 个账户",
                style = NumericTextStyles.Label,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
            )
        }
        items(accounts, key = { it.account_id }) { account ->
            val isClosedAccount = closed?.accounts?.contains(account) == true
            val amount = account.metrics
            val currency = position.currency
            var showLots by rememberSaveable(account.account_id) { mutableStateOf(accounts.firstOrNull() == account) }

            BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            accountLabel(account.platform, account.account_name),
                            style = NumericTextStyles.Amount,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isClosedAccount) Badge("已清仓", extended.info, extended.infoBg)
                    }
                    if (account.lots.isNotEmpty()) {
                        Text(
                            text = if (showLots) "收起批次 ▴" else "展开批次 ▾",
                            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.tapTarget { showLots = !showLots }
                        )
                    }
                }

                if (showLedgerName) Meta(ledgerNames[account.ledger_id] ?: "账本 #${account.ledger_id}")
                if (account.transfer_count > 0) {
                    Meta("本账户转仓 ${account.transfer_count} 笔 · 最近 ${account.last_transfer_date ?: "—"}")
                    LedgerTextButton(onClick = { onTransfers(position.product_id) }) { Text("查看该标的全部转仓 ›") }
                }
                ValueRow("人民币市值", formatAmount(amount.market_value_cny, hidden, "CNY"))
                if (position.kind == AssetKind.money) {
                    ValueRow("累计收益", formatAmount(account.money_income, hidden, currency, signed = true))
                } else {
                    ValueRow("持有份额", formatQuantity(amount.quantity, hidden))
                    ValueRow("持仓均价", account.average_cost?.let {
                        formatAmount(it, hidden, currency, digits = priceDigits(position.kind))
                    } ?: "—")
                }
                BentoDashedDivider()
                ValueRow(
                    "未实现盈亏", formatAmount(amount.unrealized_cny, hidden, "CNY", signed = true),
                    if (hidden) colors.onSurfaceVariant else pnlColor(amount.unrealized_cny)
                )
                ValueRow(
                    "已实现盈亏", formatAmount(amount.realized_cny, hidden, "CNY", signed = true),
                    if (hidden) colors.onSurfaceVariant else pnlColor(amount.realized_cny)
                )
                ValueRow("累计净分红", formatAmount(amount.dividends_cny, hidden, "CNY"))
                ValueRow(
                    "总盈亏", formatAmount(amount.total_pnl_cny, hidden, "CNY", signed = true),
                    if (hidden) colors.onSurfaceVariant else pnlColor(amount.total_pnl_cny)
                )

                if (position.kind == AssetKind.money) {
                    account.public_yield?.let { yield ->
                        ValueRow("万份收益 · 公开参考", formatAmount(yield.value, hidden, "CNY", digits = 4))
                        ValueRow("七日年化 · 公开参考", yield.annualized?.let { "$it%" } ?: "待更新")
                    }
                }

                if (account.lots.isNotEmpty()) {
                    AnimatedVisibility(
                        visible = showLots,
                        enter = VestioMotion.expand,
                        exit = VestioMotion.collapse
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(colors.background)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (position.kind == AssetKind.us_stock || position.kind == AssetKind.hk_stock) {
                                    "FIFO 剩余成本批次 (${account.lots.size})"
                                } else "加权平均成本池",
                                style = NumericTextStyles.Micro.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurfaceVariant
                            )
                            account.lots.forEachIndexed { idx, lot ->
                                val kind = TradeKind.entries.firstOrNull { it.name == lot.kind }?.label ?: "平均成本池"
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("${lot.date} $kind", style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium), color = colors.onSurface)
                                        Text("余 ${formatQuantity(lot.quantity, hidden)}", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "${formatAmount(lot.unit_cost, hidden, currency, digits = priceDigits(position.kind))} · 汇率 ${formatAmount(lot.fx_rate, hidden, digits = 4)}",
                                            style = NumericTextStyles.Micro,
                                            color = colors.onSurfaceVariant
                                        )
                                        Text(
                                            "成本 ${formatAmount(lot.cost_cny, hidden, "CNY")}",
                                            style = NumericTextStyles.Micro,
                                            color = colors.onSurfaceVariant
                                        )
                                    }
                                }
                                if (idx < account.lots.lastIndex) BentoDivider()
                            }
                        }
                    }
                }

                account.reinvestments.forEach {
                    Meta("${it.date} · 分红再投新增 ${formatQuantity(it.quantity, hidden)} 份")
                }
            }
        }

        // 5. Valuation Provenance Bento Card(s)
        if (active != null) {
            item {
                Text(
                    "估值溯源与状态",
                    style = NumericTextStyles.Label,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                )
            }
            items(active.accounts, key = { "valuation-${it.account_id}" }) { account ->
                val quote = account.valuation
                BentoCard(padding = PaddingValues(16.dp), spacing = 8.dp) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (active.accounts.size > 1) account.account_name else "估值明细",
                            modifier = Modifier.weight(1f),
                            style = NumericTextStyles.Amount,
                            color = colors.onSurface
                        )
                        Badge(
                            text = if (account.snapshot_ready) "今日快照已落库" else "今日待记录",
                            ink = if (account.snapshot_ready) extended.success else extended.warn,
                            background = if (account.snapshot_ready) extended.successBg else extended.warnBg
                        )
                    }
                    ProvenanceRow(
                        "当前采用价格/净值",
                        formatAmount(quote.value, hidden, position.currency, digits = priceDigits(position.kind))
                    )
                    if (quote.splitFactor != null) Meta("已按拆股比例调整历史报价")
                    BentoDivider()
                    ProvenanceRow(
                        "来源与所属时间",
                        listOfNotNull(
                            quote.session,
                            quote.source?.let { if (it == "manual") "平台手填" else it },
                            quote.business_date,
                            quote.as_of?.let(::displayTimestamp)
                        ).joinToString(" · ").ifBlank { "等待下次拉取" }
                    )
                    BentoDivider()
                    ProvenanceRow("服务端获取时间", quote.fetched_at?.let(::displayTimestamp) ?: "待获取")
                    BentoDivider()
                    ProvenanceRow(
                        if (position.currency == "CNY") "人民币折算汇率" else "${position.currency}/CNY",
                        if (position.currency == "CNY") "原币无需折算"
                        else "${formatAmount(account.fx.value, hidden, digits = 4)} · ${account.fx.source ?: "等待参考汇率"} · ${account.fx.label}"
                    )
                    if (position.currency != "CNY") {
                        BentoDivider()
                        ProvenanceRow("汇率业务日 / 获取", "${account.fx.business_date ?: "待获取"} · ${account.fx.fetched_at?.let(::displayTimestamp) ?: "待获取"}")
                    }
                    if (quote.status != "fresh") {
                        StatusBanner(
                            if (quote.value == null) "待估值 · 正在等待下次行情或净值拉取" else "沿用历史有效值 · ${quote.business_date.orEmpty()}",
                            warn = true
                        )
                    }
                }
            }
        }

        // 6. Full Investment History (Decision 3: Retained in Swiss Bento style)
        item {
            Text(
                if (rows == null) "交易历史" else "交易历史 · ${history.size} 笔",
                style = NumericTextStyles.Label,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
            )
        }
        if (rows == null) item { BentoCard { ResourceStatus(trades) } }
        else if (history.isEmpty()) {
            item { BentoCard { Meta("暂无交易记录") } }
        }
        items(history.take(limit.intValue), key = { "history-${it.first.id}" }) { (trade, account) ->
            BentoCard(padding = PaddingValues(14.dp), spacing = 8.dp) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val (ink, bg) = tradeKindColors(trade.input.kind, extended)
                        Badge(trade.input.kind.label, ink, bg)
                        Text(trade.input.date, style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium), color = colors.onSurface)
                    }
                    val ledgerSuffix = if (showLedgerName) " · ${ledgerNames[account.ledger_id] ?: "账本"}" else ""
                    Text(
                        accountLabel(account.platform, account.account_name) + ledgerSuffix,
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                        style = NumericTextStyles.Meta,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.End
                    )
                }
                BentoDivider()
                trade.historyFields(hidden).forEach { (label, value) -> ValueRow(label, value) }
                if (trade.input.note.isNotBlank()) TradeNote(trade, hidden)
                if (context.permits(LedgerAction.Record)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        LedgerTextButton(onClick = {
                            onEdit(Editor(trade.input.kind, trade.input.product_id, trade.input.account_id, trade))
                        }) { Text("更正", style = NumericTextStyles.Meta) }
                    }
                }
            }
        }
        if (history.size > limit.intValue) {
            item {
                BentoOutlinedButton(
                    onClick = { limit.intValue += 20 },
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 40.dp
                ) {
                    Text("查看更多交易（剩余 ${history.size - limit.intValue} 笔）", style = NumericTextStyles.Label)
                }
            }
        }
    }
}

@Composable
private fun VerifyKpiCard(
    label: String,
    value: String,
    valueColor: Color,
    sub: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    BentoCard(
        modifier = modifier,
        padding = PaddingValues(12.dp),
        spacing = 4.dp
    ) {
        Text(label, style = NumericTextStyles.Meta, color = colors.onSurfaceVariant, maxLines = 1)
        NumberText(value, NumericTextStyles.Section, valueColor)
        Text(sub, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun ProvenanceRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = NumericTextStyles.Meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End
        )
    }
}

/** 交易类型的颜色与涨跌配色无关，避免卖出或分红被误读为盈亏。 */
internal fun tradeKindColors(kind: TradeKind, extended: LedgerExtendedColors): Pair<Color, Color> = when (kind) {
    TradeKind.sell, TradeKind.money_update -> extended.monoInk to extended.monoBg
    TradeKind.buy, TradeKind.opening -> extended.info to extended.infoBg
    TradeKind.dividend, TradeKind.reinvest -> extended.dividend to extended.dividendBg
    TradeKind.split -> extended.split to extended.splitBg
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
            }
            if (kind == TradeKind.sell) add("人民币已实现盈亏" to formatAmount(realized_cny, hidden, "CNY", signed = true))
        }
    }
}
