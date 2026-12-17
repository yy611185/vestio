package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.util.UUID

private val movementNames = linkedMapOf("opening" to "期初现金", "deposit" to "入金", "withdrawal" to "出金",
    "transfer" to "账户转账", "exchange" to "换汇", "stock_transfer" to "股票转仓", "interest" to "现金利息",
    "fee" to "独立费用", "tax" to "独立税费")
private val linkedNames = mapOf("buy" to "买入扣款", "sell" to "卖出到账", "dividend" to "净分红")
private val checkNames = linkedMapOf("cash" to "现金余额", "quantity" to "持仓份额", "cost" to "剩余成本",
    "market_value" to "持仓市值", "dividends" to "累计净分红", "net_assets_cny" to "账户总资产（人民币）")

@Composable
internal fun FundsPage(repository: LedgerRepository, context: LedgerContext, accounts: List<Account>,
    products: List<Product>, hidden: Boolean, revision: Int, operation: LedgerOperation, ready: Boolean,
    onError: (Exception, (String) -> Unit) -> Unit, notify: (String) -> Unit, changed: () -> Unit,
    onHistory: () -> Unit) {
    @Composable
    fun Message(message: String) {
        LazyColumn(Modifier.fillMaxSize(), state = pageListState(), contentPadding = LocalPagePadding.current,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { ActivitySwitch(true, onHistory) }
            item { Text(message) }
        }
    }
    if (repository !is RemoteLedgerRepository) {
        Message("资金和对账功能需要连接在线账本。请在设置中切换数据源。")
        return
    }
    val api = repository.api
    val owner = context.permits(LedgerAction.Record)
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember(revision) { mutableStateOf<JSONObject?>(null) }
    var editor by remember { mutableStateOf<Boolean?>(null) }
    var cancel by remember { mutableStateOf<JSONObject?>(null) }
    val failure: (Exception) -> Unit = { ex -> onError(ex) { error = it } }
    LaunchedEffect(revision) {
        error = null
        try { report = ledgerIo { api.funds(context.ledgerId) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure(e) }
    }
    val data = report
    if (data == null) {
        Message(error ?: "正在读取资金…")
        return
    }
    fun label(id: Int) = accounts.find { it.id == id }?.let { it.platform + " · " + it.name } ?: "#$id"
    val active = accounts.filterNot { it.archived }
    LazyColumn(Modifier.fillMaxSize(), state = pageListState(), contentPadding = LocalPagePadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ActivitySwitch(true, onHistory) }
        item {
            LedgerCard {
                val totals = data.getJSONObject("totals")
                ValueRow("现金合计", formatAmount(totals.optString("cash_cny"), hidden, "CNY"))
                ValueRow("利息减费用及税费", formatAmount(totals.optString("cash_income_cny"), hidden, "CNY"))
                Meta("总盈亏已计入利息减独立费用及税费，未计入现金汇兑损益。")
                val balances = data.getJSONArray("balances")
                if (balances.length() == 0) Meta("尚未启用现金。录入期初或第一笔资金流水，从当日开始联动买卖和分红。")
                for (i in 0 until balances.length()) {
                    val row = balances.getJSONObject(i)
                    ValueRow(label(row.getInt("account_id")), formatAmount(row.getString("amount"), hidden, row.getString("currency")))
                    Meta("自 " + row.getString("start") + " 起 · 折合 " + formatAmount(row.optString("amount_cny"), hidden, "CNY"))
                    if (row.getString("currency") != "CNY") {
                        val fx = row.getJSONObject("fx")
                        if (fx.isNull("value")) Meta("等待汇率")
                        else Meta((if (fx.optString("status") == "stale_fallback") "沿用 " else "汇率 ") +
                            fx.optString("business_date") + " · " + fx.optString("source"))
                    }
                }
                if (owner && active.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (editor == false) {
                            LedgerTextButton(enabled = ready, onClick = { editor = null }) { Text("收起资金表单") }
                        } else {
                            PrimaryButton(enabled = ready, onClick = { editor = false }) { Text("资金或转仓") }
                        }
                        LedgerTextButton(enabled = ready, onClick = { editor = if (editor == true) null else true }) {
                            Text(if (editor == true) "收起对账表单" else "新建对账")
                        }
                    }
                } else if (owner) Meta("请先在设置中添加或恢复投资账户。")
                error?.let { StatusBanner(it, warn = true) }
            }
        }
        if (owner) editor?.let { checking ->
            item(key = "funds-editor-$checking") {
                LedgerCard(Modifier.animateItem()) {
                    key(checking) {
                        EntryEditor(active, products, checking, repository.today, hidden, ready, { editor = null }) { key, body ->
                            operation.run({ api.addEntry(requireNotNull(context.ledgerId), checking, key, body) },
                                { editor = null; changed(); notify("已保存") }, { onError(it, notify) })
                        }
                    }
                }
            }
        }
        for (section in listOf("checks", "entries")) {
            val rows = data.getJSONArray(section)
            item { SectionTitle(if (section == "checks") "对账中心" else "资金与转仓记录") }
            if (section == "checks") item { Meta("结果保留核对当时的日末数值。更正流水后，请重新对账。") }
            if (rows.length() == 0) item { Meta("暂无记录") }
            items(rows.length(), key = { index ->
                val row = rows.getJSONObject(index)
                "$section-${row.optString("origin")}-${row.getInt("id")}"
            }) { index ->
                val row = rows.getJSONObject(index)
                val kind = row.optString("kind")
                val metric = row.optString("metric")
                val target = row.optInt("target_id")
                val product = products.find { it.id == row.optInt("product_id") }
                val currency = row.getString("currency")
                LedgerCard {
                    Text(label(row.getInt("account_id")) + if (target > 0) " → " + label(target) else "")
                    Meta(row.getString("date") + " " + product?.code.orEmpty())
                    fun number(field: String) = if (hidden) "****" else row.getString(field)
                    if (section == "checks") {
                        val matched = !hidden && row.getString("difference").toBigDecimalOrNull()?.signum() == 0
                        ValueRow(checkNames[metric].orEmpty(), if (matched) "一致" else
                            "差额 " + number("difference") + if (metric == "quantity") " 份" else " $currency")
                        Meta("系统 " + number("expected") + " · 对账单 " + number("actual"))
                        row.optJSONArray("sources")?.let { sources ->
                            for (i in 0 until sources.length()) {
                                val item = sources.getJSONObject(i)
                                Meta((if (item.optString("status") == "stale_fallback") "沿用 " else "") +
                                    item.getString("label") + " · " + item.optString("source") + " · " +
                                    formatAmount(item.optString("value"), hidden, digits = 6))
                                Meta("所属 " + item.optString("as_of") + " · 获取 " + item.optString("fetched_at"))
                            }
                        }
                    } else {
                        ValueRow(movementNames[kind] ?: linkedNames[kind].orEmpty(), if (kind == "stock_transfer")
                            number("quantity") + " 股" else formatAmount(row.getString("amount"), hidden, currency))
                        if (kind == "exchange") Meta("到账 " + number("received") + " " + row.getString("target_currency") +
                            " · 汇率 " + formatAmount(row.getString("rate"), hidden, digits = 6))
                        if (owner && row.getString("origin") == "manual") LedgerTextButton(enabled = ready, onClick = { cancel = row }) { Text("撤销") }
                    }
                    if (!hidden && row.optString("note").isNotBlank()) Meta(row.getString("note"))
                }
            }
        }
    }
    cancel?.let { row ->
        AlertDialog(modifier = dialogRim(), containerColor = glassOverlay(), onDismissRequest = { cancel = null }, title = { Text("撤销资金或转仓流水？") },
            text = { Text("撤销 ${row.getString("date")} 的「${movementNames[row.optString("kind")] ?: row.optString("kind")}」后，系统将重新计算余额和持仓。") },
            confirmButton = { LedgerTextButton(enabled = ready, onClick = {
                cancel = null
                operation.run({ api.removeEntry(requireNotNull(context.ledgerId), row.getInt("id"), row.getString("recorded_at")) },
                    { changed(); notify("已撤销") }, failure)
            }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) } }, dismissButton = { LedgerTextButton(onClick = { cancel = null }) { Text("取消") } })
    }
}

