@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.unit.sp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*

private enum class TradeFilter(val label: String, val shortLabel: String, vararg val kinds: TradeKind) {
    All("全部", "全部"),
    Buy("买入", "买入", TradeKind.buy),
    Sell("卖出", "卖出", TradeKind.sell),
    Dividend("分红", "分红", TradeKind.dividend),
    Opening("期初持仓", "期初", TradeKind.opening),
    Reinvest("分红再投", "再投", TradeKind.reinvest),
    Split("拆股", "拆股", TradeKind.split),
    Money("货基更新", "货基", TradeKind.money_update)
}

private val PrimaryTradeTabs = listOf(TradeFilter.All, TradeFilter.Buy, TradeFilter.Sell, TradeFilter.Dividend)
private val ExtraTradeFilters = listOf(TradeFilter.Opening, TradeFilter.Reinvest, TradeFilter.Split, TradeFilter.Money)

@Composable
internal fun TradesPage(
    trades: List<Trade>, accounts: List<Account>, products: List<Product>,
    context: LedgerContext, hidden: Boolean, closed: List<Position>,
    ledgerNames: Map<Int, String>, onTransfers: (Int) -> Unit,
    initialClosed: Boolean = false, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit, onFunds: () -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(TradeFilter.All) }
    var accountId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showClosed by rememberSaveable(initialClosed) { mutableStateOf(initialClosed) }
    var productId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showMoreTypes by rememberSaveable { mutableStateOf(false) }
    var showAccountSheet by rememberSaveable { mutableStateOf(false) }
    var showProductSheet by rememberSaveable { mutableStateOf(false) }

    fun resetFilters() {
        filter = TradeFilter.All
        accountId = null
        productId = null
    }

    val visible = remember(trades, productId, filter, accountId) {
        trades.filter {
            (productId == null || it.input.product_id == productId) &&
                (filter == TradeFilter.All || it.input.kind in filter.kinds) &&
                (accountId == null || it.input.account_id == accountId)
        }
    }
    val accountLabels = remember(accounts, ledgerNames) { accountLabels(accounts, ledgerNames) }
    val productNames = remember(products) { products.associateBy { it.id } }
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current

    AnimatedContent(
        targetState = showClosed,
        transitionSpec = { fadeIn(VestioMotion.switch()) togetherWith fadeOut(VestioMotion.dismiss()) },
        label = "TradesScopeSwitch"
    ) { closedMode ->
        if (closedMode) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = pageListState(),
                contentPadding = LocalPagePadding.current,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActivitySwitch(false, onFunds)
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "已清仓标的 (${closed.size})",
                                style = NumericTextStyles.Amount,
                                color = colors.onSurface
                            )
                            Text(
                                "返回交易历史",
                                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.tapTarget { showClosed = false }
                            )
                        }
                    }
                }
                if (closed.isEmpty()) {
                    item { BentoCard { Meta("暂无已清仓标的") } }
                }
                items(closed, key = { it.product_id }) { p ->
                    BentoCard(Modifier.animateItem(), padding = PaddingValues(16.dp), spacing = 10.dp) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssetMonogram(p.kind, size = 32.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(p.name, style = NumericTextStyles.Amount, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Meta("${p.code} · ${p.accounts.joinToString("、") { it.platform }}")
                            }
                            Badge("已清仓", extended.info, extended.infoBg)
                        }
                        BentoDashedDivider()
                        HistoryAmounts(p.metrics, hidden)
                        if (p.transfer_count > 0) {
                            LedgerTextButton(onClick = { onTransfers(p.product_id) }) {
                                Text("查看转仓 ${p.transfer_count} 笔 · 最近 ${p.last_transfer_date ?: "—"} ›")
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Meta("交易 ${p.trade_count ?: "—"} 笔")
                                p.last_trade_date?.let { Meta("最后交易 $it") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    "筛选交易",
                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                    color = colors.onSurface,
                                    modifier = Modifier.tapTarget {
                                        accountId = null
                                        filter = TradeFilter.All
                                        productId = p.product_id
                                        showClosed = false
                                    }
                                )
                                Text(
                                    "查看详情",
                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                    color = colors.onSurface,
                                    modifier = Modifier.tapTarget { onInspect(p.product_id) }
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val hasFilter = filter != TradeFilter.All || accountId != null || productId != null
            val grouped = remember(visible) {
                visible.groupBy {
                    val d = it.input.date
                    if (d.length >= 7) "${d.take(4)}年${d.substring(5, 7)}月" else "其他日期"
                }
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                state = pageListState(),
                contentPadding = LocalPagePadding.current,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActivitySwitch(false, onFunds)
                        if (trades.isNotEmpty()) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val extraActive = filter in ExtraTradeFilters
                                BentoSegmentedBar(
                                    options = PrimaryTradeTabs,
                                    selected = filter,
                                    label = { it.shortLabel },
                                    onSelect = { filter = it },
                                    modifier = Modifier.weight(1f)
                                )
                                BentoDropdownButton(
                                    text = if (extraActive) filter.label else "更多类型",
                                    active = extraActive,
                                    onClick = { showMoreTypes = true }
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BentoDropdownButton(
                                    text = productNames[productId]?.name ?: "全部标的",
                                    active = productId != null,
                                    onClick = { showProductSheet = true },
                                    modifier = Modifier.weight(1f)
                                )
                                BentoDropdownButton(
                                    text = accountLabels[accountId] ?: "全部账户",
                                    active = accountId != null,
                                    onClick = { showAccountSheet = true },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    if (hasFilter) "筛选结果共 ${visible.size} 笔" else "共 ${visible.size} 笔交易 · 最新在前",
                                    style = NumericTextStyles.Meta,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                if (hasFilter && visible.isNotEmpty()) {
                                    Text(
                                        "重置筛选",
                                        style = NumericTextStyles.Label,
                                        color = extended.info,
                                        modifier = Modifier.tapTarget { resetFilters() }
                                    )
                                }
                                if (closed.isNotEmpty()) {
                                    Text(
                                        "已清仓标的 ${closed.size} ›",
                                        style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurfaceVariant,
                                        modifier = Modifier.tapTarget { showClosed = true }
                                    )
                                }
                            }
                        }
                    }
                }

                if (visible.isEmpty()) {
                    item {
                        BentoCard {
                            Text(
                                if (hasFilter) "没有符合筛选条件的交易" else "还没有交易记录",
                                style = NumericTextStyles.Amount,
                                color = colors.onSurface
                            )
                            if (hasFilter) {
                                BentoOutlinedButton(onClick = ::resetFilters, modifier = Modifier.fillMaxWidth(), minHeight = 44.dp) {
                                    Text("重置筛选", style = NumericTextStyles.Label)
                                }
                            } else if (context.permits(LedgerAction.Record)) {
                                PrimaryButton(onClick = { onEdit(Editor()) }, modifier = Modifier.fillMaxWidth()) {
                                    Text("记一笔")
                                }
                            }
                        }
                    }
                }

                grouped.forEach { (monthLabel, monthTrades) ->
                    item(key = "month-$monthLabel") {
                        Text(
                            "$monthLabel · ${monthTrades.size} 笔",
                            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp, start = 2.dp)
                        )
                    }
                    items(monthTrades, key = { it.id }) { trade ->
                        TransactionBentoCard(
                            trade = trade,
                            product = productNames[trade.input.product_id],
                            accountLabel = accountLabels[trade.input.account_id] ?: "账户 #${trade.input.account_id}",
                            context = context,
                            hidden = hidden,
                            onInspect = { onInspect(trade.input.product_id) },
                            onEdit = { onEdit(Editor(trade = trade)) }
                        )
                    }
                }
            }
        }
    }

    if (showMoreTypes) {
        TradeFilterSheet(
            title = "更多交易类型",
            options = ExtraTradeFilters,
            selected = filter,
            label = { it.label },
            onDismiss = { showMoreTypes = false },
            onSelect = { filter = it; showMoreTypes = false }
        )
    }
    if (showAccountSheet) {
        TradeFilterSheet(
            title = "按投资账户筛选",
            options = listOf(null) + accounts,
            selected = accounts.firstOrNull { it.id == accountId },
            label = { it?.let { account -> accountLabels[account.id] } ?: "全部账户" },
            onDismiss = { showAccountSheet = false },
            onSelect = { accountId = it?.id; showAccountSheet = false }
        )
    }
    if (showProductSheet) {
        TradeFilterSheet(
            title = "按标的筛选",
            options = listOf(null) + products,
            selected = productNames[productId],
            label = { it?.name ?: "全部标的" },
            subtitle = { it?.let { p -> "${p.code} · ${p.kind.label}" } },
            onDismiss = { showProductSheet = false },
            onSelect = { productId = it?.id; showProductSheet = false }
        )
    }
}

