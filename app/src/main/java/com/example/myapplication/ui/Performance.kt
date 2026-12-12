package com.example.myapplication.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.math.MathContext
import java.math.RoundingMode

private fun JSONObject.display(key: String, percent: Boolean = false): String {
    val value = optString(key).toBigDecimalOrNull() ?: return "—"
    return value.movePointRight(if (percent) 2 else 0).setScale(2, RoundingMode.HALF_UP)
        .toPlainString() + if (percent) "%" else ""
}

@Composable
internal fun PerformancePage(
    repository: LedgerRepository, id: Int?, revision: Int, hidden: Boolean,
    onPrivacy: () -> Unit, onError: (Exception, (String) -> Unit) -> Unit
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("收益分析")
            LedgerTextButton(onClick = onPrivacy) {
                AppIcon(if (hidden) VestioIcon.Eye else VestioIcon.EyeOff)
                Spacer(Modifier.width(4.dp))
                Text(if (hidden) "显示金额" else "隐藏金额")
            }
        }
        when {
            hidden -> LedgerCard {
                Text("已隐藏收益分析，保护屏幕隐私。")
                PrimaryButton(onClick = onPrivacy) { Text("显示金额并查看") }
            }
            repository !is RemoteLedgerRepository -> LedgerCard {
                Meta("收益分析需要连接在线账本。请在设置中切换数据源。")
            }
            else -> LedgerCard { Performance(repository.api, id, revision, onError) }
        }
    }
}