@Composable
private fun EntryEditor(accounts: List<Account>, products: List<Product>, checking: Boolean, day: String,
    hidden: Boolean, ready: Boolean, close: () -> Unit, submit: (String, JSONObject) -> Unit) {
    val options = if (checking) checkNames else movementNames
    val request = remember { UUID.randomUUID().toString() }
    var kind by remember { mutableStateOf(options.keys.first()) }
    var account by remember { mutableStateOf(accounts.first()) }
    var date by remember { mutableStateOf(day) }
    var note by remember { mutableStateOf("") }
    var amount by remember(kind) { mutableStateOf("") }
    var received by remember(kind) { mutableStateOf("") }
    val currencies = listOf("CNY", "USD", "HKD")
    var currency by remember(kind) { mutableStateOf("CNY") }
    var other by remember(currency) { mutableStateOf(currencies.first { it != currency }) }
    val targets = accounts.filterNot { it == account }
    var target by remember(account) { mutableStateOf<Account?>(null) }
    val custody = kind == "stock_transfer"
    val paired = custody || kind == "transfer"
    val needsProduct = custody || checking && kind !in listOf("cash", "net_assets_cny")
    var product by remember(kind) { mutableStateOf<Product?>(null) }
    val cleanAmount = normalizeDecimalText(amount)
    val cleanReceived = normalizeDecimalText(received)
    val invalidAmount = cleanAmount.isNotEmpty() && exactDecimal(cleanAmount) == null
    val invalidReceived = kind == "exchange" && cleanReceived.isNotEmpty() && exactDecimal(cleanReceived) == null
    val exchangeRateText = remember(kind, currency, other, cleanAmount, cleanReceived) {
        if (kind != "exchange") null else {
            val paid = exactDecimal(cleanAmount)
            val got = exactDecimal(cleanReceived)
            if (paid != null && got != null && paid.signum() > 0 && got.signum() > 0) {
                if (currency == "CNY") "1 $other ≈ ${paid.divide(got, 4, java.math.RoundingMode.HALF_UP).toPlainString()} CNY"
                else "1 $currency ≈ ${got.divide(paid, 4, java.math.RoundingMode.HALF_UP).toPlainString()} $other"
            } else null
        }
    }
    DropdownField(if (checking) "核对项目" else "变动类型", options.keys.toList(), kind, { options[it].orEmpty() }, { kind = it })
    if (paired && accounts.size < 2) {
        StatusBanner("至少需要两个未归档的投资账户，才能执行${options[kind].orEmpty()}。", warn = true)
    } else {
        InputField("业务日期", date, { date = it })
        DropdownField(if (paired) "转出账户" else "投资账户", accounts, account, { it.platform + " · " + it.name }, { account = it })
        if (paired) DropdownField("转入账户", targets, target, { it.platform + " · " + it.name }, { target = it })
        if (needsProduct) DropdownField("标的", products.filter { !custody || it.kind.name.endsWith("_stock") },
            product, { it.code + " · " + it.name }, { product = it })
        else if (kind != "net_assets_cny") DropdownField(if (kind == "exchange") "付出币种" else "币种", currencies, currency, { it }, { currency = it })
        val ccyLabel = product?.currency ?: if (kind == "net_assets_cny") "CNY" else currency
        InputField(
            (if (checking) "对账单数值" else if (custody) "转仓股数" else if (kind == "exchange") "实际付出" else "金额") +
                if (custody || kind == "quantity") "" else " ($ccyLabel)",
            amount, { amount = it }, KeyboardType.Decimal, hidden
        )
        if (kind == "exchange") {
            DropdownField("到账币种", currencies.filterNot { it == currency }, other, { it }, { other = it })
            InputField("实际到账 ($other)", received, { received = it }, KeyboardType.Decimal, hidden)
            if (exchangeRateText != null && !hidden) Meta("折算汇率参考：$exchangeRateText")
        }
        InputField("备注（选填）", note, { note = it }, obscure = hidden)
        Meta(if (checking) "差额为对账单减系统日末值，不会调整持仓。" else if (custody) "转仓保留原批次和成本，不产生卖出收益。" else "费用和税费只记未计入交易的部分。")
        if (invalidAmount || invalidReceived) Meta("请检查数字格式，千分位须每组三位，小数点请用 .")
        PrimaryButton(enabled = ready && !invalidAmount && !invalidReceived && (!paired || target != null) && (!needsProduct || product != null) && cleanAmount.isNotBlank() && (kind != "exchange" || cleanReceived.isNotBlank()), onClick = {
            val body = JSONObject().put("date", date.trim()).put("account_id", account.id).put("note", note.trim())
                .put("currency", product?.currency ?: if (kind == "net_assets_cny") "CNY" else currency)
                .put(if (checking) "metric" else "kind", kind)
                .put(if (checking) "actual" else if (custody) "quantity" else "amount", cleanAmount)
            if (paired) body.put("target_id", target?.id)
            if (needsProduct) body.put("product_id", product?.id)
            if (kind == "exchange") body.put("target_currency", other).put("received", cleanReceived)
            submit(request, body)
        }) { Text(if (checking) "计算差额并保存" else "保存流水") }
    }
    LedgerTextButton(enabled = ready, onClick = close) { Text("取消") }
}
