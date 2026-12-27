package com.example.myapplication.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import kotlin.math.roundToInt

private enum class AnalysisRange(val label: String) {
    OneMonth("近1月"),
    ThreeMonths("近3月"),
    Ytd("今年以来"),
    All("全部")
}

private fun JSONObject.display(key: String, percent: Boolean = false): String {
    val value = optString(key).toBigDecimalOrNull() ?: return "—"
    return value.movePointRight(if (percent) 2 else 0).setScale(2, RoundingMode.HALF_UP)
        .toPlainString() + if (percent) "%" else ""
}

private fun JSONObject.displaySignedPercent(key: String): String {
    val value = optString(key).toBigDecimalOrNull() ?: return "—"
    val scaled = value.movePointRight(2).setScale(2, RoundingMode.HALF_UP)
    val prefix = if (scaled.signum() > 0) "+" else ""
    return prefix + scaled.toPlainString() + "%"
}

private fun sliceAnalysisDays(days: JSONArray, range: AnalysisRange): List<JSONObject> {
    val all = List(days.length()) { days.getJSONObject(it) }
    if (all.isEmpty() || range == AnalysisRange.All) return all
    val lastDate = all.last().optString("date")
    if (lastDate.length < 10) return all
    val cutoff = when (range) {
        AnalysisRange.Ytd -> "${lastDate.take(4)}-01-01"
        AnalysisRange.OneMonth -> subtractDays(lastDate, 30)
        AnalysisRange.ThreeMonths -> subtractDays(lastDate, 90)
        AnalysisRange.All -> return all
    }
    return all.filter { it.optString("date") >= cutoff }.ifEmpty { all }
}

private fun subtractDays(date: String, days: Int): String {
    if (Build.VERSION.SDK_INT >= 26) {
        return runCatching { LocalDate.parse(date.take(10)).minusDays(days.toLong()).toString() }.getOrDefault(date)
    }
    return runCatching {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val parsed = fmt.parse(date.take(10)) ?: return date
        fmt.format(java.util.Date(parsed.time - days * 86_400_000L))
    }.getOrDefault(date)
}

/** Keep loading outside the lazy item so scrolling back to the chart never re-fetches history. */
@Composable
internal fun rememberOverviewTrend(
    repository: LedgerRepository, id: Int?, ledgerIds: List<Int>, revision: Int,
    onError: (Exception, (String) -> Unit) -> Unit
): @Composable () -> Unit {
    if (repository !is RemoteLedgerRepository) return {}
    val api = repository.api
    var days by remember(api, id, ledgerIds, revision) { mutableStateOf<JSONArray?>(null) }
    var error by remember(api, id, ledgerIds, revision) { mutableStateOf<String?>(null) }
    var range by rememberSaveable(id) { mutableStateOf(AnalysisRange.All) }
    LaunchedEffect(api, id, ledgerIds, revision) {
        try {
            days = ledgerIo {
                val history = api.analysis(id, 3, ledgerIds, compact = true).getJSONArray("days")
                var valid = 0
                for (i in 0 until history.length()) {
                    val day = history.getJSONObject(i)
                    if (day.optString("assets").toBigDecimalOrNull() != null && ++valid == 2) break
                }
                history.takeIf { valid >= 2 }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e) { error = it }
        }
    }
    return {
        error?.let { Meta("走势暂不可用 · $it") }
        days?.let { history ->
            val slice = remember(history, range) { sliceAnalysisDays(history, range) }
            RangeSelector(range) { range = it }
            TrendChartSection(slice, "assets", history.length(), compact = true)
        }
    }
}

@Composable
private fun RangeSelector(range: AnalysisRange, onSelect: (AnalysisRange) -> Unit) {
    BentoSegmentedBar(
        options = AnalysisRange.entries,
        selected = range,
        label = { it.label },
        onSelect = onSelect,
        modifier = Modifier.fillMaxWidth(),
        itemHeight = 36.dp,
        highContrast = true
    )
}

@Composable
internal fun PerformancePage(
    repository: LedgerRepository, id: Int?, ledgerIds: List<Int>, revision: Int, hidden: Boolean,
    onPrivacy: () -> Unit, onError: (Exception, (String) -> Unit) -> Unit
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(pageScrollState())
            .padding(LocalPagePadding.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when {
            hidden -> BentoCard {
                SectionTitle("收益分析已隐藏")
                Meta("隐私模式下不加载历史资产与收益图表，保护屏幕隐私。")
                PrimaryButton(onClick = onPrivacy, modifier = Modifier.fillMaxWidth()) {
                    Text("显示金额并查看")
                }
            }
            repository !is RemoteLedgerRepository -> BentoCard {
                SectionTitle("收益分析")
                Meta("收益分析需要连接在线账本。请在设置 → 登录与安全中切换数据源。")
            }
            else -> PerformanceContent(repository.api, id, ledgerIds, revision, onError)
        }
    }
}