@Composable
private fun Performance(api: LedgerApi, id: Int?, revision: Int, onError: (Exception, (String) -> Unit) -> Unit) {
    var target by rememberSaveable { mutableIntStateOf(3) }
    var retry by remember { mutableIntStateOf(0) }
    var report by remember(api, id, revision) { mutableStateOf<Pair<Int, JSONObject>?>(null) }
    var error by remember(api, id, revision, target, retry) { mutableStateOf<String?>(null) }
    LaunchedEffect(api, id, revision, target, retry) {
        try {
            val requested = target
            report = requested to ledgerIo { api.analysis(id, requested) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e) { error = it }
        }
    }

    val r = report?.second
    if (r == null) {
        Text(error ?: "正在计算收益…")
        if (error != null) LedgerTextButton(onClick = { retry++ }) { Text("重试") }
        return
    }
    val days = r.getJSONArray("days")
    if (days.length() == 0) {
        Text("暂无历史记录。账本有交易或资金流水后可查看收益分析。")
        return
    }
    Trend(days, "assets", "含现金总资产")
    Trend(days, "pnl", "累计净盈亏")
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ValueRow("时间加权收益率 (TWR)", r.display("twr", true))
    Meta("剔除出入金影响，衡量真实投资能力")
    ValueRow("年化内部收益率 (XIRR)", r.display("xirr", true))
    Meta("综合资金进出时间的实际年化回报")
    ValueRow("最大回撤", r.display("drawdown", true))
    ValueRow("累计净分红", formatAmount(r.optString("dividend_total"), false, "CNY"))
    ValueRow("累计持仓汇兑", formatAmount(r.optString("fx_total"), false, "CNY", signed = true), pnlColor(r.optString("fx_total")))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Meta("年化基准比较")
    Chips(listOf(0, 3, 5, 8, 10), target, { "$it%" }, { target = it })
    if (report?.first == target) {
        ValueRow("同期基准 ($target%)", r.display("benchmark", true))
        ValueRow("超额收益", r.display("excess", true), pnlColor(r.optString("excess")))
    } else {
        ValueRow("同期基准 ($target%)", if (error == null) "计算中…" else "—")
        ValueRow("超额收益", "—")
        error?.let { Text(it); LedgerTextButton(onClick = { retry++ }) { Text("重试") } }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    SectionTitle("当前资产配置 · 人民币")
    val allocation = r.getJSONObject("allocation")
    val labels = mapOf("cash" to "现金", "fund" to "公募", "money" to "货基",
        "qdii" to "QDII", "us_stock" to "美股", "hk_stock" to "港股")
    if (allocation.length() == 0) Meta("暂无持仓或现金余额")
    for ((key, label) in labels) {
        val a = allocation.optJSONObject(key) ?: continue
        ValueRow(label, "¥${a.display("value")} · ${a.display("weight", true)}")
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    SectionTitle("收益明细 · 人民币")
    var period by rememberSaveable { mutableStateOf("months") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    Chips(
        options = listOf("days", "months", "years"),
        selected = period,
        label = { k -> when (k) { "days" -> "按日"; "months" -> "按月"; else -> "按年" } },
        onSelect = { period = it; page = 0 }
    )
    val rows = r.getJSONArray(period)
    val end = rows.length() - page.coerceAtMost((rows.length() - 1) / 6) * 6
    for (i in end - 1 downTo maxOf(0, end - 6)) {
        val row = rows.getJSONObject(i)
        val gainRaw = row.optString("gain")
        ValueRow(
            row.getString("date") + if (row.optBoolean("stale")) " · 沿用" else "",
            row.display("gain"),
            pnlColor(gainRaw)
        )
        Meta("持仓汇兑 ${row.display("fx")} · 净分红 ${row.display("dividend")}")
    }
    Row {
        if (end > 6) LedgerTextButton(onClick = { page++ }) { Text("更早") }
        if (page > 0) LedgerTextButton(onClick = { page-- }) { Text("较新") }
    }
    Meta("收益率按总资产扣除外部资金流计算，含现金汇兑。净盈亏沿用总览口径。缺值或无法计算时显示 —。")
}

@Composable
private fun Trend(days: JSONArray, field: String, title: String) {
    val values = remember(days, field) {
        List(days.length()) { days.getJSONObject(it).optString(field).toBigDecimalOrNull() }
            .dropWhile { it == null }
    }
    val valid = remember(values) { values.filterNotNull() }
    var cursor by remember(days) { mutableStateOf<Int?>(null) }
    val last = days.getJSONObject(cursor ?: (days.length() - 1))
    Text("$title (¥)   " + last.display(field), style = MaterialTheme.typography.titleMedium)
    val start = days.length() - values.size
    if (valid.isEmpty()) {
        Meta("暂无完整估值，请核对行情和汇率。")
        return
    }
    val first = days.getJSONObject(start).getString("date")
    if (valid.size == 1) {
        Meta("仅 $first 有估值，至少需要两天数据才能绘制曲线。")
    } else {
        val points = remember(values) {
            val low = valid.min()
            val high = valid.max()
            values.map { value ->
                value?.let { if (high.compareTo(low) == 0) .5f else
                    (high - it).divide(high - low, MathContext.DECIMAL64).toFloat() }
            }
        }
        val color = if (field == "assets") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary
        val feedback = LocalHapticFeedback.current
        val reveal = remember { Animatable(0f) }
        LaunchedEffect(Unit) { reveal.animateTo(1f, VestioMotion.data()) }
        Spacer(Modifier.fillMaxWidth().height(96.dp)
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
                val fill = Brush.verticalGradient(listOf(color.copy(alpha = .18f), color.copy(alpha = 0f)))
                val stroke = Stroke(2.dp.toPx())
                onDrawBehind {
                    val index = cursor?.minus(start)
                    clipRect(right = size.width * if (index == null) reveal.value else 1f) {
                        drawPath(area, fill)
                        drawPath(line, color, style = stroke)
                        dots.forEach { drawCircle(color, 3.dp.toPx(), it) }
                    }
                    if (index != null) {
                        val px = x(index)
                        drawLine(color.copy(alpha = .45f), Offset(px, inset), Offset(px, bottom), 1.dp.toPx())
                        points[index]?.let {
                            val center = Offset(px, inset + it * (bottom - inset))
                            drawCircle(color.copy(alpha = .2f), 8.dp.toPx(), center)
                            drawCircle(color, 4.dp.toPx(), center)
                        }
                    }
                }
            })
        Meta(if (cursor == null) first + " — " + last.getString("date") else last.getString("date"))
    }
    if (last.optBoolean("stale")) Meta("所示日期沿用前值")
    if (valid.size < days.length()) Meta("${days.length() - valid.size} 天缺少估值或汇率，未绘制。")
}
