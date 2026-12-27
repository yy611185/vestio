@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.LocalLedgerColors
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

internal fun resolveTradeProduct(candidates: List<Product>, selectedId: Int?): Product? =
    if (selectedId == null) candidates.firstOrNull() else candidates.firstOrNull { it.id == selectedId }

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
    val initialAccount = request.resolveAccount(accounts)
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
    val product = resolveTradeProduct(candidates, productId)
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

    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var pickingDate by rememberSaveable(requestId) { mutableStateOf(false) }
    if (pickingDate) {
        BusinessDatePicker(date, repository.today, onDismiss = { pickingDate = false }) {
            date = it
            error = null
            pickingDate = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(pageScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (request.trade != null) {
                StatusBanner(
                    "保存后将从受影响的最早业务日起重算账户与标的的成本批次、盈亏和每日快照。",
                    warn = true
                )
            }

            if (allowedKinds.size > 1) {
                BentoSegmentedBar(
                    options = allowedKinds,
                    selected = effectiveKind,
                    label = { it.label },
                    onSelect = {
                        focus.clearFocus()
                        kind = it
                        error = null
                    },
                    scrollable = allowedKinds.size > 4,
                    highContrast = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            BentoCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("标的与账户")
                    product?.let { Meta("${it.kind.label} · ${it.currency}") }
                }
                DropdownField("标的", products, product, { "${it.code} · ${it.name}" }, {
                    error = null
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
                val labels = remember(accounts) { accountLabels(accounts) }
                DropdownField("投资账户", accounts, selectedAccount, { labels.getValue(it.id) }, {
                    accountId = it.id
                    error = null
                })
                InputField("业务日期", date, { date = it; error = null }, imeAction = ImeAction.Next,
                    trailingIcon = {
                        TextButton(onClick = { focus.clearFocus(); pickingDate = true }) {
                            Text("选日期", style = NumericTextStyles.Label)
                        }
                    }
                )
                if (productId != null && product == null) {
                    Meta("所选标的不可用，请刷新或明确选择其他标的。", colors.error)
                } else if (initialAccount != null && selectedAccount == null) {
                    Meta("原账户已归档或不可用。请恢复原账户或明确选择其他账户。", colors.error)
                } else if (accounts.isEmpty() || candidates.isEmpty()) {
                    Meta("请先在新增或设置中添加投资账户并登记标的。")
                }
            }

            BentoCard(
                modifier = Modifier.animateContentSize(VestioMotion.reveal()),
                padding = PaddingValues(16.dp),
                spacing = 10.dp
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("${effectiveKind.label}明细")
                    if (Field.Fee in visible || Field.Tax in visible) Meta("费用选填，默认为 0")
                }
                if (effectiveKind == TradeKind.sell && original == null && current != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Meta("当前可用 ${formatQuantity(current.metrics.quantity, hidden)} 份")
                        Text(
                            "全部卖出",
                            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.SemiBold),
                            color = LocalLedgerColors.current.info,
                            modifier = Modifier.tapTarget { fields[Field.Shares] = current.metrics.quantity; error = null }
                        )
                    }
                }
                if (effectiveKind == TradeKind.money_update && original == null && current != null) {
                    Meta("当前账面余额 ${formatAmount(current.metrics.market_value, hidden, product?.currency ?: "CNY")} · 累计收益 ${formatAmount(current.money_income, hidden, product?.currency ?: "CNY")}")
                }
                if (effectiveKind == TradeKind.money_update) {
                    BentoSegmentedBar(
                        options = listOf(true, false),
                        selected = cumulative,
                        label = { if (it) "累计收益" else "新增收益" },
                        onSelect = { cumulative = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (effectiveKind == TradeKind.opening) {
                    BentoSegmentedBar(
                        options = listOf(true, false),
                        selected = openingTotal,
                        label = { if (it) "期初总成本" else "期初均价" },
                        onSelect = { openingTotal = it },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                @Composable
                fun amountField(id: Field) {
                    val unit = currency ?: "原币"
                    val label = when (id) {
                        Field.Price -> if (effectiveKind == TradeKind.opening) "持仓均价" else "成交单价"
                        Field.Shares -> if (product?.kind in listOf(AssetKind.us_stock, AssetKind.hk_stock)) "数量（股）" else id.label
                        else -> id.label.replace("原币", unit)
                    }
                    InputField(
                        if (id == Field.Price) "$label（$unit）" else label,
                        fields[id].orEmpty(),
                        { fields[id] = it; error = null },
                        keyboard = if (id == Field.Income) KeyboardType.Text else KeyboardType.Decimal,
                        obscure = hidden,
                        imeAction = ImeAction.Next
                    )
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val paired = Field.Price in visible && Field.Fee in visible && maxWidth >= 288.dp * LocalDensity.current.fontScale
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        visible.forEach { id ->
                            key(id) {
                                if (paired && id == Field.Price) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Box(Modifier.weight(1f)) { amountField(Field.Price) }
                                        Box(Modifier.weight(1f)) { amountField(Field.Fee) }
                                    }
                                } else if (!paired || id != Field.Fee) amountField(id)
                            }
                        }
                    }
                }
                InputField("备注（选填）", note, { note = it; error = null }, obscure = hidden, imeAction = ImeAction.Done)
            }

            TradePreviewBentoCard(
                input = input,
                product = product,
                current = current.takeIf { original == null && input.date == repository.today },
                fx = fx,
                hidden = hidden
            )

            if (request.trade != null) {
                BentoOutlinedButton(
                    onClick = { confirmDelete = true },
                    enabled = !operation.busy,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 44.dp
                ) {
                    Text("删除这笔交易", color = MaterialTheme.colorScheme.error, style = NumericTextStyles.Label)
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // 5. Sticky Bottom Submit Bar
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .navigationBarsPadding()
                .imePadding()
        ) {
            HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (error != null) {
                    StatusBanner(error.orEmpty(), warn = true, onDismiss = { error = null })
                    Spacer(Modifier.height(8.dp))
                }
                PrimaryButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !operation.busy && selectedAccount != null && product != null,
                    onClick = {
                        focus.clearFocus()
                        error = input.validationError(repository.today)
                        if (error == null) operation.run(
                            { repository.save(context, input, request.trade?.id, request.trade?.recorded_at, requestId) },
                            { onSaved(if (request.trade == null) "已保存交易" else "已保存更正并重算") },
                            { onError(it) { message -> error = message } }
                        )
                    }
                ) {
                    Text(
                        if (operation.busy) "处理中…" else if (request.trade == null) "保存${effectiveKind.label}记录" else "保存更正",
                        style = NumericTextStyles.Amount
                    )
                }
            }
        }
    }

    val trade = request.trade
    if (confirmDelete && trade != null) {
        AlertDialog(
            modifier = bentoDialogRim(),
            containerColor = bentoDialogSurface(),
            onDismissRequest = { if (!operation.busy) confirmDelete = false },
            title = { Text("删除这笔交易？") },
            text = { Text("将删除 ${trade.input.date} 的${trade.input.kind.label}记录，并从该业务日起重算持仓、盈亏和快照。此操作不可撤销。") },
            confirmButton = {
                LedgerTextButton(enabled = !operation.busy, onClick = {
                    operation.run(
                        { repository.deleteTrade(context, trade.id, trade.recorded_at) },
                        { onSaved("已删除交易并重算") },
                        { confirmDelete = false; onError(it) { message -> error = message } }
                    )
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                LedgerTextButton(enabled = !operation.busy, onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun BusinessDatePicker(date: String, today: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    // Material 日期选择器使用 UTC 零点，避免本地时区导致日期偏移。
    val format = remember {
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
    }
    val last = remember(today) { format.parse(today)!!.time }
    val allowed = remember(last) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= last
        }
    }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = if (validBusinessDate(date) && date <= today) format.parse(date)!!.time else last,
        yearRange = 1900..today.take(4).toInt(),
        selectableDates = allowed
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = state.selectedDateMillis != null, onClick = {
                state.selectedDateMillis?.let { onPick(format.format(java.util.Date(it))) }
            }) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    ) { DatePicker(state = state, title = null) }
}

@Composable
private fun TradePreviewBentoCard(
    input: TradeInput, product: Product?, current: AccountPosition?, fx: String?, hidden: Boolean
) {
    val colors = MaterialTheme.colorScheme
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

    Column(
        Modifier
            .fillMaxWidth()
            .animateContentSize(VestioMotion.reveal())
            .clip(MaterialTheme.shapes.large)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.large)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.background)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionTitle("录入预览")
            if (product != null && product.currency != "CNY") {
                Meta("参考汇率 ${formatAmount(fx, hidden, digits = 4)}")
            }
        }
        BentoDivider()
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (transactionValue != null && product != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Meta(if (input.kind == TradeKind.money_update) "更新后余额" else "原币发生额")
                        NumberText(
                            formatAmount(transactionValue.toPlainString(), hidden, product.currency),
                            NumericTextStyles.Section,
                            colors.onSurface
                        )
                    }
                    if (product.currency != "CNY") {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("折算人民币", style = NumericTextStyles.Meta, color = colors.onSurfaceVariant, textAlign = TextAlign.End)
                            NumberText(
                                formatAmount(fx?.toBigDecimalOrNull()?.multiply(transactionValue)?.toPlainString(), hidden, "CNY"),
                                NumericTextStyles.Section,
                                colors.onSurface
                            )
                        }
                    }
                }
            }
            val ratio = input.ratio?.let(::exactDecimal)?.takeIf { it.signum() > 0 }
            if (input.kind == TradeKind.split && ratio != null && current != null) {
                val sharesAfter = ratio * current.metrics.quantity.toBigDecimal()
                val priceAfter = current.average_cost?.toBigDecimal()?.divide(ratio, MathContext.DECIMAL128)
                ValueRow("拆股后份额", formatQuantity(sharesAfter.stripTrailingZeros().toPlainString(), hidden))
                ValueRow("拆股后单位成本", priceAfter?.let { formatAmount(it.toPlainString(), hidden, product?.currency.orEmpty()) } ?: "—")
            }
            Meta(rule)
        }
    }
}

