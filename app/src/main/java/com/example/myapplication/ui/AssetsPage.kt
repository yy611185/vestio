@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.em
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
    context: LedgerContext, sessionKey: String, portfolio: Portfolio, accounts: PageRows<Account>,
    hidden: Boolean, compact: Boolean, remote: Boolean, valuing: Boolean, onValue: (() -> Unit)?,
    trend: (@Composable () -> Unit)?,
    onHistory: () -> Unit, onPrivacy: () -> Unit, onInspect: (Int) -> Unit, onEdit: (Editor) -> Unit,
    onAddAccount: () -> Unit, onRedeem: () -> Unit
) {
    var platform by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<AssetKind?>(null) }
    var showCategorySheet by rememberSaveable { mutableStateOf(false) }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }
    val settings = LocalContext.current.getSharedPreferences("ledger_display", 0)
    val scope = "holdings_${sessionKey}_${context.ledgerId ?: "family"}"
    var sort by remember(scope) {
        mutableStateOf(HoldingSort.restore(settings.getString("${scope}_sort", null)))
    }
    var pinned by remember(scope) {
        mutableStateOf(settings.getStringSet("${scope}_pins", null).orEmpty().mapNotNull { it.toIntOrNull() }.toSet())
    }

    val activePlatforms = remember(portfolio) {
        portfolio.positions.flatMap { it.accounts }.map { it.platform }.distinct()
    }
    val platforms = remember(activePlatforms) { listOf(null) + activePlatforms }
    val activeKinds = remember(portfolio) {
        AssetKind.entries.filter { k -> portfolio.positions.any { it.kind == k } }
    }
    val effectivePlatform = platform?.takeIf { it in activePlatforms }
    val effectiveCategory = category?.takeIf { it in activeKinds }

    val activeSort = sort.takeUnless { hidden }
    val visible = remember(portfolio, effectivePlatform, effectiveCategory, activeSort, pinned) {
        portfolio.positions.visibleHoldings(effectivePlatform, effectiveCategory, activeSort, pinned)
    }

    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current

    val listState = pageListState()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = LocalPagePadding.current,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoOverviewZone(
                listState = listState,
                portfolio = portfolio,
                hidden = hidden,
                remote = remote,
                trend = trend,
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

                    FlowRow(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        itemVerticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "持仓 (${visible.size})",
                                style = NumericTextStyles.Section,
                                color = colors.onSurface
                            )
                            if (effectivePlatform != null || effectiveCategory != null) {
                                Text(
                                    text = "重置筛选",
                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                    color = extended.info,
                                    modifier = Modifier.tapTarget { platform = null; category = null }
                                )
                            }
                        }
                        if (portfolio.closed_positions.isNotEmpty()) {
                            Text(
                                text = "已清仓 ${portfolio.closed_positions.size} ›",
                                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.tapTarget(onClick = onHistory)
                            )
                        }
                        if (!hidden) HoldingSortButton(sort) { showSortSheet = true }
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
                        if (accounts.rows == null) ResourceStatus(accounts)
                        else if (accounts.rows?.isEmpty() == true) {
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
                        if (accounts.rows?.isEmpty() == true) {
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
                pinned = position.product_id in pinned,
                onTogglePin = {
                    val id = position.product_id
                    pinned = if (id in pinned) pinned - id else pinned + id
                    settings.edit().putStringSet("${scope}_pins", pinned.map { it.toString() }.toSet()).apply()
                },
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
                    onEdit(Editor(TradeKind.money_update, position.product_id,
                        holdingAccounts = position.accounts.map { it.account_id }))
                }
            )
        }
    }

    if (showSortSheet && !hidden) {
        HoldingSortSheet(sort, onDismiss = { showSortSheet = false }) {
            sort = it
            settings.edit().putString("${scope}_sort", it.key).apply()
            showSortSheet = false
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
    listState: LazyListState,
    portfolio: Portfolio,
    hidden: Boolean,
    remote: Boolean,
    trend: (@Composable () -> Unit)?,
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

    var expanded by rememberSaveable { mutableStateOf(false) }
    val showNet = totals.netAssets != null
    val amount = formatAmount(if (showNet) totals.netAssets else known, hidden, "CNY")
    val marketLabel = if (totals.market_value_cny == null) "已估值市值" else "持仓市值"
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BentoCard(spacing = 10.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (showNet) "净资产" else marketLabel, style = NumericTextStyles.Amount)
                Spacer(Modifier.width(8.dp))
                Text("人民币", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                if (onValue != null) {
                    BentoOutlinedButton(
                        onClick = onValue,
                        enabled = !valuing,
                        minHeight = 30.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        RefreshIcon(valuing)
                        Spacer(Modifier.width(4.dp))
                        ActionLabel(if (valuing) "估值中…" else "更新估值", style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium))
                    }
                }
            }
            Text(
                text = buildAnnotatedString {
                    append(amount)
                    val currencyEnd = amount.indexOf('¥') + 1
                    if (currencyEnd > 0) addStyle(SpanStyle(colors.onSurfaceVariant, .65.em), 0, currencyEnd)
                    val cents = amount.indexOf('.')
                    if (cents > 0) addStyle(SpanStyle(colors.onSurfaceVariant, .62.em), cents, amount.length)
                },
                maxLines = 1,
                style = NumericTextStyles.Hero.copy(lineHeight = 42.sp),
                autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = 36.sp),
                color = colors.onSurface
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OverviewMetric("累计盈亏", totals.netPnl, hidden, signed = true)
                if (hasCash || (showNet && totals.market_value_cny == null)) {
                    OverviewMetric(if (showNet) marketLabel else "含现金总资产",
                        if (showNet) known else totals.netAssets, hidden)
                    OverviewMetric("其中现金", totals.cash, hidden)
                }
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
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Meta("持仓未实现收益率")
                        Badge(
                            text = unrealizedRate,
                            ink = pillInk,
                            background = pillBg,
                            modifier = Modifier.semantics { contentDescription = "持仓未实现收益率 $unrealizedRate" }
                        )
                    }
                }
            }

            if (hasCash && (cashAmount == null || cashIncomeAmount == null)) {
                Meta("部分现金缺少汇率，暂无法折算，请在资金与对账中查看。", extended.warn)
            }
            if (!hidden) trend?.invoke()
        }

        val reveal = remember { MutableTransitionState(expanded) }
        val details = remember { BringIntoViewRequester() }
        // Only undo a scroll we initiated. Respect any scrolling while the card is open.
        var originalOffset by remember { mutableStateOf<Int?>(null) }
        var revealedOffset by remember { mutableStateOf<Int?>(null) }
        LaunchedEffect(reveal.isIdle, expanded) {
            val original = originalOffset ?: return@LaunchedEffect
            if (expanded && reveal.isIdle && reveal.currentState) {
                details.bringIntoView()
                revealedOffset = listState.firstVisibleItemScrollOffset
            } else if (!expanded) {
                val restore = !listState.isScrollInProgress && listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset == revealedOffset && revealedOffset != original
                originalOffset = null
                revealedOffset = null
                if (restore) listState.animateScrollToItem(0, original)
            }
        }
        BentoCard(
            modifier = Modifier.bringIntoViewRequester(details),
            padding = PaddingValues(horizontal = 16.dp, vertical = 6.dp), spacing = 0.dp
        ) {
            val rotation by animateFloatAsState(if (expanded) 180f else 0f, VestioMotion.switch(), label = "收益明细")
            val action = if (expanded) "收起" else "展开明细"
            val source = remember { MutableInteractionSource() }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                    .clickable(interactionSource = source, indication = ripple(), onClickLabel = action) {
                        expanded = !expanded
                        reveal.targetState = expanded
                        if (expanded) originalOffset = listState.firstVisibleItemScrollOffset
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppIcon(VestioIcon.Analysis, tint = colors.tertiary, tier = IconTier.Md)
                Text("收益构成", style = NumericTextStyles.Section)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (!expanded && !hidden && totals.netPnl != null) {
                        Text(formatAmount(totals.netPnl, false, "CNY", signed = true),
                            color = pnlColor(totals.netPnl).takeOrElse { colors.onSurface },
                            style = NumericTextStyles.Label, textAlign = TextAlign.End)
                    }
                }
                Row(Modifier.pressFeedback(source, .95f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    ActionLabel(action, NumericTextStyles.Label.copy(color = colors.onSurfaceVariant))
                    AppIcon(VestioIcon.ChevronDown, Modifier.rotate(rotation), tint = colors.onSurfaceVariant)
                }
            }
            AnimatedVisibility(visibleState = reveal, enter = VestioMotion.expand, exit = VestioMotion.collapse) {
                Column(Modifier.padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PnlSummaryRow("未实现盈亏", totals.unrealized_cny, hidden, signed = true)
                    PnlSummaryRow("已实现盈亏", totals.realized_cny, hidden, signed = true)
                    PnlSummaryRow("累计净分红", totals.dividends_cny, hidden, signed = false)
                    if (hasCash) PnlSummaryRow("现金净收益", totals.cashIncome, hidden, signed = true)
                    BentoDivider()
                    PnlSummaryRow("累计盈亏", totals.netPnl, hidden, signed = true)
                }
            }
        }

        if (portfolio.positions.isNotEmpty()) BentoCard(spacing = 12.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppIcon(VestioIcon.Overview, tint = colors.tertiary, tier = IconTier.Md)
                Text("资产配置", style = NumericTextStyles.Section)
                if (totals.market_value_cny == null) Meta("仅已估值持仓")
                else if (hasCash) Meta("仅持仓")
            }
            if (hidden) Meta("已隐藏分布")
            else if (totalDecimal.signum() <= 0 || byKind.isEmpty()) Meta("暂无有效持仓")
            else {
                Row(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    byKind.forEachIndexed { index, (kind, value) ->
                        val share = value.divide(totalDecimal, 6, RoundingMode.HALF_UP).toFloat()
                        val alpha by animateFloatAsState(
                            if (selectedCategory == null || selectedCategory == kind) 1f else .3f,
                            VestioMotion.switch(), label = "配置筛选"
                        )
                        Spacer(Modifier.weight(share.coerceAtLeast(Float.MIN_VALUE)).fillMaxHeight()
                            .background(extended.series[index].copy(alpha = alpha)))
                    }
                }
                val columns = when {
                    LocalConfiguration.current.screenWidthDp < 364 && byKind.size >= 4 -> 2
                    byKind.size == 5 -> 3
                    else -> 4
                }
                FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    byKind.forEachIndexed { index, (kind, value) ->
                        val pct = value.multiply(BigDecimal("100"))
                            .divide(totalDecimal, 0, RoundingMode.HALF_UP).toPlainString()
                        val active = selectedCategory == kind
                        Column(Modifier.weight(1f).widthIn(min = 72.dp).heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (active) extended.infoBg else Color.Transparent)
                            .semantics { selected = active }
                            .clickable { onSelectCategory(kind) }.padding(4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(7.dp).clip(RoundedCornerShape(2.dp)).background(extended.series[index]))
                                Text(kind.label, style = NumericTextStyles.Meta,
                                    color = if (active) extended.info else colors.onSurfaceVariant)
                            }
                            Text("$pct%", style = NumericTextStyles.Amount, modifier = Modifier.padding(start = 11.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewMetric(label: String, value: String?, hidden: Boolean, signed: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Meta(label)
        Text(formatAmount(value, hidden, "CNY", signed = signed), style = NumericTextStyles.Amount,
            color = if (signed && !hidden) pnlColor(value).takeOrElse { colors.onSurfaceVariant } else colors.onSurface)
    }
}

@Composable
private fun PnlSummaryRow(label: String, value: String?, hidden: Boolean, signed: Boolean) {
    val colors = MaterialTheme.colorScheme
    val ink = if (hidden) colors.onSurfaceVariant
    else if (signed) pnlColor(value).takeOrElse { colors.onSurface }
    else colors.onSurface

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = NumericTextStyles.Body, color = colors.onSurfaceVariant)
        NumberText(
            text = formatAmount(value, hidden, "CNY", signed = signed),
            style = NumericTextStyles.Amount,
            color = ink
        )
    }
}

