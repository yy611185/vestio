@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.LocalLedgerColors

internal data class AlertReason(val label: String, val status: String, val day: String?) {
    val text get() = when {
        status == "pending_valuation" -> "$label · 待估值"
        day == null -> "$label · 沿用历史有效值"
        else -> "$label · 沿用 ${day.take(10).takeLast(5)}"
    }
}

internal data class ValuationAlert(
    val key: String, val position: Position?, val reasons: List<AlertReason>, val held: Boolean = true
) {
    val pending = reasons.any { it.status == "pending_valuation" }
}

internal data class ValuationAlerts(val visible: List<ValuationAlert>, val ignored: List<ValuationAlert>)

// 旧键在账本和标的之后附加了异常类型和日期，同一标的的历史记录合并为一条。
internal fun normalizeDismissedAlerts(keys: Set<String>): Set<String> = keys.mapNotNullTo(mutableSetOf()) {
    val parts = it.split('|', limit = 3)
    if (parts.size < 2 || (parts[0] != "null" && parts[0].toIntOrNull() == null)) return@mapNotNullTo null
    val productId = parts[1].toIntOrNull() ?: return@mapNotNullTo null
    "${parts[0]}|$productId"
}

internal fun valuationAlerts(
    positions: List<Position>, ledgerId: Int?, dismissed: Set<String>, closedPositions: List<Position> = emptyList()
): ValuationAlerts {
    val remaining = dismissed.filterTo(mutableSetOf()) { it.startsWith("$ledgerId|") }
    val visible = mutableListOf<ValuationAlert>()
    val ignored = mutableListOf<ValuationAlert>()
    for (position in positions) {
        val key = "$ledgerId|${position.product_id}"
        val reasons = position.accounts.flatMap {
            listOf("估值" to it.valuation, "${position.currency}/CNY 汇率" to it.fx)
        }.filter { (_, quote) -> quote.status == "pending_valuation" || quote.status == "stale_fallback" }
            .map { (label, quote) -> AlertReason(label, quote.status, quote.business_date ?: quote.as_of) }
            .distinct()
        if (remaining.remove(key)) ignored.add(ValuationAlert(key, position, reasons))
        else if (reasons.isNotEmpty()) visible.add(ValuationAlert(key, position, reasons))
    }
    // 清仓后仍可解除忽略，不额外保存标的名称或行情。
    if (remaining.isNotEmpty()) {
        val closed = closedPositions.associateBy { "$ledgerId|${it.product_id}" }
        for (key in remaining) ignored.add(ValuationAlert(key, closed[key], emptyList(), held = false))
    }
    return ValuationAlerts(visible.sortedByDescending { it.pending }, ignored)
}

@Composable
internal fun AlertCenter(
    alerts: ValuationAlerts,
    dismiss: (List<String>) -> Unit, restore: (List<String>) -> Unit, inspect: (Int) -> Unit, close: () -> Unit
) {
    var showIgnored by remember { mutableStateOf(false) }
    val (visible, ignored) = alerts
    val itemsToShow = if (showIgnored) ignored else visible
    BentoSheet(onDismissRequest = close) {
        val colors = LocalLedgerColors.current
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("提示中心")
                    BentoSegmentedBar(
                        options = listOf(false, true), selected = showIgnored,
                        label = { if (it) "已忽略（${ignored.size}）" else "待处理（${visible.size}）" },
                        onSelect = { showIgnored = it }, modifier = Modifier.fillMaxWidth()
                    )
                    if (showIgnored) {
                        if (ignored.isEmpty()) Text("暂无已忽略的提醒")
                        else {
                            Meta("手动恢复前，这些标的不会再提醒。")
                            LedgerTextButton(onClick = {
                                restore(ignored.map { it.key })
                                showIgnored = false
                            }) { Text("恢复已忽略") }
                        }
                    } else if (visible.isEmpty()) {
                        Text(if (ignored.isEmpty()) "当前持仓估值状态正常，暂无待处理提醒" else "暂无待处理提醒，可在「已忽略」中查看或恢复。")
                    } else {
                        val pending = visible.count { it.pending }
                        Meta("待估值 $pending · 沿用历史有效值 ${visible.size - pending}")
                        LedgerTextButton(onClick = { dismiss(visible.map { it.key }) }) { Text("全部忽略") }
                    }
                }
            }
            items(itemsToShow, key = { it.key }) { alert ->
                val p = alert.position
                LedgerCard(Modifier.animateItem()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (p != null) {
                            AssetTag(p.kind)
                            Text("${p.code} ${p.name}", Modifier.weight(1f))
                        } else Text("标的 #${alert.key.substringAfter('|')}", Modifier.weight(1f))
                        if (showIgnored) {
                            LedgerTextButton(onClick = { restore(listOf(alert.key)) }) { Text("恢复") }
                        } else if (p != null) IconButton(
                            onClick = { dismiss(listOf(alert.key)) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            AppIcon(
                                VestioIcon.Close,
                                tier = IconTier.Sm,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                contentDescription = "忽略 ${p.code} 估值提示"
                            )
                        }
                    }
                    alert.reasons.forEach { Badge(it.text, colors.warn, colors.warnBg) }
                    if (alert.reasons.isEmpty()) Meta(if (alert.held) "当前估值状态正常" else "当前未持有")
                    if (p != null) LedgerTextButton(onClick = { close(); inspect(p.product_id) }) {
                        Text("查看溯源")
                    }
                }
            }
        }
    }
}
