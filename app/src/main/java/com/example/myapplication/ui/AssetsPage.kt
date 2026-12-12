package com.example.myapplication.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun AssetsPage(
    context: LedgerContext, portfolio: Portfolio, accounts: List<Account>,
    hidden: Boolean, compact: Boolean, valuing: Boolean, onValue: (() -> Unit)?,
    onHistory: () -> Unit, onPrivacy: () -> Unit, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit,
    onAddAccount: () -> Unit, onRedeem: () -> Unit
) {
    var platform by rememberSaveable { mutableStateOf<String?>(null) }
    val activePlatforms = remember(portfolio) { portfolio.positions.flatMap { it.accounts }.map { it.platform }.distinct() }
    val platforms = listOf(null) + activePlatforms
    val activeKinds = remember(portfolio) { AssetKind.entries.filter { k -> portfolio.positions.any { it.kind == k } } }
    var category by rememberSaveable { mutableStateOf<AssetKind?>(null) }
    val effectivePlatform = platform?.takeIf { it in activePlatforms }
    val effectiveCategory = category?.takeIf { it in activeKinds }
    val visible = remember(portfolio, effectivePlatform, effectiveCategory) {
        val positions = portfolio.positions.filter { effectiveCategory == null || effectiveCategory == it.kind }
        val selected = effectivePlatform
        if (selected == null) positions else positions.mapNotNull { position ->
            val slices = position.accounts.filter { it.platform == selected }
            if (slices.isEmpty()) null else position.copy(accounts = slices, metrics = sumMetrics(slices.map { it.metrics }))
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (compact) 16.dp else 92.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Hero(portfolio, hidden, compact, onPrivacy) }
        item {
            Column {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("持仓")
                        if (portfolio.positions.isNotEmpty() && portfolio.closed_positions.isNotEmpty()) {
                            LedgerTextButton(onClick = onHistory) { Text("已清仓 ${portfolio.closed_positions.size} 个") }
                        }
                    }
                    if (onValue != null) {
                        LedgerTextButton(onClick = onValue, enabled = !valuing) {
                            RefreshIcon(valuing)
                            Spacer(Modifier.width(4.dp))
                            Text(if (valuing) "估值中…" else "估值")
                        }
                    }
                }
                if (portfolio.positions.isNotEmpty()) {
                    if (activeKinds.size > 1) {
                        Chips(listOf(null) + activeKinds, effectiveCategory, { it?.label ?: "全部类别" }, {
                            category = if (it != null && it == effectiveCategory) null else it
                        })
                    }
                    if (activePlatforms.size > 1) {
                        Chips(platforms, effectivePlatform, { it ?: "全部平台" }, {
                            platform = if (it != null && it == effectivePlatform) null else it
                        })
                    }
                }
            }
        }
        if (portfolio.positions.isEmpty() && portfolio.closed_positions.isNotEmpty()) item {
            LedgerCard {
                Text("当前暂无持仓，已有 ${portfolio.closed_positions.size} 个已清仓标的保存在交易历史中。")
                LedgerTextButton(onClick = onHistory) { Text("查看交易历史") }
            }
        } else if (visible.isEmpty()) item {
            val hasFilter = effectiveCategory != null || effectivePlatform != null
            LedgerCard {
                Text(if (hasFilter) "当前筛选下没有持仓" else "这个账本还没有持仓")
                if (hasFilter) {
                    LedgerTextButton(onClick = { platform = null; category = null }) { Text("重置筛选") }
                } else if (portfolio.positions.isEmpty() && context.permits(LedgerAction.Record)) {
                    if (accounts.isEmpty()) {
                        Meta("第一步：先添加券商或基金平台账户，再开始记录持仓。")
                        PrimaryButton(onClick = onAddAccount) { Text("添加投资账户") }
                    } else {
                        PrimaryButton(onClick = { onEdit(Editor(TradeKind.opening)) }) { Text("录入第一笔期初持仓") }
                        LedgerTextButton(onClick = onAddAccount) { Text("添加投资账户") }
                    }
                    LedgerTextButton(onClick = onRedeem) { Text("填写家人邀请码") }
                }
            }
        }
        items(visible, key = { it.product_id }) { position ->
            val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            val placement = if (visible.size <= 16) Modifier.animateItem(
                fadeInSpec = VestioMotion.switch(), placementSpec = VestioMotion.reveal(), fadeOutSpec = null
            ) else Modifier
            LedgerCard(
                placement.pressFeedback(source)
                    .clip(MaterialTheme.shapes.large)
                    .clickable(interactionSource = source, indication = androidx.compose.material3.ripple(), onClickLabel = "核对${position.name}") {
                        onInspect(position.product_id)
                    }
            ) {
                val colors = LocalLedgerColors.current
                val first = position.accounts.first()
                val view = position.accounts.firstOrNull { it.valuation.status == "pending_valuation" }
                    ?: position.accounts.firstOrNull { it.valuation.status == "stale_fallback" } ?: first
                val values = position.metrics
                val pending = position.accounts.any {
                    it.valuation.status == "pending_valuation" || it.fx.status == "pending_valuation"
                }
                val rate = if (hidden || pending || position.kind == AssetKind.money) null else pnlPercent(values)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SectionTitle(position.name)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssetTag(position.kind)
                            Meta(position.code)
                        }
                        Meta("${position.accounts.map { it.platform }.distinct().joinToString(" + ")} · ${position.accounts.size} 账户")
                    }
                    when {
                        pending -> Badge("待估值", colors.warn, colors.warnBg)
                        rate != null -> {
                            val bg = when (values.unrealized_cny?.toBigDecimalOrNull()?.signum()) {
                                1 -> colors.pnlPositiveBg
                                -1 -> colors.pnlNegativeBg
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            }
                            Box(Modifier.semantics { contentDescription = "未实现收益率 $rate" }) {
                                Badge(rate, pnlColor(values.unrealized_cny).takeOrElse { MaterialTheme.colorScheme.onSurface }, bg)
                            }
                        }
                        view.valuation.status != "fresh" -> Badge(view.valuation.label, colors.warn, colors.warnBg)
                        else -> Badge(view.valuation.label, MaterialTheme.colorScheme.onPrimaryContainer,
                            MaterialTheme.colorScheme.primaryContainer)
                    }
                }
                NumberText(formatAmount(values.market_value_cny, hidden, "CNY"), NumericTextStyles.Amount)
                if (position.kind == AssetKind.money) {
                    ValueRow("平台余额", formatAmount(values.market_value, hidden, position.currency))
                    ValueRow("累计收益", formatAmount(values.realized, hidden, position.currency, signed = true))
                    if (context.permits(LedgerAction.UpdateBalance)) LedgerTextButton(
                        onClick = { onEdit(Editor(TradeKind.money_update, position.product_id, first.account_id)) }
                    ) { Text("更新余额") }
                } else {
                    ValueRow("原币市值 · 份额",
                        "${formatAmount(values.market_value, hidden, position.currency)} · ${formatQuantity(values.quantity, hidden)}")
                    ValueRow("未实现盈亏", formatAmount(values.unrealized_cny, hidden, "CNY", signed = true),
                        if (hidden) Color.Unspecified else pnlColor(values.unrealized_cny))
                }
                if ((rate != null || pending) && view.valuation.status == "stale_fallback") {
                    Badge(view.valuation.label, colors.warn, colors.warnBg)
                }
                position.accounts.map { it.fx }.firstOrNull { it.status == "stale_fallback" }?.let {
                    Badge("${position.currency}/CNY 汇率 · ${it.label}", colors.warn, colors.warnBg)
                }
                val quote = view.valuation
                Meta(if (position.kind == AssetKind.money) "平台校对 · ${quote.business_date ?: "待更新"}"
                    else "${formatAmount(quote.value, hidden, position.currency, digits = priceDigits(position.kind))} · ${quote.source ?: "等待行情"} · ${quote.business_date ?: "待更新"}")
            }
        }
    }
}