@Composable
internal fun ledgerFieldColors() = OutlinedTextFieldDefaults.colors(
    unfocusedContainerColor = MaterialTheme.colorScheme.background,
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    focusedLabelColor = MaterialTheme.colorScheme.onSurface
)

@Composable
internal fun InputField(
    label: String, value: String, onValue: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text, obscure: Boolean = false,
    imeAction: ImeAction = ImeAction.Default, trailingIcon: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label, style = NumericTextStyles.Meta) },
        singleLine = true,
        textStyle = NumericTextStyles.Body,
        trailingIcon = trailingIcon,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = imeAction),
        visualTransformation = if (obscure) androidx.compose.ui.text.input.PasswordVisualTransformation() else VisualTransformation.None,
        colors = ledgerFieldColors(),
        shape = MaterialTheme.shapes.small
    )
}

@Composable
internal fun PasswordField(label: String, value: String, onValue: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label, style = NumericTextStyles.Meta) },
        singleLine = true,
        textStyle = NumericTextStyles.Body,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        colors = ledgerFieldColors(),
        shape = MaterialTheme.shapes.small
    )
}

internal fun formatLocalTime(raw: String?): String {
    if (raw.isNullOrBlank()) return "—"
    if (raw.length == 10 && raw[4] == '-' && raw[7] == '-') return raw
    return runCatching {
        val cleaned = raw.trim()
            .replace(Regex("(\\.\\d+)"), "")
            .replace(Regex("Z$"), "+0000")
            .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
        val parser = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US)
        val parsed = parser.parse(cleaned) ?: return@runCatching raw.take(16).replace('T', ' ')
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getDefault()
        }.format(parsed)
    }.getOrElse { raw.take(16).replace('T', ' ') }
}

@Composable
internal fun <T> DropdownField(label: String, options: List<T>, selected: T?, text: (T) -> String, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it && options.isNotEmpty() }) {
        OutlinedTextField(
            value = selected?.let(text).orEmpty(),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label, style = NumericTextStyles.Meta) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            textStyle = NumericTextStyles.Body,
            colors = ledgerFieldColors(),
            shape = MaterialTheme.shapes.small
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(text(option), style = NumericTextStyles.Body) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    }
                )
            }
        }
    }
}