@Composable
private fun <T> TradeFilterSheet(
    title: String, options: List<T>, selected: T, label: (T) -> String,
    subtitle: (T) -> String? = { null }, onDismiss: () -> Unit, onSelect: (T) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    BentoSheet(onDismissRequest = onDismiss) {
        Text(title, style = NumericTextStyles.Section, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().selectableGroup().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)
        ) {
            items(options) { option ->
                val active = selected == option
                Row(
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                        .background(if (active) colors.background else Color.Transparent)
                        .selectable(selected = active, role = Role.RadioButton) { onSelect(option) }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(label(option), style = NumericTextStyles.Amount, color = colors.onSurface)
                        subtitle(option)?.let { Meta(it) }
                    }
                    RadioButton(selected = active, onClick = null)
                }
            }
        }
    }
}

@Composable
private fun TransactionBentoCard(
    trade: Trade,
    product: Product?,
    accountLabel: String,
    context: LedgerContext,
    hidden: Boolean,
    onInspect: () -> Unit,
    onEdit: () -> Unit
) {
    val input = trade.input
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val note = input.note.trim()
    val longNote = note.length > 36

    val (badgeInk, badgeBg) = tradeKindColors(input.kind, extended)
    val headline: Pair<String, Color> = when (input.kind) {
        TradeKind.sell -> "已实现 ${formatAmount(trade.realized_cny, hidden, "CNY", signed = true)}" to
            if (hidden) colors.onSurfaceVariant else pnlColor(trade.realized_cny).takeOrElse { colors.onSurface }
        TradeKind.split -> "${formatQuantity(input.ratio ?: "0", hidden)}×" to colors.onSurface
        TradeKind.money_update -> formatAmount(input.balance, hidden, trade.currency) to colors.onSurface
        TradeKind.dividend -> formatAmount(trade.cash_cny ?: trade.cash, hidden, if (trade.cash_cny != null) "CNY" else trade.currency, signed = true) to
            if (hidden) colors.onSurfaceVariant else colors.onSurface
        else -> formatAmount(trade.cash_cny ?: trade.cash, hidden, if (trade.cash_cny != null) "CNY" else trade.currency) to colors.onSurface
    }

    val col1: Pair<String, String>
    val col2: Pair<String, String>
    val col3: Pair<String, String>
    val shortDate = input.date
    val fxSuffix = if (trade.currency == "CNY") shortDate
    else "$shortDate · ${formatAmount(trade.fx_rate, hidden, digits = 4)}" +
        if (trade.business_fx.status == "stale_fallback") "（沿用）" else ""

    when (input.kind) {
        TradeKind.money_update -> {
            col1 = "最新余额" to formatAmount(input.balance, hidden, trade.currency)
            col2 = (if (input.income_mode == "incremental") "新增收益" else "累计收益") to
                formatAmount(input.income, hidden, trade.currency, signed = true)
            col3 = "校对日期" to shortDate
        }
        TradeKind.dividend -> {
            col1 = "税后净分红" to formatAmount(trade.cash, hidden, trade.currency)
            col2 = "预扣税费" to formatAmount(input.fee, hidden, trade.currency)
            col3 = (if (trade.currency == "CNY") "到账日期" else "到账 / 汇率") to fxSuffix
        }
        TradeKind.split -> {
            col1 = "拆股比例" to "${formatQuantity(input.ratio ?: "0", hidden)} 倍"
            col2 = "标的币种" to trade.currency
            col3 = "生效日期" to shortDate
        }
        else -> {
            val digits = priceDigits(product?.kind ?: AssetKind.us_stock)
            val qtyPrice = buildList {
                input.quantity?.let { add(formatQuantity(it, hidden)) }
                input.price?.let { add(formatAmount(it, hidden, trade.currency, digits = digits)) }
            }.joinToString(" · ").ifEmpty { "—" }
            col1 = (if (input.kind == TradeKind.opening) "期初份额 / 价" else "成交 / 单价") to qtyPrice
            val origLabel = when (input.kind) {
                TradeKind.sell -> "原币净入 / 费"
                TradeKind.reinvest -> "再投金额 / 费"
                else -> "原币 / 费用"
            }
            val origVal = "${formatAmount(trade.cash, hidden, trade.currency)} · 费${formatAmount(input.fee, hidden, trade.currency)}"
            col2 = origLabel to origVal
            col3 = (if (trade.currency == "CNY") "交易日期" else "日期 / 汇率") to fxSuffix
        }
    }

    BentoCard(
        modifier = if (longNote) Modifier.animateContentSize(VestioMotion.reveal()) else Modifier,
        padding = PaddingValues(16.dp),
        spacing = 10.dp
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Badge(input.kind.label, badgeInk, badgeBg)
            Text(
                headline.first,
                style = NumericTextStyles.Section.copy(fontSize = 20.sp, lineHeight = 26.sp),
                color = headline.second,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            product?.let { AssetMonogram(it.kind, size = 32.dp) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = product?.name ?: "标的 #${input.product_id}",
                    style = NumericTextStyles.Amount,
                    color = colors.onSurface
                )
                val metadata = listOfNotNull(product?.code, accountLabel).filter { it.isNotBlank() }
                if (metadata.isNotEmpty()) Meta(metadata.joinToString(" · "))
            }
        }
        BentoDivider()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TradeMetric(col1)
            val incomeColor = if (input.kind == TradeKind.money_update && !hidden) {
                pnlColor(input.income).takeOrElse { colors.onSurface }
            } else colors.onSurface
            TradeMetric(col2, incomeColor)
            TradeMetric(col3)
        }

        if (note.isNotEmpty()) TradeNote(trade, hidden)
        BentoDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "查看详情",
                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                modifier = Modifier.tapTarget(onClick = onInspect)
            )
            if (context.permits(LedgerAction.Correct)) {
                Text(
                    "更正",
                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    modifier = Modifier.tapTarget(onClick = onEdit)
                )
            }
        }
    }
}

