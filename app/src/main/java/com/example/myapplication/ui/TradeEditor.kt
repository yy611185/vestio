@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.NumericTextStyles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.MathContext

private enum class Field(val label: String) {
    Shares("份额"), Price("单价（原币）"), Cost("期初总成本（原币）"),
    Fee("费用（原币）"), Dividend("分红金额（原币）"), Tax("税费（原币）"),
    Ratio("拆股比例（每 1 股拆成 N 股）"), Balance("平台余额（CNY）"), Income("收益（CNY）")
}

@Composable
internal fun TradeEditor(
    repository: LedgerRepository, context: LedgerContext, request: Editor, accounts: List<Account>,
    products: List<Product>, portfolio: Portfolio, hidden: Boolean, operation: LedgerOperation,
    onError: (Exception, (String) -> Unit) -> Unit, onSaved: (String) -> Unit
) {
    val original = request.trade?.input
    val requestId = request.requestId
    var confirmDelete by rememberSaveable(requestId) { mutableStateOf(false) }
    var kind by rememberSaveable(requestId) { mutableStateOf(original?.kind ?: request.kind) }
    val initialAccount = original?.account_id ?: request.accountId
    val initialProduct = original?.product_id ?: request.productId ?: products.singleOrNull()?.id
    fun onlyHoldingAccount(pid: Int?): Int? {
        if (pid == null) return null
        val activeIds = accounts.map { it.id }.toSet()
        val slices = portfolio.positions.firstOrNull { it.product_id == pid }?.accounts
            ?.filter { it.account_id in activeIds }.orEmpty()
        return slices.singleOrNull()?.account_id
    }
    var productId by rememberSaveable(requestId) { mutableStateOf(initialProduct) }
    var accountId by rememberSaveable(requestId) {
        mutableStateOf(initialAccount ?: onlyHoldingAccount(initialProduct) ?: accounts.singleOrNull()?.id ?: accounts.firstOrNull()?.id)
    }
    val selectedAccount = accounts.firstOrNull { it.id == accountId }
    var date by rememberSaveable(requestId) { mutableStateOf(original?.date ?: repository.today) }
    var note by rememberSaveable(requestId) { mutableStateOf(original?.note.orEmpty()) }
    var cumulative by rememberSaveable(requestId) { mutableStateOf(original?.income_mode != "incremental") }
    var openingTotal by rememberSaveable(requestId) { mutableStateOf(original?.price == null) }
    var error by rememberSaveable(requestId) { mutableStateOf<String?>(null) }
    val fields = rememberSaveable(
        requestId,
        saver = listSaver(
            save = { map -> map.entries.flatMap { (k, v) -> listOf(k.name, v) } },
            restore = { flat ->
                mutableStateMapOf<Field, String>().apply {
                    for (i in 0 until flat.size step 2) {
                        put(Field.valueOf(flat[i]), flat[i + 1])
                    }
                }
            }
        )
    ) {
        mutableStateMapOf<Field, String>().apply {
            if (original != null) {
                put(Field.Shares, original.quantity.orEmpty())
                put(Field.Price, original.price.orEmpty())
                put(Field.Cost, original.amount.orEmpty())
                put(Field.Dividend, original.amount.orEmpty())
                put(Field.Fee, original.fee)
                put(Field.Tax, original.fee)
                put(Field.Ratio, original.ratio.orEmpty())
                put(Field.Balance, original.balance.orEmpty())
                put(Field.Income, original.income.orEmpty())
            }
        }
    }
    val pickedProduct = products.firstOrNull { it.id == productId }
    val allowedKinds = remember(pickedProduct, products) {
        if (pickedProduct != null) TradeKind.entries.filter { pickedProduct.supports(it) }
        else TradeKind.entries.filter { k -> products.any { it.supports(k) } }.ifEmpty { TradeKind.entries }
    }
    val effectiveKind = if (kind in allowedKinds) kind else allowedKinds.first()
    val candidates = products.filter { it.supports(effectiveKind) }
    val product = candidates.firstOrNull { it.id == productId } ?: candidates.firstOrNull()
    val visible = when (effectiveKind) {
        TradeKind.buy, TradeKind.sell -> listOf(Field.Shares, Field.Price, Field.Fee)
        TradeKind.dividend -> listOf(Field.Dividend, Field.Tax)
        TradeKind.reinvest -> listOf(Field.Dividend, Field.Tax, Field.Shares)
        TradeKind.split -> listOf(Field.Ratio)
        TradeKind.opening -> listOf(Field.Shares, if (openingTotal) Field.Cost else Field.Price, Field.Fee)
        TradeKind.money_update -> listOf(Field.Balance, Field.Income)
    }
    fun field(id: Field) = fields[id]?.let(::normalizeDecimalText)?.takeIf { it.isNotEmpty() && id in visible }
    val input = TradeInput(
        accountId ?: 0, product?.id ?: 0, date.trim(), effectiveKind, field(Field.Shares), field(Field.Price),
        field(Field.Cost) ?: field(Field.Dividend), field(Field.Fee) ?: field(Field.Tax) ?: "0", field(Field.Ratio),
        field(Field.Balance), field(Field.Income),
        if (effectiveKind == TradeKind.money_update) if (cumulative) "cumulative" else "incremental" else null, note.trim()
    )
    val current = portfolio.positions.firstOrNull { it.product_id == product?.id }
        ?.accounts?.firstOrNull { it.account_id == accountId }
    val currency = product?.currency
    var fx by remember(repository, currency, input.date) { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, currency, input.date) {
        if (currency != null && validBusinessDate(input.date) && input.date <= repository.today) {
            fx = withContext(Dispatchers.IO) {
                runCatching { repository.previewFx(currency, input.date) }.getOrNull()
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(pageScrollState())
            .imePadding()
            .padding(LocalPagePadding.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (request.trade != null) StatusBanner(
            "保存后将从受影响的最早业务日起重算账户与标的的成本批次、盈亏和每日快照。", warn = true
        )
        LedgerCard {
            if (allowedKinds.size > 1) {
                Chips(allowedKinds, effectiveKind, { it.label }, {
                    kind = it
                    error = null
                })
            }
            DropdownField("投资账户", accounts, selectedAccount,
                { "${it.platform} · ${it.name}" }, { accountId = it.id })
            DropdownField("标的", products, product, { "${it.code} · ${it.name}" }, {
                productId = it.id
                if (!it.supports(kind)) {
                    kind = TradeKind.entries.first { k -> it.supports(k) }
                }
                if (original == null) onlyHoldingAccount(it.id)?.let { matched ->
                    if (accountId == null || effectiveKind in listOf(TradeKind.sell, TradeKind.dividend, TradeKind.reinvest, TradeKind.split, TradeKind.money_update)) {
                        accountId = matched
                    }
                }
            })
            InputField("业务日期（YYYY-MM-DD）", date, { date = it })
            Column(Modifier.fillMaxWidth().animateContentSize(VestioMotion.reveal()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (effectiveKind == TradeKind.sell && original == null && current != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Meta("当前可用 ${formatQuantity(current.metrics.quantity, hidden)} 份")
                        LedgerTextButton(onClick = { fields[Field.Shares] = current.metrics.quantity }) { Text("全部卖出") }
                    }
                }
                if (effectiveKind == TradeKind.money_update && original == null && current != null) {
                    Meta("当前账面余额 ${formatAmount(current.metrics.market_value, hidden, product?.currency ?: "CNY")} · 累计收益 ${formatAmount(current.money_income, hidden, product?.currency ?: "CNY")}")
                }
                if (effectiveKind == TradeKind.money_update) Chips(listOf(true, false), cumulative,
                    { if (it) "累计收益" else "新增收益" }, { cumulative = it })
                if (effectiveKind == TradeKind.opening) Chips(listOf(true, false), openingTotal,
                    { if (it) "期初总成本" else "期初均价" }, { openingTotal = it })
                visible.forEach { field -> key(field) {
                    InputField(field.label, fields[field].orEmpty(), { fields[field] = it },
                        keyboard = if (field == Field.Income) KeyboardType.Text else KeyboardType.Decimal,
                        obscure = hidden)
                } }
            }
            InputField("备注（选填）", note, { note = it }, obscure = hidden)
        }
        LedgerCard(Modifier.animateContentSize(VestioMotion.reveal())) {
            TradePreview(input, product, current.takeIf { original == null && input.date == repository.today }, fx, hidden)
        }
        FormFeedback(error, operation.busy)
        if (initialAccount != null && selectedAccount == null) Meta("原账户已归档或不可用。请恢复原账户或明确选择其他账户。")
        else if (accounts.isEmpty() || candidates.isEmpty()) Meta("请先在新增或设置中添加投资账户并登记标的。")
        PrimaryButton(modifier = Modifier.fillMaxWidth(),
            enabled = !operation.busy && selectedAccount != null && candidates.isNotEmpty(),
            onClick = {
                error = input.validationError(repository.today)
                if (error == null) operation.run(
                    { repository.save(context, input, request.trade?.id, request.trade?.recorded_at, requestId) },
                    { onSaved(if (request.trade == null) "已保存交易" else "已保存更正并重算") },
                    { onError(it) { message -> error = message } })
            }) { Text(if (request.trade == null) "保存交易" else "保存更正") }
        if (request.trade != null) LedgerTextButton(enabled = !operation.busy, onClick = { confirmDelete = true }) {
            Text("删除交易", color = MaterialTheme.colorScheme.error)
        }
    }
    val trade = request.trade
    if (confirmDelete && trade != null) {
        AlertDialog(modifier = dialogRim(), containerColor = glassOverlay(),
            onDismissRequest = { if (!operation.busy) confirmDelete = false },
            title = { Text("删除这笔交易？") },
            text = { Text("将删除 ${trade.input.date} 的${trade.input.kind.label}记录，并从该业务日起重算持仓、盈亏和快照。此操作不可撤销。") },
            confirmButton = {
                LedgerTextButton(enabled = !operation.busy, onClick = {
                    operation.run({ repository.deleteTrade(context, trade.id, trade.recorded_at) },
                        { onSaved("已删除交易并重算") },
                        { confirmDelete = false; onError(it) { message -> error = message } })
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                LedgerTextButton(enabled = !operation.busy, onClick = { confirmDelete = false }) { Text("取消") }
            })
    }
}

@Composable
private fun TradePreview(input: TradeInput, product: Product?, current: AccountPosition?, fx: String?, hidden: Boolean) {
    val amount = input.amount?.let(::exactDecimal)
    val shares = input.quantity?.let(::exactDecimal)
    val price = input.price?.let(::exactDecimal)
    val fee = exactDecimal(input.fee)
    val transactionValue = if (fee == null) null else when (input.kind) {
        TradeKind.buy, TradeKind.opening -> (amount ?: shares?.let { price?.multiply(it) })?.plus(fee)
        TradeKind.sell -> shares?.let { price?.multiply(it) }?.minus(fee)
        TradeKind.dividend, TradeKind.reinvest -> amount?.minus(fee)
        TradeKind.money_update -> input.balance?.let(::exactDecimal)
        TradeKind.split -> null
    }
    val rule = when (input.kind) {
        TradeKind.buy -> "原币成本计入费用，人民币按业务日汇率折算。"
        TradeKind.sell -> if (product?.kind == AssetKind.us_stock || product?.kind == AssetKind.hk_stock) "净收入扣除费用，股票按 FIFO 消耗最早批次。"
            else "净收入扣除费用，卖出成本按加权平均成本核算。"
        TradeKind.dividend -> "净分红为原币分红扣除税费，按到账日汇率折算。"
        TradeKind.reinvest -> "净分红同时计入分红和再投资成本。"
        TradeKind.split -> "拆股调整份额与单位成本，总成本保持不变。"
        TradeKind.opening -> "期初份额和成本作为后续成本计算的起点。"
        TradeKind.money_update -> "使用平台手填余额；公开七日年化和万份收益供参考。"
    }
    Meta(rule)
    if (transactionValue != null && product != null) {
        ValueRow(if (input.kind == TradeKind.money_update) "更新后余额" else "原币预览",
            formatAmount(transactionValue.toPlainString(), hidden, product.currency))
        if (product.currency != "CNY") {
            ValueRow("业务日参考汇率", formatAmount(fx, false, digits = 4))
            ValueRow("人民币预览", formatAmount(fx?.toBigDecimal()?.multiply(transactionValue)?.toPlainString(), hidden, "CNY"))
        }
    }
    val ratio = input.ratio?.let(::exactDecimal)?.takeIf { it.signum() > 0 }
    if (input.kind == TradeKind.split && ratio != null && current != null) {
        val sharesAfter = ratio * current.metrics.quantity.toBigDecimal()
        val priceAfter = current.average_cost?.toBigDecimal()?.divide(ratio, MathContext.DECIMAL128)
        ValueRow("拆股后份额", formatQuantity(sharesAfter.stripTrailingZeros().toPlainString(), hidden))
        ValueRow("拆股后单位成本", priceAfter?.let { formatAmount(it.toPlainString(), hidden, product?.currency.orEmpty()) } ?: "—")
    }
}

@Composable
internal fun ledgerFieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    focusedBorderColor = MaterialTheme.colorScheme.onPrimaryContainer,
    focusedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
)

@Composable
internal fun InputField(
    label: String, value: String, onValue: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text, obscure: Boolean = false
) {
    OutlinedTextField(value, onValue, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, textStyle = NumericTextStyles.Body,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (obscure) PrivacyTransformation else VisualTransformation.None,
        colors = ledgerFieldColors(), shape = MaterialTheme.shapes.small)
}

private val PrivacyTransformation = VisualTransformation { text ->
    if (text.isEmpty()) TransformedText(text, OffsetMapping.Identity) else {
        val offsets = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = (offset.toLong() * 4 / text.length).toInt()
            override fun transformedToOriginal(offset: Int): Int = (offset.toLong() * text.length / 4).toInt()
        }
        TransformedText(AnnotatedString("****"), offsets)
    }
}

@Composable
internal fun <T> DropdownField(label: String, options: List<T>, selected: T?, text: (T) -> String, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it && options.isNotEmpty() }) {
        OutlinedTextField(
            value = selected?.let(text).orEmpty(), onValueChange = {}, readOnly = true, singleLine = true,
            label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            colors = ledgerFieldColors(), shape = MaterialTheme.shapes.small
        )
        ExposedDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(text(option)) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}
