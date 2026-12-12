package com.example.myapplication.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.LedgerApi
import com.example.myapplication.data.Portfolio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
internal fun Performance(api: LedgerApi, id: Int?, portfolio: Portfolio) {
    var open by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableIntStateOf(3) }
    var report by remember(portfolio, target, id) { mutableStateOf<JSONObject?>(null) }
    var error by remember(portfolio, target, id) { mutableStateOf(false) }
    val chevronAngle by animateFloatAsState(if (open) 180f else 0f, label = "PerfChevron")

    LaunchedEffect(open, api, portfolio, target, id) {
        if (!open) return@LaunchedEffect
        error = false
        try {
            report = withContext(Dispatchers.IO) { api.analysis(id, target) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        }
    }

    LedgerCard {
        LedgerTextButton(onClick = { open = !open }) {
            AppIcon(
                VestioIcon.ChevronDown,
                tier = IconTier.Xs,
                modifier = Modifier.graphicsLayer { rotationZ = chevronAngle }
            )
            Spacer(Modifier.width(4.dp))
            Text(if (open) "收起收益分析" else "展开收益分析")
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val r = report
                if (r == null) {
                    Text(if (error) "暂时无法读取，收起后可重试" else "正在计算…")
                } else {
                    val days = r.getJSONArray("days")
                    if (days.length() == 0) {
                        Text("暂无历史记录")
                    } else {
                        Trend(days, "assets", "总资产")
                        Trend(days, "pnl", "累计净盈亏")
                        Text("TWR ${r.display("twr", true)}    XIRR ${r.display("xirr", true)}")
                        Text("最大回撤 ${r.display("drawdown", true)}")
                        Text("累计净分红 ¥${r.display("dividend_total")}    累计持仓汇兑 ¥${r.display("fx_total")}")
                        LedgerTextButton(onClick = { target = when (target) { 0 -> 3; 3 -> 5; 5 -> 8; 8 -> 10; else -> 0 } }) {
                            Text("切换年化基准 $target% · 同期 ${r.display("benchmark", true)}")
                        }
                        Text("超额收益 ${r.display("excess", true)}")
                        Text("当前资产配置 · 人民币", style = MaterialTheme.typography.titleMedium)
                        val allocation = r.getJSONObject("allocation")
                        val labels = mapOf("cash" to "现金", "fund" to "公募", "money" to "货基",
                            "qdii" to "QDII", "us_stock" to "美股", "hk_stock" to "港股")
                        for ((key, label) in labels) {
                            val a = allocation.optJSONObject(key) ?: continue
                            Text("$label    ${a.display("value")}    ${a.display("weight", true)}")
                        }
                        var period by rememberSaveable { mutableStateOf("months") }
                        var page by rememberSaveable { mutableIntStateOf(0) }
                        Chips(
                            options = listOf("days", "months", "years"),
                            selected = period,
                            label = { k -> when (k) { "days" -> "按日"; "months" -> "按月"; else -> "按年" } },
                            onSelect = { period = it; page = 0 }
                        )
                        val rows = r.getJSONArray(period)
                        val end = (rows.length() - page * 6).coerceAtLeast(0)
                        for (i in end - 1 downTo maxOf(0, end - 6)) {
                            val row = rows.getJSONObject(i)
                            Text(row.getString("date") + "   净收益 " + row.display("gain") +
                                if (row.optBoolean("stale")) " · 沿用前值" else "")
                            Text("持仓汇兑 ${row.display("fx")}   净分红 ${row.display("dividend")}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Row {
                            if (end > 6) LedgerTextButton(onClick = { page++ }) { Text("更早") }
                            if (page > 0) LedgerTextButton(onClick = { page-- }) { Text("更新") }
                        }
                        Text("收益率按总资产扣除外部资金流计算，含现金汇兑。净盈亏沿用总览口径。缺值或无法计算时显示 —。")
                    }
                }
            }
        }
    }
}

@Composable
private fun Trend(days: JSONArray, field: String, title: String) {
    val values = remember(days, field) {
        List(days.length()) { days.getJSONObject(it).optString(field).toBigDecimalOrNull() }
    }
    val low = values.filterNotNull().minOrNull()
    val high = values.filterNotNull().maxOrNull()
    val color = MaterialTheme.colorScheme.primary
    val last = days.getJSONObject(days.length() - 1)
    Text("$title (¥)   " + last.display(field), style = MaterialTheme.typography.titleMedium)
    if (low != null && high != null) Canvas(Modifier.fillMaxWidth().height(88.dp)) {
        var previous: Offset? = null
        values.forEachIndexed { i, v ->
            if (v == null) previous = null else {
                val y = if (high == low) .5f else (high - v).divide(high - low, MathContext.DECIMAL64).toFloat()
                val point = Offset(size.width * i / maxOf(1, values.lastIndex), 4 + y * (size.height - 8))
                previous?.let { drawLine(color, it, point, 2.dp.toPx()) } ?: drawCircle(color, 3.dp.toPx(), point)
                previous = point
            }
        }
    }
    Text(days.getJSONObject(0).getString("date") + " — " + last.getString("date"),
        style = MaterialTheme.typography.bodySmall)
}
