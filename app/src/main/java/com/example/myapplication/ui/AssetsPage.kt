@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun AssetsPage(
    context: LedgerContext, portfolio: Portfolio, accounts: List<Account>,
    hidden: Boolean, compact: Boolean, remote: Boolean, valuing: Boolean, onValue: (() -> Unit)?,
    onHistory: () -> Unit, onPrivacy: () -> Unit, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit,
    onAddAccount: () -> Unit, onRedeem: () -> Unit
) {
    var platform by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<AssetKind?>(null) }
    var showCategorySheet by rememberSaveable { mutableStateOf(false) }

    val activePlatforms = remember(portfolio) {
        portfolio.positions.flatMap { it.accounts }.map { it.platform }.distinct()
    }
    val platforms = remember(activePlatforms) { listOf(null) + activePlatforms }
    val activeKinds = remember(portfolio) {
        AssetKind.entries.filter { k -> portfolio.positions.any { it.kind == k } }
    }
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

    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = pageListState(),
        contentPadding = LocalPagePadding.current,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoOverviewZone(
                portfolio = portfolio,
                hidden = hidden,
                remote = remote,
                valuing = valuing,
                onValue = onValue,
                selectedCategory = effectiveCategory,
                onSelectCategory = { kind ->
                    category = if (kind == effectiveCategory) null else kind
                }
            )
        }

        if (portfolio.positions.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activePlatforms.size > 1 || activeKinds.size > 1) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activePlatforms.size > 1) {
                                BentoSegmentedBar(
                                    options = platforms,
                                    selected = effectivePlatform,
                                    label = { it ?: "全部" },
                                    onSelect = { platform = it },
                                    modifier = Modifier.weight(1f),
                                    scrollable = platforms.size > 4
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (activeKinds.size > 1) {
                                BentoDropdownButton(
                                    text = effectiveCategory?.label ?: "类别",
                                    active = effectiveCategory != null,
                                    onClick = { showCategorySheet = true }
                                )
                            }
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "持仓明细 (${visible.size})",
                                style = NumericTextStyles.Meta,
                                color = colors.onSurfaceVariant
                            )
                            if (effectivePlatform != null || effectiveCategory != null) {
                                Text(
                                    text = "重置筛选",
                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                    color = extended.info,
                                    modifier = Modifier.clickable { platform = null; category = null }
                                )
                            }
                        }
                        if (portfolio.closed_positions.isNotEmpty()) {
                            Text(
                                text = "已清仓 ${portfolio.closed_positions.size} ›",
                                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .clickable(onClick = onHistory)
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        if (portfolio.positions.isEmpty() && portfolio.closed_positions.isNotEmpty()) {
            item {
                BentoCard {
                    Text(
                        "当前暂无持仓，已有 ${portfolio.closed_positions.size} 个已清仓标的保存在交易历史中。",
                        style = NumericTextStyles.Body,
                        color = colors.onSurface
                    )
                    BentoOutlinedButton(onClick = onHistory, accentBorder = true) {
                        Text("查看交易历史", style = NumericTextStyles.Label)
                    }
                }
            }
        } else if (visible.isEmpty()) {
            item {
                val hasFilter = effectiveCategory != null || effectivePlatform != null
                BentoCard {
                    Text(
                        if (hasFilter) "当前筛选下没有持仓" else "这个账本还没有持仓",
                        style = NumericTextStyles.Amount,
                        color = colors.onSurface
                    )
                    if (hasFilter) {
                        BentoOutlinedButton(onClick = { platform = null; category = null }) {
                            Text("重置筛选", style = NumericTextStyles.Label)
                        }
                    } else if (portfolio.positions.isEmpty() && context.permits(LedgerAction.Record)) {
                        if (accounts.isEmpty()) {
                            Meta("第一步：先添加券商或基金平台账户，再开始记录持仓。")
                            PrimaryButton(onClick = onAddAccount, modifier = Modifier.fillMaxWidth()) {
                                Text("添加投资账户")
                            }
                        } else {
                            PrimaryButton(
                                onClick = { onEdit(Editor(TradeKind.opening)) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("录入第一笔期初持仓") }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BentoOutlinedButton(onClick = onAddAccount, modifier = Modifier.weight(1f), minHeight = 40.dp) {
                                    Text("添加投资账户", style = NumericTextStyles.Label)
                                }
                                BentoOutlinedButton(onClick = onRedeem, modifier = Modifier.weight(1f), minHeight = 40.dp) {
                                    Text("填写家人邀请码", style = NumericTextStyles.Label)
                                }
                            }
                        }
                        if (accounts.isEmpty()) {
                            BentoOutlinedButton(onClick = onRedeem, modifier = Modifier.fillMaxWidth(), minHeight = 40.dp) {
                                Text("填写家人邀请码", style = NumericTextStyles.Label)
                            }
                        }
                    }
                }
            }
        }

        items(visible, key = { it.product_id }) { position ->
            val source = remember { MutableInteractionSource() }
            val placement = if (visible.size <= 16) Modifier.animateItem(
                fadeInSpec = VestioMotion.switch(),
                placementSpec = VestioMotion.reveal(),
                fadeOutSpec = null
            ) else Modifier
            HoldingBentoCard(
                position = position,
                context = context,
                hidden = hidden,
                compact = compact,
                modifier = placement
                    .pressFeedback(source)
                    .clip(MaterialTheme.shapes.large)
                    .clickable(
                        interactionSource = source,
                        indication = ripple(),
                        onClickLabel = "核对${position.name}"
                    ) { onInspect(position.product_id) },
                onUpdateBalance = {
                    val activeIds = accounts.filterNot { it.archived }.map { it.id }.toSet()
                    val preferredAccountId = position.accounts.firstOrNull { it.account_id in activeIds }?.account_id
                        ?: position.accounts.firstOrNull()?.account_id
                    onEdit(Editor(TradeKind.money_update, position.product_id, preferredAccountId))
                }
            )
        }
    }

    if (showCategorySheet) {
        BentoSheet(onDismissRequest = { showCategorySheet = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("筛选资产类别", style = NumericTextStyles.Section, color = colors.onSurface)
                Spacer(Modifier.height(4.dp))
                val choices = listOf<AssetKind?>(null) + activeKinds
                choices.forEachIndexed { index, kind ->
                    val selected = kind == effectiveCategory
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .background(if (selected) colors.background else Color.Transparent)
                            .clickable {
                                category = kind
                                showCategorySheet = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (kind != null) AssetMonogram(kind = kind, size = 26.dp)
                        Text(
                            text = kind?.label ?: "全部类别",
                            style = NumericTextStyles.Amount,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        RadioButton(selected = selected, onClick = null)
                    }
                    if (index < choices.lastIndex) BentoDivider()
                }
            }
        }
    }
}

@Composable
private fun BentoOverviewZone(
    portfolio: Portfolio,
    hidden: Boolean,
    remote: Boolean,
    valuing: Boolean,
    onValue: (() -> Unit)?,
    selectedCategory: AssetKind?,
    onSelectCategory: (AssetKind) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val totals = portfolio.totals
    val known = totals.market_value_cny ?: totals.known_market_value_cny
    val totalDecimal = known.toBigDecimalOrNull() ?: BigDecimal.ZERO

    val unrealizedRate = remember(portfolio, hidden) {
        if (hidden) null else portfolioUnrealizedRate(portfolio)
    }

    val byKind = remember(portfolio) {
        AssetKind.entries.map { kind ->
            val sum = portfolio.positions
                .filter { it.kind == kind }
                .flatMap { it.accounts }
                .mapNotNull { it.metrics.market_value_cny?.toBigDecimalOrNull() }
                .fold(BigDecimal.ZERO, BigDecimal::add)
            kind to sum
        }.filter { it.second.signum() > 0 }.sortedByDescending { it.second }
    }

    val cashAmount = totals.cash?.toBigDecimalOrNull()
    val cashIncomeAmount = totals.cashIncome?.toBigDecimalOrNull()
    val hasCash = hasCashSummary(portfolio, remote)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 1. Top Full-Width Hero Bento Card
        BentoCard(padding = PaddingValues(16.dp), spacing = 8.dp) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (totals.market_value_cny == null) "已估值市值 (CNY)" else "总资产市值 (CNY)",
                    style = NumericTextStyles.Meta,
                    color = colors.onSurfaceVariant
                )
                if (unrealizedRate != null) {
                    val sign = displayedRateSign(unrealizedRate)
                    val pillInk = when {
                        sign > 0 -> extended.pnlPositive
                        sign < 0 -> extended.pnlNegative
                        else -> colors.onSurfaceVariant
                    }
                    val pillBg = when {
                        sign > 0 -> extended.pnlPositiveBg
                        sign < 0 -> extended.pnlNegativeBg
                        else -> colors.background
                    }
                    Badge(
                        text = unrealizedRate,
                        ink = pillInk,
                        background = pillBg,
                        modifier = Modifier.semantics { contentDescription = "持仓未实现收益率 $unrealizedRate" }
                    )
                }
            }

            NumberText(
                text = formatAmount(known, hidden, "CNY"),
                style = NumericTextStyles.Hero,
                color = colors.onSurface
            )

            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val pnlColorVal = if (hidden) colors.onSurfaceVariant else pnlColor(totals.netPnl).takeOrElse { colors.onSurfaceVariant }
                NumberText(
                    text = "总盈亏 ${formatAmount(totals.netPnl, hidden, "CNY", signed = true)}",
                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                    color = pnlColorVal
                )
                if (onValue != null) {
                    BentoOutlinedButton(
                        onClick = onValue,
                        enabled = !valuing,
                        minHeight = 30.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        RefreshIcon(valuing)
                        Spacer(Modifier.width(4.dp))
                        Text(if (valuing) "估值中…" else "估值", style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium))
                    }
                }
            }

            if (hasCash) {
                BentoDivider()
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "含现金总资产 ${formatAmount(totals.netAssets, hidden, "CNY")}",
                        style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface
                    )
                    Text(
                        text = "现金 ${formatAmount(totals.cash, hidden, "CNY")}",
                        style = NumericTextStyles.Meta,
                        color = colors.onSurfaceVariant
                    )
                }
                if (cashAmount == null || cashIncomeAmount == null) {
                    Meta("部分现金缺少汇率，暂无法折算，请在资金与对账中查看。", extended.warn)
                }
            }
        }

        // 2. Twin 50/50 Bento Mini-Cards
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Left Mini-Card: Asset Allocation Donut
            BentoCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                padding = PaddingValues(12.dp),
                spacing = 8.dp
            ) {
                Text("资产分布", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                if (hidden) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.CenterStart) {
                        Meta("已隐藏分布")
                    }
                } else if (totalDecimal.signum() <= 0 || byKind.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.CenterStart) {
                        Meta("暂无有效持仓")
                    }
                } else {
                    val slices = byKind.map { (kind, value) ->
                        val fraction = value.divide(totalDecimal, 6, RoundingMode.HALF_UP).toFloat()
                        assetColor(kind, extended) to fraction
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DonutChart(slices = slices, size = 54.dp, strokeWidth = 7.dp)
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            byKind.forEach { (kind, value) ->
                                val pct = value.multiply(BigDecimal("100"))
                                    .divide(totalDecimal, 0, RoundingMode.HALF_UP)
                                    .toPlainString()
                                val active = selectedCategory == kind
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(if (active) colors.background else Color.Transparent)
                                        .clickable { onSelectCategory(kind) }
                                        .padding(vertical = 1.dp, horizontal = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(assetColor(kind, extended))
                                    )
                                    Text(
                                        text = "${kind.label} $pct%",
                                        style = NumericTextStyles.Micro.copy(
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Right Mini-Card: PnL Breakdown
            BentoCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                padding = PaddingValues(12.dp),
                spacing = 8.dp
            ) {
                Text("收益构成", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PnlSummaryRow("未实现", totals.unrealized_cny, hidden, signed = true)
                    PnlSummaryRow("已实现", totals.realized_cny, hidden, signed = true)
                    PnlSummaryRow("净分红", totals.dividends_cny, hidden, signed = false)
                }
            }
        }
    }
}

@Composable
private fun PnlSummaryRow(label: String, value: String?, hidden: Boolean, signed: Boolean) {
    val colors = MaterialTheme.colorScheme
    val ink = if (hidden) colors.onSurfaceVariant
    else if (signed) pnlColor(value).takeOrElse { colors.onSurface }
    else if ((value?.toBigDecimalOrNull()?.signum() ?: 0) > 0) LocalLedgerColors.current.pnlPositive
    else colors.onSurface

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
        NumberText(
            text = formatAmount(value, hidden, "CNY", signed = signed),
            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
            color = ink
        )
    }
}