@Composable
private fun PerformanceContent(
    api: LedgerApi, id: Int?, ledgerIds: List<Int>, revision: Int,
    onError: (Exception, (String) -> Unit) -> Unit
) {
    var target by rememberSaveable { mutableIntStateOf(3) }
    var metricField by rememberSaveable { mutableStateOf("assets") }
    var range by rememberSaveable { mutableStateOf(AnalysisRange.All) }
    var detailPeriod by rememberSaveable { mutableStateOf("months") }
    var detailPage by rememberSaveable { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var report by remember(api, id, ledgerIds, revision) { mutableStateOf<Pair<Int, JSONObject>?>(null) }
    var error by remember(api, id, revision, target, retry) { mutableStateOf<String?>(null) }

    LaunchedEffect(api, id, ledgerIds, revision, target, retry) {
        try {
            val requested = target
            report = requested to ledgerIo { api.analysis(id, requested, ledgerIds) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e) { error = it }
        }
    }

    val r = report?.second
    if (r == null) {
        BentoCard {
            Text(error ?: "正在计算收益…", style = NumericTextStyles.Body)
            if (error != null) BentoOutlinedButton(onClick = { retry++ }) { Text("重试", style = NumericTextStyles.Label) }
        }
        return
    }
    val days = r.getJSONArray("days")
    if (days.length() == 0) {
        BentoCard {
            SectionTitle("暂无收益记录")
            Meta("账本有交易或资金流水后可查看收益分析与趋势曲线。")
        }
        return
    }

    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val slicedDays = remember(days, range) { sliceAnalysisDays(days, range) }

    // 1. Primary Trend Chart Bento Card
    BentoCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
        BentoSegmentedBar(
            options = listOf("assets", "pnl"),
            selected = metricField,
            label = { if (it == "assets") "含现金总资产" else "累计净盈亏" },
            onSelect = { metricField = it },
            modifier = Modifier.fillMaxWidth()
        )

        TrendChartSection(
            days = slicedDays,
            field = metricField,
            totalDaysCount = days.length()
        )

        RangeSelector(range) { range = it }
    }

    // 2. 2x2 Core KPI Bento Mini-Cards
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val twrRaw = r.optString("twr")
            AnalysisKpiCard(
                label = "时间加权收益率 (TWR)",
                value = r.displaySignedPercent("twr"),
                valueColor = pnlColor(twrRaw).takeOrElse { colors.onSurface },
                caption = "剔除出入金影响",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            val xirrRaw = r.optString("xirr")
            AnalysisKpiCard(
                label = "年化内部收益率 (XIRR)",
                value = r.displaySignedPercent("xirr"),
                valueColor = pnlColor(xirrRaw).takeOrElse { colors.onSurface },
                caption = "综合资金进出时间",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val ddRaw = r.optString("drawdown")
            val ddDisplay = ddRaw.toBigDecimalOrNull()?.let {
                val pct = it.movePointRight(2).setScale(2, RoundingMode.HALF_UP)
                (if (pct.signum() > 0) "-" else "") + pct.abs().toPlainString() + "%"
            } ?: "—"
            AnalysisKpiCard(
                label = "最大回撤",
                value = ddDisplay,
                valueColor = colors.onSurface,
                caption = "区间峰值至谷底",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            val divRaw = r.optString("dividend_total")
            val fxRaw = r.optString("fx_total")
            AnalysisKpiCard(
                label = "累计净分红",
                value = formatAmount(divRaw, false, "CNY"),
                valueColor = colors.onSurface,
                caption = "持仓汇兑 ${formatAmount(fxRaw, false, "CNY", signed = true)}",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
        Text(
            "注：核心 KPI 与年化基准比较均按账本完整统计区间计算。",
            style = NumericTextStyles.Micro,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }

    // 3. Annualized Benchmark Comparison Bento Card
    BentoCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
        SectionTitle("年化基准比较")
        BentoSegmentedBar(
            options = listOf(0, 3, 5, 8, 10),
            selected = target,
            label = { "$it%" },
            onSelect = { target = it },
            modifier = Modifier.fillMaxWidth()
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(colors.background)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val synced = report?.first == target
            val twrDec = r.optString("twr").toBigDecimalOrNull()
            val benchDec = if (synced) r.optString("benchmark").toBigDecimalOrNull() else null
            val excessRaw = if (synced) r.optString("excess") else null
            val scaleMax = listOfNotNull(twrDec?.abs(), benchDec?.abs()).maxOrNull()
                ?.takeIf { it.signum() > 0 } ?: BigDecimal("0.20")

            BenchmarkBarRow(
                label = "组合 TWR",
                valueText = r.displaySignedPercent("twr"),
                valueColor = pnlColor(r.optString("twr")).takeOrElse { colors.onSurface },
                barColor = pnlColor(r.optString("twr")).takeOrElse { colors.primary },
                fraction = twrDec?.abs()?.divide(scaleMax, 4, RoundingMode.HALF_UP)?.toFloat()?.coerceIn(0.04f, 1f) ?: 0f
            )
            BenchmarkBarRow(
                label = "同期基准 ($target%)",
                valueText = if (synced) r.displaySignedPercent("benchmark") else if (error == null) "计算中…" else "—",
                valueColor = colors.onSurfaceVariant,
                barColor = colors.onSurfaceVariant,
                fraction = benchDec?.abs()?.divide(scaleMax, 4, RoundingMode.HALF_UP)?.toFloat()?.coerceIn(0.04f, 1f) ?: 0f
            )
            BentoDivider()
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("超额收益", style = NumericTextStyles.Label.copy(fontWeight = FontWeight.Medium), color = colors.onSurface)
                if (synced && excessRaw != null && excessRaw.toBigDecimalOrNull() != null) {
                    val sign = excessRaw.toBigDecimal().signum()
                    Badge(
                        text = r.displaySignedPercent("excess"),
                        ink = pnlColor(excessRaw).takeOrElse { colors.onSurface },
                        background = if (sign > 0) extended.pnlPositiveBg else if (sign < 0) extended.pnlNegativeBg else colors.surface
                    )
                } else {
                    Text("—", style = NumericTextStyles.Amount, color = colors.onSurfaceVariant)
                }
            }
            if (!synced && error != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Meta(error.orEmpty(), MaterialTheme.colorScheme.error)
                    BentoOutlinedButton(onClick = { retry++ }) { Text("重试", style = NumericTextStyles.Meta) }
                }
            }
        }
    }

    // 4. Asset Allocation Breakdown Bento Card (Donut + 5-row Table)
    BentoCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
        SectionTitle("当前资产配置 · 人民币")
        val allocation = r.getJSONObject("allocation")
        val labelSpecs = listOf(
            "us_stock" to "美股",
            "qdii" to "QDII",
            "money" to "货基",
            "hk_stock" to "港股",
            "fund" to "公募",
            "cash" to "现金"
        )
        val entries = labelSpecs.mapNotNull { (key, label) ->
            val a = allocation.optJSONObject(key) ?: return@mapNotNull null
            val weight = a.optString("weight").takeIf { !a.isNull("weight") }?.toBigDecimalOrNull()?.toFloat()
            Triple(label, a.optString("value"), a.display("weight", true) to weight)
        }.sortedByDescending { it.third.second ?: Float.NEGATIVE_INFINITY }

        if (entries.isEmpty()) {
            Meta("暂无持仓或现金余额")
        } else {
            val validDonut = entries.all { (_, _, pair) -> pair.second != null && pair.second!! >= 0f && pair.second!! <= 1.0001f } &&
                entries.sumOf { (it.third.second ?: 0f).toDouble() } > 0.0
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (validDonut) {
                    DonutChart(
                        slices = entries.mapIndexed { index, entry -> extended.series[index] to (entry.third.second ?: 0f) },
                        size = 88.dp,
                        strokeWidth = 10.dp
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    entries.forEachIndexed { index, (label, amountRaw, weightPair) ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(extended.series[index]))
                            Text(label, style = NumericTextStyles.Meta, color = colors.onSurface, modifier = Modifier.weight(1f))
                            NumberText(
                                formatAmount(amountRaw, false, "CNY"),
                                NumericTextStyles.Micro,
                                colors.onSurfaceVariant
                            )
                            Text(
                                weightPair.first,
                                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(46.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // 5. Periodic Breakdown Bento Card (Decision 3: Retained in Swiss Bento Style)
    BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
        SectionTitle("收益明细 · 人民币")
        BentoSegmentedBar(
            options = listOf("days", "months", "years"),
            selected = detailPeriod,
            label = { when (it) { "days" -> "按日"; "months" -> "按月"; else -> "按年" } },
            onSelect = { detailPeriod = it; detailPage = 0 },
            modifier = Modifier.fillMaxWidth()
        )
        val rows = r.getJSONArray(detailPeriod)
        if (rows.length() == 0) {
            Meta("暂无区间收益记录")
        } else {
            val end = rows.length() - detailPage.coerceAtMost((rows.length() - 1) / 6) * 6
            val startIdx = maxOf(0, end - 6)
            for (i in end - 1 downTo startIdx) {
                val row = rows.getJSONObject(i)
                val gainRaw = row.optString("gain")
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(row.getString("date"), style = NumericTextStyles.Label, color = colors.onSurface)
                            if (row.optBoolean("stale")) Badge("沿用", extended.warn, extended.warnBg)
                        }
                        NumberText(
                            formatAmount(gainRaw, false, "CNY", signed = true),
                            NumericTextStyles.Amount,
                            pnlColor(gainRaw).takeOrElse { colors.onSurface }
                        )
                    }
                    Meta("持仓汇兑 ${formatAmount(row.optString("fx"), false, "CNY", signed = true)} · 净分红 ${formatAmount(row.optString("dividend"), false, "CNY")}")
                }
                if (i > startIdx) BentoDivider()
            }
            if (end > 6 || detailPage > 0) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (end > 6) BentoOutlinedButton(onClick = { detailPage++ }, modifier = Modifier.weight(1f)) {
                        Text("更早", style = NumericTextStyles.Meta)
                    }
                    if (detailPage > 0) BentoOutlinedButton(onClick = { detailPage-- }, modifier = Modifier.weight(1f)) {
                        Text("较新", style = NumericTextStyles.Meta)
                    }
                }
            }
        }
        Meta("收益率按总资产扣除外部资金流计算，含现金汇兑。净盈亏沿用总览口径。缺值或无法计算时显示 —。")
    }
}