@Composable
internal fun TradeNote(trade: Trade, hidden: Boolean) {
    val note = trade.input.note.trim()
    var expanded by rememberSaveable(trade.id, note) { mutableStateOf(false) }
    val canExpand = !hidden && note.length > 36
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatTradeNote(note, hidden),
            style = NumericTextStyles.Meta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (canExpand && !expanded) 1 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (canExpand) {
            Text(
                if (expanded) "收起" else "展开",
                style = NumericTextStyles.Label,
                color = LocalLedgerColors.current.info,
                modifier = Modifier.tapTarget { expanded = !expanded }
            )
        }
    }
}

@Composable
private fun TradeMetric(metric: Pair<String, String>, ink: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Meta(metric.first)
        Text(
            metric.second,
            modifier = Modifier.weight(1f),
            style = NumericTextStyles.Label,
            color = ink,
            textAlign = TextAlign.End
        )
    }
}

internal fun formatTradeNote(note: String, hidden: Boolean): String =
    if (hidden) "备注：****" else "备注：$note"

@Composable
internal fun HistoryAmounts(amount: Metrics, hidden: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("已实现盈亏", style = NumericTextStyles.Micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
            NumberText(
                formatAmount(amount.realized_cny, hidden, "CNY", signed = true),
                NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                if (hidden) MaterialTheme.colorScheme.onSurfaceVariant else pnlColor(amount.realized_cny).takeOrElse { MaterialTheme.colorScheme.onSurface }
            )
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("累计净分红", style = NumericTextStyles.Micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
            NumberText(
                formatAmount(amount.dividends_cny, hidden, "CNY", signed = false),
                NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                MaterialTheme.colorScheme.onSurface
            )
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("总盈亏", style = NumericTextStyles.Micro, color = MaterialTheme.colorScheme.onSurfaceVariant)
            NumberText(
                formatAmount(amount.total_pnl_cny, hidden, "CNY", signed = true),
                NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                if (hidden) MaterialTheme.colorScheme.onSurfaceVariant else pnlColor(amount.total_pnl_cny).takeOrElse { MaterialTheme.colorScheme.onSurface }
            )
        }
    }
}
