@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
    initialClosed: Boolean = false, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit, onFunds: () -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(TradeFilter.All) }
    var accountId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showClosed by rememberSaveable(initialClosed) { mutableStateOf(initialClosed) }
    var productId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showMoreTypes by rememberSaveable { mutableStateOf(false) }
    var showAccountSheet by rememberSaveable { mutableStateOf(false) }

    val visible = remember(trades, productId, filter, accountId) {
        trades.filter {
            (productId == null || it.input.product_id == productId) &&
                (filter == TradeFilter.All || it.input.kind in filter.kinds) &&
                (accountId == null || it.input.account_id == accountId)
        }
    }
    val accountNames = remember(accounts) { accounts.associate { it.id to it.name } }
    val accountPlatforms = remember(accounts) { accounts.associate { it.id to it.platform } }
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
                                "‹ 返回全部交易",
                                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .clickable { showClosed = false }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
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
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Meta("${p.trade_count ?: "—"} 笔 · 最后 ${p.last_trade_date ?: "—"}")
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    "筛选交易",
                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                    color = colors.onSurface,
                                    modifier = Modifier.clickable {
                                        accountId = null
                                        filter = TradeFilter.All
                                        productId = p.product_id
                                        showClosed = false
                                    }
                                )
                                Text(
                                    "核对标的",
                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                    color = colors.onSurface,
                                    modifier = Modifier.clickable { onInspect(p.product_id) }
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
                            // 5-slot segmented type bar ("全部 / 买入 / 卖出 / 分红 / 更多 ▾") + Right "账户 ▾"
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val extraActive = filter in ExtraTradeFilters
                                val selectedSlot: TradeFilter? = if (extraActive) null else filter
                                val slots: List<TradeFilter?> = PrimaryTradeTabs + listOf(null)
                                BentoSegmentedBar(
                                    options = slots,
                                    selected = selectedSlot,
                                    label = { slot ->
                                        if (slot == null) {
                                            if (extraActive) "${filter.shortLabel}▾" else "更多▾"
                                        } else slot.shortLabel
                                    },
                                    onSelect = { slot ->
                                        if (slot == null) showMoreTypes = true
                                        else filter = slot
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                if (accounts.size > 1) {
                                    BentoDropdownButton(
                                        text = accountId?.let { accountNames[it]?.take(4) } ?: "账户",
                                        active = accountId != null,
                                        onClick = { showAccountSheet = true }
                                    )
                                }
                            }

                            if (productId != null) {
                                val productLabel = productNames[productId]?.let { "${it.name} (${it.code})" } ?: "标的 #$productId"
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.small)
                                        .background(colors.surface)
                                        .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.small)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("已按标的筛选：$productLabel", style = NumericTextStyles.Meta, color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "清除",
                                        style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.SemiBold),
                                        color = extended.info,
                                        modifier = Modifier.clickable { productId = null }
                                    )
                                }
                            }

                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("共 ${visible.size} 笔流水", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                                    if (hasFilter) {
                                        Text(
                                            "重置筛选",
                                            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                            color = extended.info,
                                            modifier = Modifier.clickable { filter = TradeFilter.All; accountId = null; productId = null }
                                        )
                                    }
                                }
                                if (closed.isNotEmpty()) {
                                    Text(
                                        "已清仓标的 ${closed.size} ›",
                                        style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurfaceVariant,
                                        modifier = Modifier
                                            .clip(MaterialTheme.shapes.extraSmall)
                                            .clickable { showClosed = true }
                                            .padding(horizontal = 4.dp, vertical = 2.dp)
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
                                BentoOutlinedButton(onClick = { filter = TradeFilter.All; accountId = null; productId = null }) {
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
                            accountLabel = accountPlatforms[trade.input.account_id] ?: accountNames[trade.input.account_id].orEmpty(),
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
        BentoSheet(onDismissRequest = { showMoreTypes = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("更多交易类型", style = NumericTextStyles.Section, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                ExtraTradeFilters.forEachIndexed { idx, opt ->
                    val selected = filter == opt
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (selected) colors.background else Color.Transparent)
                            .clickable {
                                filter = opt
                                showMoreTypes = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(opt.label, style = NumericTextStyles.Amount, color = colors.onSurface)
                        RadioButton(selected = selected, onClick = null)
                    }
                    if (idx < ExtraTradeFilters.lastIndex) BentoDivider()
                }
            }
        }
    }

    if (showAccountSheet) {
        BentoSheet(onDismissRequest = { showAccountSheet = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("按投资账户筛选", style = NumericTextStyles.Section, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                val choices = listOf<Account?>(null) + accounts
                choices.forEachIndexed { idx, acc ->
                    val selected = acc?.id == accountId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (selected) colors.background else Color.Transparent)
                            .clickable {
                                accountId = acc?.id
                                showAccountSheet = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(acc?.name ?: "全部账户", style = NumericTextStyles.Amount, color = colors.onSurface)
                            acc?.let { Meta(it.platform) }
                        }
                        RadioButton(selected = selected, onClick = null)
                    }
                    if (idx < choices.lastIndex) BentoDivider()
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
    var expanded by rememberSaveable(trade.id, note) { mutableStateOf(false) }

    val (badgeInk, badgeBg) = tradeKindColors(input.kind, extended)
    val headlineRight: Pair<String, Color> = when (input.kind) {
        TradeKind.sell -> "已实现 ${formatAmount(trade.realized_cny, hidden, "CNY", signed = true)}" to
            if (hidden) colors.onSurfaceVariant else pnlColor(trade.realized_cny).takeOrElse { colors.onSurface }
        TradeKind.split -> "${formatQuantity(input.ratio ?: "0", hidden)}×" to extended.warn
        TradeKind.money_update -> formatAmount(input.balance, hidden, trade.currency) to colors.onSurface
        TradeKind.dividend -> formatAmount(trade.cash_cny ?: trade.cash, hidden, if (trade.cash_cny != null) "CNY" else trade.currency, signed = true) to
            if (hidden) colors.onSurfaceVariant else extended.pnlPositive
        else -> formatAmount(trade.cash_cny ?: trade.cash, hidden, if (trade.cash_cny != null) "CNY" else trade.currency) to colors.onSurface
    }

    val col1: Pair<String, String>
    val col2: Pair<String, String>
    val col3: Pair<String, String>
    val shortDate = input.date.takeLast(5)
    val fxSuffix = if (trade.currency == "CNY") shortDate
    else "$shortDate · ${formatAmount(trade.fx_rate, hidden, digits = 4)}" +
        if (trade.business_fx.status == "stale_fallback") " 沿" else ""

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
        // Top Row
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Badge(input.kind.label, badgeInk, badgeBg)
            Text(
                text = product?.let { "${it.name} ${it.code}" } ?: "标的 #${input.product_id}",
                style = NumericTextStyles.Amount,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (accountLabel.isNotBlank()) {
                Text(
                    accountLabel,
                    style = NumericTextStyles.Micro,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.weight(1f))
            NumberText(
                text = headlineRight.first,
                style = NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                color = headlineRight.second
            )
        }

        BentoDivider()

        // Strict 3-Column Bottom Row
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(col1.first, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, maxLines = 1)
                Text(col1.second, style = NumericTextStyles.Meta, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.weight(1.15f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(col2.first, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, maxLines = 1)
                Text(
                    col2.second,
                    style = NumericTextStyles.Meta,
                    color = if (input.kind == TradeKind.money_update && !hidden) pnlColor(input.income).takeOrElse { colors.onSurface } else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
            Column(Modifier.weight(0.95f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(col3.first, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, maxLines = 1)
                Text(col3.second, style = NumericTextStyles.Meta, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
            }
        }

        // Footer: Note + Inline Actions
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (note.isNotEmpty()) {
                Row(
                    Modifier.weight(1f).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = formatTradeNote(note, hidden),
                        style = NumericTextStyles.Micro,
                        color = colors.onSurfaceVariant,
                        maxLines = if (!hidden && longNote && !expanded) 1 else if (hidden) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!hidden && longNote) {
                        Text(
                            if (expanded) "收起" else "展开",
                            style = NumericTextStyles.Micro.copy(fontWeight = FontWeight.Medium),
                            color = extended.info,
                            modifier = Modifier.clickable { expanded = !expanded }
                        )
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "核对标的",
                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    modifier = Modifier.clickable(onClick = onInspect)
                )
                if (context.permits(LedgerAction.Correct)) {
                    Text(
                        "更正",
                        style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                        modifier = Modifier.clickable(onClick = onEdit)
                    )
                }
            }
        }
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
