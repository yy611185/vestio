@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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

internal data class ValuationAlert(val key: String, val position: Position, val reasons: List<AlertReason>) {
    val pending = reasons.any { it.status == "pending_valuation" }
}

internal fun valuationAlerts(positions: List<Position>, ledgerId: Int?): List<ValuationAlert> =
    positions.mapNotNull { position ->
        val reasons = position.accounts.flatMap {
            listOf("估值" to it.valuation, "${position.currency}/CNY 汇率" to it.fx)
        }.filter { (_, quote) -> quote.status == "pending_valuation" || quote.status == "stale_fallback" }
            .map { (label, quote) -> AlertReason(label, quote.status, quote.business_date ?: quote.as_of) }
            .distinct()
        if (reasons.isEmpty()) return@mapNotNull null
        val states = reasons.map { "${it.label}:${it.status}:${it.day}" }.sorted().joinToString()
        ValuationAlert("$ledgerId|${position.product_id}|$states", position, reasons)
    }.sortedByDescending { it.pending }

internal fun filterAlerts(alerts: List<ValuationAlert>, dismissed: Set<String>) =
    alerts.filterNot { it.key in dismissed }

@Composable
internal fun AlertCenter(
    visible: List<ValuationAlert>, ignored: Int,
    dismiss: (List<String>) -> Unit, restore: () -> Unit, inspect: (Int) -> Unit, close: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = close) {
        val colors = LocalLedgerColors.current
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                val pending = visible.count { it.pending }
                SectionTitle("提示中心")
                Meta("待估值 $pending · 沿用历史有效值 ${visible.size - pending}")
                FlowRow {
                    if (visible.isNotEmpty()) LedgerTextButton(onClick = { dismiss(visible.map { it.key }) }) {
                        Text("全部忽略")
                    }
                    if (ignored > 0) LedgerTextButton(onClick = restore) { Text("恢复已忽略（$ignored）") }
                }
                if (visible.isEmpty()) Text(if (ignored > 0) "已忽略 $ignored 条提醒" else "当前持仓估值状态正常，暂无待处理提醒")
            }
            items(visible, key = { it.key }) { alert ->
                val p = alert.position
                LedgerCard(Modifier.animateItem()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssetTag(p.kind)
                        Text("${p.code} ${p.name}", Modifier.weight(1f))
                        IconButton(
                            onClick = { dismiss(listOf(alert.key)) },
                            modifier = Modifier.size(32.dp)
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
                    LedgerTextButton(onClick = { close(); inspect(p.product_id) }) { Text("查看溯源") }
                }
            }
        }
    }
}
