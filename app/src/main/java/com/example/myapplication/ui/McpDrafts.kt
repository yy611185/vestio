package com.example.myapplication.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.TradeKind
import org.json.JSONObject

private data class DraftDecision(val draft: JSONObject, val confirm: Boolean)

@Composable
internal fun McpDrafts(drafts: List<JSONObject>, busy: Boolean, hidden: Boolean, onDecision: (Int, Boolean) -> Unit) {
    var decision by remember(drafts, hidden) { mutableStateOf<DraftDecision?>(null) }
    Meta("草稿在提交后 15 分钟内有效。只有你在此确认后，交易才会记入账本。")
    if (drafts.isEmpty()) Meta("暂无待确认交易")
    drafts.forEach { draft ->
        BentoDivider()
        DraftPreview(draft, hidden)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(enabled = !busy && !hidden, onClick = { decision = DraftDecision(draft, true) }) {
                Text("确认新增")
            }
            LedgerTextButton(enabled = !busy, onClick = { decision = DraftDecision(draft, false) }) {
                Text("拒绝", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    decision?.let { (draft, confirm) ->
        AlertDialog(
            modifier = bentoDialogRim(), containerColor = bentoDialogSurface(),
            onDismissRequest = { decision = null },
            title = { Text(if (confirm) "确认将这笔交易记入账本？" else "拒绝这笔交易草稿？") },
            text = { DraftPreview(draft, hidden, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                LedgerTextButton(enabled = !busy, onClick = {
                    decision = null
                    onDecision(draft.getInt("id"), confirm)
                }) {
                    if (confirm) Text("确认入账")
                    else Text("确认拒绝", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { LedgerTextButton(onClick = { decision = null }) { Text("取消") } }
        )
    }
}

private fun JSONObject.draftValue(key: String) = if (isNull(key)) null else getString(key)

@Composable
private fun DraftPreview(draft: JSONObject, hidden: Boolean, modifier: Modifier = Modifier) {
    val trade = draft.getJSONObject("trade")
    val kind = TradeKind.valueOf(trade.getString("kind"))
    val currency = draft.getString("currency")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("${trade.getString("date")} · ${kind.label} · ${draft.getString("product_name")}" +
            "（${draft.getString("market")} ${draft.getString("product_code")} · $currency）",
            style = MaterialTheme.typography.titleSmall)
        Meta("账本 ${draft.getString("ledger_name")} #${draft.getInt("ledger_id")} · " +
            "${draft.getString("platform")} / ${draft.getString("account_name")} #${trade.getInt("account_id")}")
        if (hidden) Meta("交易明细已隐藏，请关闭金额隐藏后再确认入账。")
        else DraftAmounts(draft, trade, kind, currency)
        Meta("来源令牌 ${draft.getString("token_name")} #${draft.getInt("token_id")} · 草稿 #${draft.getInt("id")}")
        Meta("${mcpTime(draft.getString("created_at"))} 提交 · ${mcpTime(draft.getString("expires_at"))} 到期")
    }
}

@Composable
private fun DraftAmounts(draft: JSONObject, trade: JSONObject, kind: TradeKind, currency: String) {
    val quantity = trade.draftValue("quantity")
    val price = trade.draftValue("price")
    val gross = trade.draftValue("amount") ?: if (quantity != null && price != null) {
        quantity.toBigDecimal().multiply(price.toBigDecimal()).stripTrailingZeros().toPlainString()
    } else null
    quantity?.let { NumberText("数量 $it") }
    price?.let { NumberText("单价 $it") }
    gross?.let { NumberText("金额 $it $currency") }
    trade.draftValue("fee")?.let { NumberText("费用 $it $currency") }
    trade.draftValue("ratio")?.let { NumberText("拆股比例 $it") }
    trade.draftValue("balance")?.let { NumberText("余额 $it $currency") }
    trade.draftValue("income")?.let {
        val label = if (trade.optString("income_mode") == "cumulative") "累计收益" else "新增收益"
        NumberText("$label $it $currency")
    }
    if (kind != TradeKind.money_update && kind != TradeKind.split && kind != TradeKind.opening) {
        val label = if (kind == TradeKind.reinvest) "净再投金额" else "预计现金流"
        val cash = draft.draftValue("cash")?.let { "$it $currency" } ?: "暂无数据"
        NumberText("$label $cash")
    }
    draft.draftValue("quantity_after")?.let { NumberText("交易日末份额 $it") }
    trade.draftValue("note")?.takeIf { it.isNotEmpty() }?.let { Meta("备注 $it") }
}
