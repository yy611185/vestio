package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.math.BigDecimal

private val movementNames = linkedMapOf(
    "opening" to "期初现金", "deposit" to "入金", "withdrawal" to "出金",
    "transfer" to "账户转账", "exchange" to "换汇", "stock_transfer" to "股票转仓",
    "interest" to "现金利息", "fee" to "独立费用", "tax" to "独立税费"
)
private val linkedNames = mapOf("buy" to "买入扣款", "sell" to "卖出到账", "dividend" to "净分红")
private val checkNames = linkedMapOf(
    "cash" to "现金余额", "quantity" to "持仓份额", "cost" to "剩余成本",
    "market_value" to "持仓市值", "dividends" to "累计净分红", "net_assets_cny" to "账户总资产（人民币）"
)

@Composable
internal fun FundsPage(
    repository: LedgerRepository, context: LedgerContext, accounts: List<Account>,
    ledgerIds: List<Int>, onReadError: (Exception, (String) -> Unit) -> Unit,
    products: List<Product>, hidden: Boolean, revision: Int, flowStore: LedgerFlowStore,
    operation: LedgerOperation, ready: Boolean,
    onError: (Exception, (String) -> Unit) -> Unit, notify: (String) -> Unit, changed: () -> Unit,
    ledgerNames: Map<Int, String>, transferProduct: Int?, clearTransfers: () -> Unit, onHistory: () -> Unit
) {
    @Composable
    fun Message(message: String) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = pageListState(),
            contentPadding = LocalPagePadding.current,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { ActivitySwitch(true, onHistory) }
            item { BentoCard { Text(message, style = NumericTextStyles.Body) } }
        }
    }
    if (repository !is RemoteLedgerRepository) {
        Message("资金和对账功能需要连接在线账本。请在设置中切换数据源。")
        return
    }
    val api = repository.api
    val owner = context.permits(LedgerAction.Record)
    var error by remember { mutableStateOf<String?>(null) }
    var formError by remember { mutableStateOf<String?>(null) }
    var report by remember(context.ledgerId) { mutableStateOf<FundsReport?>(null) }
    var editor by rememberSaveable(context.ledgerId) { mutableStateOf<Boolean?>(null) }
    var cancel by remember(context.ledgerId, revision, owner) { mutableStateOf<CashEntry?>(null) }
    LaunchedEffect(context.ledgerId, ledgerIds, revision) {
        error = null
        try {
            report = ledgerIo { api.funds(context.ledgerId, ledgerIds) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is LedgerHttpException && e.status in listOf(403, 404)) report = null
            onReadError(e) { error = it }
        }
    }
    val data = report
    if (data == null) {
        Message(error ?: "正在读取资金…")
        return
    }

    val labels = remember(accounts, ledgerNames) { accountLabels(accounts, ledgerNames) }
    fun label(id: Int) = labels[id] ?: "#$id"
    val active = accounts.filterNot { it.archived }
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val groupedBalances = remember(data) { data.balances.groupBy { it.accountId } }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = pageListState(),
        contentPadding = LocalPagePadding.current,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ActivitySwitch(true, onHistory) }

        if (transferProduct != null) {
            item {
                BentoCard {
                    SectionTitle("${products.find { it.id == transferProduct }?.name ?: "标的 #$transferProduct"} · 转仓")
                    LedgerTextButton(onClick = clearTransfers) { Text("显示全部资金与对账") }
                }
            }
        } else {
        // 1. Twin Bento Summary Mini-Cards
        item {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BentoCard(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(12.dp), spacing = 4.dp) {
                    Text("现金合计 (CNY)", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                    NumberText(
                        formatAmount(data.cashCny, hidden, "CNY"),
                        NumericTextStyles.Section,
                        colors.onSurface
                    )
                    Text("跨 ${groupedBalances.size} 个已启用账户", style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
                }
                val incomeRaw = data.cashIncomeCny
                BentoCard(modifier = Modifier.weight(1f).fillMaxHeight(), padding = PaddingValues(12.dp), spacing = 4.dp) {
                    Text("利息减费用及税费", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
                    NumberText(
                        formatAmount(incomeRaw, hidden, "CNY", signed = true),
                        NumericTextStyles.Section,
                        if (hidden) colors.onSurface else pnlColor(incomeRaw).takeOrElse { colors.onSurface }
                    )
                    Text("已计入总盈亏", style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
                }
            }
        }

        // 2. Dual Quick Action Row (Owner only)
        if (owner) {
            item {
                if (accounts.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (active.isNotEmpty()) {
                            if (editor == false) {
                                BentoOutlinedButton(
                                    onClick = { editor = null },
                                    enabled = ready,
                                    modifier = Modifier.weight(1f),
                                    minHeight = 44.dp
                                ) { Text("收起资金表单", style = NumericTextStyles.Label) }
                            } else {
                                PrimaryButton(
                                    onClick = { editor = false },
                                    enabled = ready,
                                    modifier = Modifier.weight(1f)
                                ) { Text("+ 记资金流水", style = NumericTextStyles.Label) }
                            }
                        }
                        BentoOutlinedButton(
                            onClick = { editor = if (editor == true) null else true },
                            enabled = ready,
                            accentBorder = true,
                            modifier = Modifier.weight(1f),
                            minHeight = 44.dp
                        ) {
                            Text(
                                if (editor == true) "收起对账表单" else "✓ 新建对账",
                                style = NumericTextStyles.Label
                            )
                        }
                    }
                    if (active.isEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Meta("全部账户已归档，当前仅支持新建日末对账；恢复账户后可继续记资金流水。")
                    }
                } else {
                    BentoCard { Meta("请先在设置中添加投资账户。") }
                }
            }
        }
        // Inline Editor Bento Card
        if (owner) editor?.let { checking ->
            val ledgerId = context.ledgerId
            val candidateAccounts = if (checking) accounts else active
            if (ledgerId != null && candidateAccounts.isNotEmpty()) {
                item(key = "funds-editor-$checking") {
                    val options = if (checking) checkNames else movementNames
                    val draft = flowStore.fundsDraft(
                        ledgerId = ledgerId,
                        checking = checking,
                        defaultKind = options.keys.first(),
                        defaultAccountId = candidateAccounts.first().id,
                        defaultDate = repository.today
                    )
                    BentoCard(Modifier.animateItem()) {
                        key(ledgerId, checking, draft.requestId) {
                            EntryEditor(
                                accounts = if (checking) accounts else active,
                                products = products,
                                checking = checking,
                                draft = draft,
                                hidden = hidden,
                                ready = ready,
                                formError = formError,
                                close = {
                                    formError = null
                                    flowStore.clearFundsDraft(ledgerId, checking)
                                    editor = null
                                }
                            ) { key, body ->
                                formError = null
                                operation.run(
                                    { api.addEntry(ledgerId, checking, key, body) },
                                    {
                                        formError = null
                                        flowStore.clearFundsDraft(ledgerId, checking)
                                        editor = null
                                        changed()
                                        notify("已保存")
                                    },
                                    { onError(it) { msg -> formError = msg } }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Account Multi-Currency Cash Bento Cards
        item {
            Text(
                "账户多币种现金",
                style = NumericTextStyles.Label,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        }
        if (groupedBalances.isEmpty()) {
            item {
                BentoCard {
                    Meta("尚未启用现金。录入期初或第一笔资金流水，从当日开始联动买卖和分红。")
                }
            }
        } else {
            groupedBalances.forEach { (accountId, rows) ->
                item(key = "cash-account-$accountId") {
                    val startDay = rows.minOfOrNull { it.start }
                    val cnySum = if (rows.all { it.amountCny != null }) {
                        rows.fold(BigDecimal.ZERO) { sum, row -> sum + requireNotNull(row.amountCny).toBigDecimal() }.toPlainString()
                    } else null
                    BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(label(accountId), style = NumericTextStyles.Amount, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                startDay?.let { Meta("启用日 $it") }
                            }
                            NumberText(
                                text = if (cnySum != null) "折合 ${formatAmount(cnySum, hidden, "CNY")}" else "待折算",
                                style = NumericTextStyles.Amount,
                                color = colors.onSurface
                            )
                        }
                        BentoDivider()
                        rows.forEach { row ->
                            val ccy = row.currency
                            val fxMeta = if (ccy == "CNY") "原币人民币" else {
                                val fx = row.fx
                                if (fx.value == null) "等待汇率"
                                else {
                                    val rateText = formatAmount(fx.value, hidden, digits = 4)
                                    val dayText = fx.business_date.orEmpty().takeLast(5)
                                    if (fx.status == "stale_fallback") {
                                        if (dayText.isNotEmpty()) "沿用 $dayText · $rateText" else "沿用 · $rateText"
                                    } else {
                                        "汇率 $rateText"
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(currencyDisplayName(ccy), style = NumericTextStyles.Meta, color = colors.onSurface, modifier = Modifier.weight(1f))
                                Text(fxMeta, style = NumericTextStyles.Meta, color = colors.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                                NumberText(
                                    formatAmount(row.amount, hidden, ccy),
                                    NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                                    colors.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        }
        if (error != null) item { StatusBanner(error.orEmpty(), warn = true) }
        // 4. Reconciliation Checks & Cash Entries
        if (transferProduct == null) {
            item {
                Column(Modifier.padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SectionTitle("最近对账核验")
                    Meta("结果保留核对当时的日末数值。更正流水后，请重新对账。")
                }
            }
            if (data.checks.isEmpty()) item { BentoCard { Meta("暂无记录") } }
            items(data.checks.size, key = { "check-${data.checks[it].id}" }) { index ->
                val row = data.checks[index]
                val product = products.find { it.id == row.productId }
                val metric = row.metric
                val currency = row.currency
                BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                    val diffRaw = row.difference
                    val matched = !hidden && diffRaw.toBigDecimalOrNull()?.signum() == 0
                    val qtyUnit = if (product?.kind?.name?.endsWith("_stock") == true) " 股" else " 份"
                    fun formatCheckVal(raw: String, signed: Boolean = false): String = when {
                        hidden -> "****"
                        metric == "quantity" -> formatQuantity(raw, false) + qtyUnit
                        else -> formatCheckAmount(raw, currency, hidden, signed)
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${label(row.accountId)} · ${checkNames[metric].orEmpty()}",
                                style = NumericTextStyles.Amount,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Meta(listOfNotNull(row.date, product?.code).joinToString(" · "))
                        }
                        Badge(
                            text = if (hidden) "已隐藏" else if (matched) "已平账" else "有差额",
                            ink = if (matched) extended.success else extended.warn,
                            background = if (matched) extended.successBg else extended.warnBg
                        )
                    }
                    Meta("核对时 · ${originalCheckLabel(row)}")
                    val currentId = row.accountId
                    val currentLedger = accounts.find { it.id == currentId }?.ledger_id ?: context.ledgerId
                    Meta("当前 · 账本 #$currentLedger · ${label(currentId)} · 账户 #$currentId")
                    BentoDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("对账单值", style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
                            NumberText(formatCheckVal(row.actual), NumericTextStyles.Amount, colors.onSurface)
                        }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("系统账面", style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
                            NumberText(formatCheckVal(row.expected), NumericTextStyles.Amount, colors.onSurface)
                        }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("差额", style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
                            NumberText(
                                formatCheckVal(diffRaw, signed = true),
                                NumericTextStyles.Amount,
                                if (matched) extended.success else extended.warn
                            )
                        }
                    }
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    if (!hidden) {
                        LedgerTextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起精确值" else "查看精确值")
                        }
                        if (expanded) {
                            val unit = if (metric == "quantity") qtyUnit else " $currency"
                            Meta("对账单值 ${row.actual}$unit")
                            Meta("系统账面 ${row.expected}$unit")
                            Meta("差额 ${row.difference}$unit")
                        }
                    }
                    row.sources.forEach { (label, quote) ->
                        val src = quote.source?.ifBlank { "—" } ?: "待估值"
                        val value = formatAmount(quote.value, hidden, digits = 6)
                        val prefix = if (quote.status == "stale_fallback") "沿用 " else ""
                        Meta("$prefix$label · $src · $value")
                        val day = quote.business_date ?: "—"
                        val fetched = quote.fetched_at?.let(::formatLocalTime) ?: "—"
                        Meta("所属日期 $day · 获取 $fetched")
                        if (!hidden && expanded && quote.value != null) Meta("原值 ${quote.value}")
                    }
                    if (!hidden && row.note.isNotBlank()) Meta("备注：${row.note}")
                }
            }
        }
        val entries = if (transferProduct == null) data.entries else data.entries.filter {
            it.kind == "stock_transfer" && it.productId == transferProduct
        }
        item { SectionTitle("资金与转仓记录") }
        if (entries.isEmpty()) item { BentoCard { Meta("暂无记录") } }
        items(entries.size, key = { "entry-${entries[it].origin}-${entries[it].id}" }) { index ->
            val row = entries[index]
            val kind = row.kind
            val currency = row.currency
            val product = products.find { it.id == row.productId }
            val target = row.targetId
            BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                val title = movementNames[kind] ?: linkedNames[kind].orEmpty()
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            label(row.accountId) + if (target != null) " → " + label(target) else "",
                            style = NumericTextStyles.Amount,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Meta(listOfNotNull(title, row.date, product?.code).joinToString(" · "))
                    }
                    NumberText(
                        text = if (kind == "stock_transfer") if (hidden) "****" else "${row.quantity} 股"
                        else formatAmount(row.amount, hidden, currency),
                        style = NumericTextStyles.Amount,
                        color = colors.onSurface
                    )
                }
                if (kind == "exchange") {
                    val targetCcy = row.targetCurrency.orEmpty()
                    val paidDec = row.amount?.let(::exactDecimal)
                    val gotDec = row.received?.let(::exactDecimal)
                    val rateDisplay = if (hidden) "****"
                    else if (paidDec != null && gotDec != null && paidDec.signum() > 0 && gotDec.signum() > 0) {
                        if (currency == "CNY") "1 $targetCcy ≈ ${paidDec.divide(gotDec, 4, java.math.RoundingMode.HALF_UP).toPlainString()} CNY"
                        else "1 $currency ≈ ${gotDec.divide(paidDec, 4, java.math.RoundingMode.HALF_UP).toPlainString()} $targetCcy"
                    } else formatAmount(row.rate, false, digits = 6)
                    Meta("到账 ${formatAmount(row.received, hidden, targetCcy)} · $rateDisplay")
                }
                if (owner && row.origin == "manual") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Text(
                            "撤销",
                            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.tapTarget(enabled = ready) { cancel = row }
                        )
                    }
                }
                if (!hidden && row.note.isNotBlank()) Meta("备注：${row.note}")
            }
        }
    }

    cancel?.let { row ->
        val ledgerId = requireNotNull(context.ledgerId)
        val entry = row.id
        val version = row.recordedAt
        val stock = row.kind == "stock_transfer"
        var preview by remember(row) { mutableStateOf<RemovalPreview?>(null) }
        var previewError by remember(row) { mutableStateOf<String?>(null) }
        LaunchedEffect(row) {
            if (!stock) try {
                preview = ledgerIo { api.removalPreview(ledgerId, entry, version) }.also {
                    require(it.token.isNotBlank() && it.changes.isNotEmpty()) { "缺少撤销影响" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e) { previewError = it }
            }
        }
        AlertDialog(
            modifier = bentoDialogRim(),
            containerColor = bentoDialogSurface(),
            onDismissRequest = { cancel = null },
            title = { Text("撤销资金或转仓流水？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${row.date} · ${movementNames[row.kind]} · ${label(row.accountId)}")
                    when {
                        stock -> Text("撤销后将重新计算转出和转入账户的持仓与成本。")
                        previewError != null -> Text("未能核对撤销影响，取消后请刷新重试。\n${previewError.orEmpty()}")
                        preview == null -> Text("正在核对撤销影响…")
                        else -> preview?.changes?.forEach { impact ->
                            BentoDivider()
                            Text("${label(impact.accountId)} · ${impact.currency}")
                            Meta("启用日 ${impact.oldStart ?: "未启用"} → ${impact.newStart ?: "未启用"}")
                            Meta(if (hidden) "余额 ****" else "余额 ${impact.before} → ${if (impact.newStart == null) "未启用" else impact.after}")
                            if (impact.excludedTrades > 0) Meta("${impact.excludedTrades} 笔交易将退出现金结算，原交易仍保留。")
                        }
                    }
                }
            },
            confirmButton = {
                LedgerTextButton(enabled = ready && (stock || preview != null), onClick = {
                    val token = if (stock) null else requireNotNull(preview).token
                    cancel = null
                    operation.run(
                        { api.removeEntry(ledgerId, entry, version, token) },
                        { changed(); notify("已撤销") },
                        { ex -> onError(ex, notify) }
                    )
                }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LedgerTextButton(onClick = { cancel = null }) { Text("取消") } }
        )
    }
}

internal fun formatCheckAmount(raw: String, currency: String, hidden: Boolean, signed: Boolean): String {
    if (hidden) return "****"
    val amount = raw.toBigDecimal()
    val digits = if (signed && amount.signum() != 0) maxOf(2, amount.scale() - amount.precision() + 1) else 2
    return formatAmount(raw, false, currency, signed, digits)
}

private fun currencyDisplayName(code: String): String = when (code) {
    "USD" -> "美元 USD"
    "HKD" -> "港元 HKD"
    "CNY" -> "人民币 CNY"
    else -> code
}

internal fun resolveFundsDraftAccount(accountId: Int, accounts: List<Account>): Account? =
    accounts.firstOrNull { it.id == accountId }

@Composable
private fun EntryEditor(
    accounts: List<Account>, products: List<Product>, checking: Boolean, draft: FundsDraft,
    hidden: Boolean, ready: Boolean, formError: String? = null, close: () -> Unit, submit: (String, JSONObject) -> Unit
) {
    val options = if (checking) checkNames else movementNames
    val request = draft.requestId
    val kind = draft.kind.takeIf { it in options } ?: options.keys.first()
    val account = resolveFundsDraftAccount(draft.accountId, accounts)
    val labels = remember(accounts) { accountLabels(accounts) }
    val currencies = listOf("CNY", "USD", "HKD")
    val currency = draft.currency.takeIf { it in currencies } ?: "CNY"
    val other = draft.otherCurrency.takeIf { it in currencies && it != currency } ?: currencies.first { it != currency }
    val targets = if (account == null) accounts else accounts.filterNot { it == account }
    val target = targets.firstOrNull { it.id == draft.targetAccountId }
    val custody = kind == "stock_transfer"
    val paired = custody || kind == "transfer"
    val needsProduct = custody || checking && kind !in listOf("cash", "net_assets_cny")
    val product = products.firstOrNull { it.id == draft.productId && (!custody || it.kind.name.endsWith("_stock")) }
    val cleanAmount = normalizeDecimalText(draft.amount)
    val cleanReceived = normalizeDecimalText(draft.received)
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
    DropdownField(if (checking) "核对项目" else "变动类型", options.keys.toList(), kind, { options[it].orEmpty() }, {
        draft.kind = it
        draft.amount = ""
        draft.received = ""
        draft.productId = null
    })
    if (paired && accounts.size < 2) {
        StatusBanner("至少需要两个未归档的投资账户，才能执行${options[kind].orEmpty()}。", warn = true)
    } else {
        InputField("业务日期", draft.date, { draft.date = it })
        DropdownField(if (paired) "转出账户" else "投资账户", accounts, account, { labels.getValue(it.id) }, {
            draft.accountId = it.id
            if (draft.targetAccountId == it.id) draft.targetAccountId = null
        })
        if (paired) DropdownField("转入账户", targets, target, { labels.getValue(it.id) }, { draft.targetAccountId = it.id })
        if (needsProduct) DropdownField(
            "标的",
            products.filter { !custody || it.kind.name.endsWith("_stock") },
            product,
            { it.code + " · " + it.name },
            { draft.productId = it.id }
        ) else if (kind != "net_assets_cny") {
            DropdownField(if (kind == "exchange") "付出币种" else "币种", currencies, currency, { it }, {
                draft.currency = it
                if (draft.otherCurrency == it) draft.otherCurrency = currencies.first { c -> c != it }
            })
        }
        val ccyLabel = product?.currency ?: if (kind == "net_assets_cny") "CNY" else currency
        val allowNegative = checking && kind in listOf("cash", "net_assets_cny")
        InputField(
            (if (checking) "对账单数值" else if (custody) "转仓股数" else if (kind == "exchange") "实际付出" else "金额") +
                if (custody || kind == "quantity") "" else " ($ccyLabel)",
            draft.amount, { draft.amount = it },
            if (allowNegative) KeyboardType.Text else KeyboardType.Decimal,
            hidden
        )
        if (kind == "exchange") {
            DropdownField("到账币种", currencies.filterNot { it == currency }, other, { it }, { draft.otherCurrency = it })
            InputField("实际到账 ($other)", draft.received, { draft.received = it }, KeyboardType.Decimal, hidden)
            if (exchangeRateText != null && !hidden) Meta("折算汇率参考：$exchangeRateText")
        }
        InputField("备注（选填）", draft.note, { draft.note = it }, obscure = hidden)
        Meta(
            if (checking) "差额为对账单减系统日末值，不会调整持仓。"
            else if (custody) "转仓保留原批次和成本，不产生卖出收益。"
            else "费用和税费只记未计入交易的部分。"
        )
        if (account == null) {
            StatusBanner("原所选账户已归档或不可用，请重新选择账户后再提交，或取消当前草稿。", warn = true)
        }
        if (invalidAmount || invalidReceived) Meta("请检查数字格式，千分位须每组三位，小数点请用 .", MaterialTheme.colorScheme.error)
        formError?.let { StatusBanner(it, warn = true) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BentoOutlinedButton(onClick = close, enabled = ready, minHeight = 44.dp) {
                Text("取消", style = NumericTextStyles.Label)
            }
            PrimaryButton(
                modifier = Modifier.weight(1f),
                enabled = ready && account != null && !invalidAmount && !invalidReceived && (!paired || target != null) && (!needsProduct || product != null) && cleanAmount.isNotBlank() && (kind != "exchange" || cleanReceived.isNotBlank()),
                onClick = {
                    val selectedAccount = account ?: return@PrimaryButton
                    val body = JSONObject().put("date", draft.date.trim()).put("account_id", selectedAccount.id).put("note", draft.note.trim())
                        .put("currency", product?.currency ?: if (kind == "net_assets_cny") "CNY" else currency)
                        .put(if (checking) "metric" else "kind", kind)
                        .put(if (checking) "actual" else if (custody) "quantity" else "amount", cleanAmount)
                    if (paired) body.put("target_id", target?.id)
                    if (needsProduct) body.put("product_id", product?.id)
                    if (kind == "exchange") body.put("target_currency", other).put("received", cleanReceived)
                    submit(request, body)
                }
            ) { Text(if (checking) "计算差额并保存" else "保存流水") }
        }
    }
}