@Composable
private fun AnalysisKpiCard(
    label: String,
    value: String,
    valueColor: Color,
    caption: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    BentoCard(modifier = modifier, padding = PaddingValues(12.dp), spacing = 4.dp) {
        Text(label, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        NumberText(value, NumericTextStyles.Section, valueColor)
        Text(caption, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BenchmarkBarRow(
    label: String,
    valueText: String,
    valueColor: Color,
    barColor: Color,
    fraction: Float
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, style = NumericTextStyles.Meta, color = colors.onSurface, modifier = Modifier.width(88.dp), maxLines = 1)
        Box(
            Modifier
                .weight(1f)
                .height(8.dp)
                .clip(CircleShape)
                .background(colors.surface)
        ) {
            if (fraction > 0f) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction)
                        .clip(CircleShape)
                        .background(barColor)
                )
            }
        }
        NumberText(
            valueText,
            NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
            valueColor
        )
    }
}

@Composable
private fun TrendChartSection(
    days: List<JSONObject>, field: String, totalDaysCount: Int, compact: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val values = remember(days, field) {
        days.map { it.optString(field).toBigDecimalOrNull() }.dropWhile { it == null }
    }
    val valid = remember(values) { values.filterNotNull() }
    var cursor by remember(days, field) { mutableStateOf<Int?>(null) }
    val selectedDay = days.getOrNull(cursor ?: days.lastIndex) ?: return
    val selectedRaw = selectedDay.optString(field)
    val start = days.size - values.size
    val firstVal = valid.firstOrNull()
    val currentVal = selectedRaw.toBigDecimalOrNull()
    val deltaStr = if (!compact && field == "assets" && firstVal != null && currentVal != null) {
        formatAmount(currentVal.subtract(firstVal).toPlainString(), false, "CNY", signed = true)
    } else null

    if (!compact) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            NumberText(
                text = formatAmount(selectedRaw, false, "CNY", signed = field == "pnl"),
                style = NumericTextStyles.Hero,
                color = if (field == "pnl") pnlColor(selectedRaw).takeOrElse { colors.onSurface } else colors.onSurface
            )
            if (deltaStr != null && firstVal != null && currentVal != null) {
                val diff = currentVal.subtract(firstVal)
                Badge(
                    text = deltaStr,
                    ink = pnlColor(diff.toPlainString()).takeOrElse { colors.onSurface },
                    background = if (diff.signum() > 0) extended.pnlPositiveBg else if (diff.signum() < 0) extended.pnlNegativeBg else colors.background
                )
            }
        }
        val subtitle = buildString {
            append(if (cursor == null) "截至 " else "选中 ")
            append(selectedDay.optString("date"))
            append(if (field == "assets") " · 含现金及持仓市值" else " · 累计净盈亏")
            if (selectedDay.optBoolean("stale")) append(" · 沿用前值")
        }
        Meta(subtitle)
    }

    if (valid.isEmpty()) {
        Meta("暂无完整估值，请核对行情和汇率。")
        return
    }
    val firstDate = days[start].optString("date")
    if (valid.size == 1) {
        Meta("仅 $firstDate 有估值，至少需要两天数据才能绘制曲线。")
        return
    }

    val points = remember(values) {
        val low = valid.min()
        val high = valid.max()
        values.map { value ->
            value?.let {
                if (high.compareTo(low) == 0) 0.5f
                else (high - it).divide(high - low, MathContext.DECIMAL64).toFloat()
            }
        }
    }
    val strokeColor = colors.tertiary
    val gridColor = extended.heroDivider
    val surfaceColor = colors.surface
    val mutedColor = colors.onSurfaceVariant
    val feedback = LocalHapticFeedback.current
    val reveal = remember(days, field) { Animatable(0f) }
    LaunchedEffect(days, field) { reveal.animateTo(1f, VestioMotion.data()) }

    Box(Modifier.fillMaxWidth().height(if (compact) 120.dp else 160.dp)) {
        Spacer(
            Modifier
                .fillMaxSize()
                .pointerInput(days, field) {
                    val inset = 8.dp.toPx()
                    fun inspect(x: Float) {
                        val fraction = ((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val next = start + (fraction * points.lastIndex).roundToInt()
                        if (cursor != next) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        cursor = next
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { inspect(it.x) },
                        onDragEnd = { cursor = null },
                        onDragCancel = { cursor = null }
                    ) { change, _ -> inspect(change.position.x) }
                }
                .drawWithCache {
                    val inset = 8.dp.toPx()
                    val bottom = size.height - inset
                    fun x(i: Int) = inset + (size.width - 2 * inset) * i / points.lastIndex
                    val line = Path()
                    val area = Path()
                    val dots = mutableListOf<Offset>()
                    points.forEachIndexed { i, y ->
                        if (y == null) return@forEachIndexed
                        val px = x(i)
                        val py = inset + y * (bottom - inset)
                        if (points.getOrNull(i - 1) == null) {
                            line.moveTo(px, py)
                            area.moveTo(px, bottom)
                            if (points.getOrNull(i + 1) == null) dots.add(Offset(px, py))
                        } else line.lineTo(px, py)
                        area.lineTo(px, py)
                        if (points.getOrNull(i + 1) == null) {
                            area.lineTo(px, bottom)
                            area.close()
                        }
                    }
                    val fill = Brush.verticalGradient(listOf(strokeColor.copy(alpha = 0.20f), Color.Transparent))
                    val stroke = Stroke(2.dp.toPx())
                    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
                    onDrawBehind {
                        for (g in 1..3) {
                            val gy = size.height * g / 4f
                            drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), 1.dp.toPx(), pathEffect = dash)
                        }
                        val index = cursor?.minus(start)
                        clipRect(right = size.width * if (index == null) reveal.value else 1f) {
                            drawPath(area, fill)
                            drawPath(line, strokeColor, style = stroke)
                            dots.forEach { drawCircle(strokeColor, 3.dp.toPx(), it) }
                        }
                        if (index != null && index in points.indices) {
                            val px = x(index)
                            drawLine(mutedColor.copy(alpha = 0.55f), Offset(px, inset), Offset(px, bottom), 1.dp.toPx(), pathEffect = dash)
                            points[index]?.let {
                                val center = Offset(px, inset + it * (bottom - inset))
                                drawCircle(surfaceColor, 5.5.dp.toPx(), center)
                                drawCircle(strokeColor, 3.5.dp.toPx(), center)
                            }
                        }
                    }
                }
        )
    }

    if (compact && cursor != null) {
        val stale = if (selectedDay.optBoolean("stale")) " · 沿用前值" else ""
        Text(
            "${selectedDay.optString("date")}  ${formatAmount(selectedRaw, false, "CNY")}$stale",
            style = NumericTextStyles.Micro, color = colors.onSurface
        )
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Meta(firstDate.takeLast(5))
        if (days.size - start >= 3) Meta(days[(start + days.lastIndex) / 2].optString("date").takeLast(5))
        Text(
            days.last().optString("date").takeLast(5),
            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface
        )
    }
    if (valid.size < days.size) {
        Meta("当前区间有 ${days.size - valid.size} 天缺少估值或汇率，缺值处断开显示。")
    } else if (!compact && days.size < totalDaysCount) {
        Meta("已切换至区间视图（共 ${days.size} 个估值日）")
    }
}