private fun pnlPercent(values: Metrics): String? {
    val cost = values.cost_cny?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val profit = values.unrealized_cny?.toBigDecimalOrNull() ?: return null
    val percent = profit.multiply(BigDecimal("100")).divide(cost, 2, RoundingMode.HALF_UP)
    return formatAmount(percent.toPlainString(), hidden = false, signed = true) + "%"
}

@Composable
private fun Hero(portfolio: Portfolio, hidden: Boolean, compact: Boolean, onPrivacy: () -> Unit) {
    val colors = LocalLedgerColors.current
    val totals = portfolio.totals
    val known = totals.market_value_cny ?: totals.known_market_value_cny
    val byKind = remember(portfolio) {
        portfolio.positions.groupBy { it.kind }.mapValues { (_, positions) ->
            positions.flatMap { it.accounts }.mapNotNull { it.metrics.market_value_cny?.toBigDecimalOrNull() }
                .fold(BigDecimal.ZERO, BigDecimal::add)
        }
    }
    val total = known.toBigDecimal()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    LedgerCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (totals.market_value_cny == null) "已估值市值 · CNY" else "总市值 · CNY",
                color = secondary, style = NumericTextStyles.Body)
            LedgerTextButton(onClick = onPrivacy) {
                androidx.compose.animation.Crossfade(hidden, animationSpec = VestioMotion.micro(), label = "PrivacyIcon") { masked ->
                    AppIcon(if (masked) VestioIcon.Eye else VestioIcon.EyeOff, tier = IconTier.Sm)
                }
                Spacer(Modifier.width(4.dp))
                Text(if (hidden) "显示金额" else "隐藏金额")
            }
        }
        NumberText(formatAmount(known, hidden, "CNY"), NumericTextStyles.Hero, MaterialTheme.colorScheme.onSurface)
        val hasUsd = portfolio.positions.any { it.currency == "USD" }
        val hasHkd = portfolio.positions.any { it.currency == "HKD" }
        if (hasUsd || (portfolio.positions.isNotEmpty() && portfolio.usd_cny.value != null)) {
            val fx = portfolio.usd_cny
            Meta("USD/CNY ${formatAmount(fx.value, hidden, digits = 4)} · ${fx.business_date ?: "等待参考汇率"}", secondary)
        }
        if (hasHkd) {
            portfolio.hkd_cny?.let { rate ->
                Meta("HKD/CNY ${formatAmount(rate.value, hidden, digits = 4)} · ${rate.business_date ?: "—"} · ${rate.label}", secondary)
            }
        }
        HorizontalDivider(color = colors.heroDivider)
        val summary = listOf(
            Triple("未实现盈亏", totals.unrealized_cny, true),
            Triple("已实现盈亏", totals.realized_cny, true),
            Triple("累计净分红", totals.dividends_cny, false)
        )
        if (compact) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                summary.forEach { (label, value, signed) ->
                    ValueRow(label, formatAmount(value, hidden, "CNY", signed = signed),
                        if (hidden || !signed) Color.Unspecified else pnlColor(value))
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                summary.forEach { (label, value, signed) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Meta(label, secondary)
                        NumberText(formatAmount(value, hidden, "CNY", signed = signed), NumericTextStyles.Meta,
                            if (hidden || !signed) Color.Unspecified else pnlColor(value))
                    }
                }
            }
        }
        val cashAmount = totals.cash?.toBigDecimalOrNull()
        val cashIncomeAmount = totals.cashIncome?.toBigDecimalOrNull()
        val hasCash = portfolio.ledger_ids.isNotEmpty() &&
            (cashAmount?.signum() != 0 || cashIncomeAmount?.signum() != 0)
        if (hasCash) {
            if (cashAmount == null || cashIncomeAmount == null) {
                Meta("部分现金缺少汇率，暂无法折算，请在资金与对账中查看。")
            }
            ValueRow("现金折合", formatAmount(totals.cash, hidden, "CNY"))
            ValueRow("利息减独立费用及税费", formatAmount(totals.cashIncome, hidden, "CNY", signed = true))
            ValueRow("含现金总资产", formatAmount(totals.netAssets, hidden, "CNY"))
        }
        ValueRow("总盈亏", formatAmount(totals.netPnl, hidden, "CNY", signed = true),
            if (hidden) Color.Unspecified else pnlColor(totals.netPnl))
        if (!hidden && total.signum() > 0) {
            Row(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
                AssetKind.entries.forEach { kind ->
                    val rawWeight = ((byKind[kind] ?: BigDecimal.ZERO).divide(total, 12, RoundingMode.HALF_UP)).toFloat()
                    val animatedWeight by animateFloatAsState(
                        targetValue = rawWeight,
                        animationSpec = VestioMotion.data(),
                        label = "AllocWeight_${kind.name}"
                    )
                    if (animatedWeight > 0.001f) {
                        Box(Modifier.fillMaxHeight().weight(animatedWeight).background(assetColor(kind, colors)))
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AssetKind.entries.chunked(2).forEach { kinds ->
                    Row(Modifier.fillMaxWidth()) {
                        kinds.forEach { kind ->
                            val percent = ((byKind[kind] ?: BigDecimal.ZERO) * BigDecimal("100")).divide(total, 1, RoundingMode.HALF_UP).toPlainString()
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(assetColor(kind, colors)))
                                Meta("${kind.label}  $percent%", secondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AssetTag(kind: AssetKind) {
    val label = when (kind) {
        AssetKind.us_stock -> "美股"
        AssetKind.hk_stock -> "港股"
        AssetKind.fund -> "公募"
        AssetKind.qdii -> "QDII"
        AssetKind.money -> "货基"
    }
    Surface(shape = RoundedCornerShape(4.dp), color = assetColor(kind, LocalLedgerColors.current),
        contentColor = if (kind == AssetKind.money || kind == AssetKind.fund) Color(0xFF111418) else Color.White) {
        Text(label, Modifier.padding(horizontal = 5.dp, vertical = 1.dp), style = MaterialTheme.typography.labelSmall)
    }
}

private fun assetColor(kind: AssetKind, colors: LedgerExtendedColors): Color = when (kind) {
    AssetKind.us_stock -> colors.usStock
    AssetKind.hk_stock -> colors.hkStock
    AssetKind.fund -> colors.fund
    AssetKind.qdii -> colors.qdii
    AssetKind.money -> colors.money
}

internal fun priceDigits(kind: AssetKind) = when (kind) {
    AssetKind.fund, AssetKind.qdii -> 4
    AssetKind.hk_stock -> 3
    else -> 2
}

@Composable
internal fun pnlColor(amount: String?): Color {
    val colors = LocalLedgerColors.current
    return when (amount?.toBigDecimalOrNull()?.signum()) {
        1 -> colors.pnlPositive
        -1 -> colors.pnlNegative
        else -> Color.Unspecified
    }
}