@Composable
private fun HoldingBentoCard(
    position: Position,
    context: LedgerContext,
    hidden: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onUpdateBalance: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val first = position.accounts.first()
    val view = position.accounts.firstOrNull { it.valuation.status == "pending_valuation" }
        ?: position.accounts.firstOrNull { it.valuation.status == "stale_fallback" } ?: first
    val values = position.metrics
    val pending = position.accounts.any {
        it.valuation.status == "pending_valuation" || it.fx.status == "pending_valuation"
    }
    val rate = if (hidden || pending || position.kind == AssetKind.money) null else pnlPercent(values)
    val platformSummary = remember(position) {
        val names = position.accounts.map { it.platform }.distinct().joinToString("+")
        if (position.accounts.size > 1) "$names (${position.accounts.size}账户)" else names
    }
    val subtitle = if (position.kind == AssetKind.money) {
        "货币基金 · $platformSummary"
    } else {
        "${position.code} · $platformSummary"
    }
    val staleFx = position.accounts.map { it.fx }.firstOrNull { it.status == "stale_fallback" }

    BentoCard(modifier = modifier, padding = PaddingValues(16.dp), spacing = 10.dp) {
        // Top Zone: Monogram + Title/Subtitle + Right Status/Return Pill
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AssetMonogram(kind = position.kind, size = 32.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = position.name,
                    style = NumericTextStyles.Amount,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = NumericTextStyles.Meta,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            when {
                position.kind == AssetKind.money && context.permits(LedgerAction.UpdateBalance) -> {
                    Box(
                        Modifier
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(extended.infoBg)
                            .clickable(onClick = onUpdateBalance)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "更新余额",
                            style = NumericTextStyles.Micro.copy(fontWeight = FontWeight.Medium),
                            color = extended.info
                        )
                    }
                }
                pending -> Badge("待估值", extended.warn, extended.warnBg)
                view.valuation.status == "stale_fallback" -> Badge(view.valuation.label, extended.warn, extended.warnBg)
                rate != null -> {
                    val sign = displayedRateSign(rate)
                    val bg = when {
                        sign > 0 -> extended.pnlPositiveBg
                        sign < 0 -> extended.pnlNegativeBg
                        else -> colors.background
                    }
                    Badge(
                        text = rate,
                        ink = when {
                            sign > 0 -> extended.pnlPositive
                            sign < 0 -> extended.pnlNegative
                            else -> colors.onSurfaceVariant
                        },
                        background = bg,
                        modifier = Modifier.semantics { contentDescription = "未实现收益率 $rate" }
                    )
                }
                else -> Badge(view.valuation.label, colors.onSurfaceVariant, colors.background)
            }
        }

        BentoDashedDivider()

        // Bottom Zone: Strict 3-Column Alignment
        val quote = view.valuation
        val middleLabel = if (position.kind == AssetKind.money) "校对状态" else "现价 / 份额"
        val middleValue = when (position.kind) {
            AssetKind.money -> quote.business_date?.let { "校对 ${it.takeLast(5)}" } ?: "7日年化参考"
            AssetKind.fund, AssetKind.qdii -> "净值 ${formatAmount(quote.value, hidden, position.currency, digits = priceDigits(position.kind))}"
            else -> {
                val p = formatAmount(quote.value, hidden, position.currency, digits = priceDigits(position.kind))
                val q = "${formatQuantity(values.quantity, hidden)}股"
                if (compact) "$p\n$q" else "$p · $q"
            }
        }
        val rightLabel = if (position.kind == AssetKind.money) "累计收益" else "未实现盈亏"
        val rightRaw = if (position.kind == AssetKind.money) values.realized else values.unrealized_cny
        val rightColor = if (hidden) colors.onSurfaceVariant
        else pnlColor(rightRaw).takeOrElse { colors.onSurface }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(Modifier.weight(1.05f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("人民币市值", style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
                NumberText(
                    text = formatAmount(values.market_value_cny, hidden, "CNY"),
                    style = NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface
                )
            }
            Column(
                Modifier.weight(1.1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(middleLabel, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                Text(
                    text = middleValue,
                    style = NumericTextStyles.Meta,
                    color = colors.onSurfaceVariant,
                    maxLines = if (compact) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
            Column(
                Modifier.weight(1.05f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(rightLabel, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, textAlign = TextAlign.End)
                NumberText(
                    text = formatAmount(rightRaw, hidden, if (position.kind == AssetKind.money) position.currency else "CNY", signed = true),
                    style = NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                    color = rightColor
                )
            }
        }

        if (staleFx != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Badge("${position.currency}/CNY · ${staleFx.label}", extended.warn, extended.warnBg)
            }
        }
    }
}

internal fun hasCashSummary(portfolio: Portfolio, remote: Boolean): Boolean {
    if (portfolio.ledger_ids.isEmpty()) return false
    val totals = portfolio.totals
    if (!remote && totals.cash == null && totals.cashIncome == null && totals.netAssets == null) return false
    val cashAmount = totals.cash?.toBigDecimalOrNull()
    val cashIncomeAmount = totals.cashIncome?.toBigDecimalOrNull()
    return cashAmount == null || cashIncomeAmount == null ||
        cashAmount.signum() != 0 || cashIncomeAmount.signum() != 0
}

// Signed formatAmount already suppresses signs on rounded zero and may include grouping.
internal fun displayedRateSign(rate: String): Int = when (rate.firstOrNull()) {
    '+' -> 1
    '-' -> -1
    else -> 0
}

private fun portfolioUnrealizedRate(portfolio: Portfolio): String? {
    val active = portfolio.positions.filter { it.kind != AssetKind.money }
    if (active.isEmpty()) return null
    var totalCost = BigDecimal.ZERO
    var totalUnrealized = BigDecimal.ZERO
    for (p in active) {
        val cost = p.metrics.cost_cny?.toBigDecimalOrNull() ?: return null
        val unreal = p.metrics.unrealized_cny?.toBigDecimalOrNull() ?: return null
        if (cost.signum() > 0) {
            totalCost = totalCost.add(cost)
            totalUnrealized = totalUnrealized.add(unreal)
        }
    }
    if (totalCost.signum() <= 0) return null
    val pct = totalUnrealized.multiply(BigDecimal("100")).divide(totalCost, 2, RoundingMode.HALF_UP)
    return formatAmount(pct.toPlainString(), hidden = false, signed = true) + "%"
}

private fun pnlPercent(values: Metrics): String? {
    val cost = values.cost_cny?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return null
    val profit = values.unrealized_cny?.toBigDecimalOrNull() ?: return null
    val percent = profit.multiply(BigDecimal("100")).divide(cost, 2, RoundingMode.HALF_UP)
    return formatAmount(percent.toPlainString(), hidden = false, signed = true) + "%"
}

@Composable
internal fun AssetTag(kind: AssetKind) {
    val ext = LocalLedgerColors.current
    val (label, bg, ink) = when (kind) {
        AssetKind.us_stock -> Triple("美股", ext.monoUsBg, ext.monoUsInk)
        AssetKind.hk_stock -> Triple("港股", ext.monoHkBg, ext.monoHkInk)
        AssetKind.fund -> Triple("公募", ext.monoFundBg, ext.monoFundInk)
        AssetKind.qdii -> Triple("QDII", ext.monoQdBg, ext.monoQdInk)
        AssetKind.money -> Triple("货基", ext.monoMmfBg, ext.monoMmfInk)
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(label, style = NumericTextStyles.Micro, color = ink, maxLines = 1)
    }
}

internal fun assetColor(kind: AssetKind, colors: LedgerExtendedColors): Color = when (kind) {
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
internal fun pnlColor(amount: String?, digits: Int = 2): Color {
    val colors = LocalLedgerColors.current
    val rounded = amount?.toBigDecimalOrNull()?.setScale(digits, java.math.RoundingMode.HALF_UP)
    return when (rounded?.signum()) {
        1 -> colors.pnlPositive
        -1 -> colors.pnlNegative
        else -> Color.Unspecified
    }
}