@Composable
private fun HoldingBentoCard(
    position: Position,
    pinned: Boolean,
    onTogglePin: () -> Unit,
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
    val pending = position.pendingValuation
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
                            .minimumInteractiveComponentSize()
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
            IconToggleButton(
                checked = pinned,
                onCheckedChange = { onTogglePin() },
                colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = colors.secondaryContainer, checkedContentColor = colors.secondary
                )
            ) {
                AppIcon(
                    VestioIcon.Pin, tier = IconTier.Md,
                    modifier = Modifier.rotate(if (pinned) 0f else 40f),
                    contentDescription = (if (pinned) "取消置顶" else "置顶") + position.name
                )
            }
        }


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
        val rightRaw = position.holdingProfit
        val rightColor = if (hidden) colors.onSurfaceVariant
        else pnlColor(rightRaw).takeOrElse { colors.onSurface }

        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(Modifier.padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Meta("人民币市值")
                Text(formatAmount(values.market_value_cny, hidden, "CNY"),
                    style = NumericTextStyles.Section.copy(fontSize = 22.sp, lineHeight = 28.sp))
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Meta(rightLabel)
                NumberText(
                    text = formatAmount(rightRaw, hidden, if (position.kind == AssetKind.money) position.currency else "CNY", signed = true),
                    style = NumericTextStyles.Amount, color = rightColor
                )
            }
        }
        BentoDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Meta(middleLabel)
            Text(middleValue, Modifier.weight(1f), style = NumericTextStyles.Meta,
                color = colors.onSurfaceVariant, textAlign = TextAlign.End)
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
    val label = when (kind) {
        AssetKind.us_stock -> "美股"
        AssetKind.hk_stock -> "港股"
        AssetKind.fund -> "公募"
        AssetKind.qdii -> "QDII"
        AssetKind.money -> "货基"
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(ext.monoBg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(label, style = NumericTextStyles.Micro, color = ext.monoInk, maxLines = 1)
    }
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
