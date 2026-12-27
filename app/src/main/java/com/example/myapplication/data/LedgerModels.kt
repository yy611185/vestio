package com.example.myapplication.data

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

enum class AssetKind(val label: String, val costLabel: String) {
    us_stock("美股", "FIFO 先进先出"), hk_stock("港股", "FIFO 先进先出"),
    fund("普通公募", "加权平均成本"),
    qdii("QDII", "加权平均成本"), money("货币基金", "手填余额与收益");

    companion object {
        fun fromWire(value: String) = if (value == "stock") us_stock else valueOf(value)
    }
}

enum class TradeKind(val label: String) {
    buy("买入"), sell("卖出"), dividend("分红"), reinvest("分红再投"),
    split("拆股"), opening("期初持仓"), money_update("货基更新")
}

data class Ledger(val id: Int, val owner_id: Int, val name: String, val role: String)
data class Account(val id: Int, val ledger_id: Int, val name: String, val platform: String, val archived: Boolean = false)
data class Product(val id: Int, val market: String, val code: String, val name: String, val kind: AssetKind, val currency: String)
data class Grant(val user_id: Int, val username: String, val role: String = "viewer")
data class Invite(val invite: String, val expires: String)
data class LedgerSession(val token: String, val userId: Int, val username: String)
data class ProductInput(val market: String, val code: String, val name: String, val kind: AssetKind, val currency: String)

data class ValuationJob(
    val id: Int, val status: String, val message: String, val targets_total: Int,
    val updated_count: Int, val missing_count: Int, val history_fx_count: Int
)

data class RemovalImpact(
    val accountId: Int, val currency: String, val oldStart: String?, val newStart: String?,
    val before: String, val after: String, val excludedTrades: Int
)
data class RemovalPreview(val token: String, val changes: List<RemovalImpact>)

data class Quote(
    val value: String?, val source: String?, val currency: String?,
    val as_of: String? = null, val business_date: String? = null, val session: String? = null,
    val fetched_at: String? = null, val status: String = "fresh", val annualized: String? = null,
    val splitFactor: String? = null
) {
    val label: String get() = when (status) {
        "pending_valuation" -> "待估值"
        "stale_fallback" -> "沿用 ${business_date?.takeLast(5).orEmpty()}"
        else -> "有效"
    }
}

data class Lot(
    val trade_id: Int, val date: String, val kind: String, val quantity: String,
    val cost: String, val unit_cost: String, val cost_cny: String?, val fx_rate: String?
)
data class Reinvestment(val trade_id: Int, val date: String, val amount: String, val quantity: String)

data class Metrics(
    val quantity: String = "0", val cost: String = "0", val cost_cny: String? = "0",
    val market_value: String? = null, val market_value_cny: String? = null,
    val realized: String = "0", val realized_cny: String? = "0",
    val unrealized: String? = null, val unrealized_cny: String? = null,
    val dividends: String = "0", val dividends_cny: String? = "0",
    val total_pnl: String? = null, val total_pnl_cny: String? = null
)

data class AccountPosition(
    val account_id: Int, val account_name: String, val ledger_id: Int, val platform: String,
    val metrics: Metrics, val average_cost: String?, val cost_method: String,
    val lots: List<Lot>, val reinvestments: List<Reinvestment>, val valuation: Quote,
    val fx: Quote, val public_yield: Quote?, val snapshot_ready: Boolean, val money_income: String?,
    val trade_count: Int? = null, val last_trade_date: String? = null,
    val transfer_count: Int = 0, val last_transfer_date: String? = null
)
data class Position(
    val product_id: Int, val market: String, val code: String, val name: String,
    val kind: AssetKind, val currency: String, val metrics: Metrics, val accounts: List<AccountPosition>,
    val trade_count: Int? = null, val last_trade_date: String? = null,
    val transfer_count: Int = 0, val last_transfer_date: String? = null
)
data class Totals(
    val cost_cny: String?, val market_value_cny: String?, val known_market_value_cny: String,
    val realized_cny: String?, val unrealized_cny: String?, val dividends_cny: String?, val total_pnl_cny: String?,
    val cash: String? = null, val netAssets: String? = null, val netPnl: String? = total_pnl_cny, val cashIncome: String? = null
)
data class Portfolio(val role: String, val ledger_ids: List<Int>, val totals: Totals, val usd_cny: Quote, val positions: List<Position>,
                     val hkd_cny: Quote? = null, val closed_positions: List<Position> = emptyList())

data class TradeInput(
    val account_id: Int, val product_id: Int, val date: String, val kind: TradeKind,
    val quantity: String? = null, val price: String? = null, val amount: String? = null,
    val fee: String = "0", val ratio: String? = null, val balance: String? = null,
    val income: String? = null, val income_mode: String? = null, val note: String = ""
)
data class Trade(
    val id: Int, val input: TradeInput, val currency: String, val recorded_at: String,
    val fx_rate: String?, val business_fx: Quote, val cash: String?, val cash_cny: String?,
    val realized: String? = null, val realized_cny: String? = null
)

object LedgerPaths {
    const val ROOT = "/api/v1"
    const val PRODUCTS = "$ROOT/products"
    const val FAMILY = "$ROOT/family/portfolio"
    const val REDEEM = "$ROOT/auth/redeem"
    const val LEDGERS = "$ROOT/ledgers"
    fun ledger(id: Int) = "$LEDGERS/$id"
}

enum class LedgerAction { Value, Record, UpdateBalance, Correct, Invite, Revoke, Export, Import }
data class LedgerContext(val name: String, val ledgerId: Int?, val role: String) {
    fun permits(action: LedgerAction): Boolean = when (action) {
        LedgerAction.Value, LedgerAction.Record, LedgerAction.UpdateBalance, LedgerAction.Correct,
        LedgerAction.Invite, LedgerAction.Revoke, LedgerAction.Export, LedgerAction.Import -> ledgerId != null && role == "owner"
    }
}

data class ImportSummary(
    val totalRows: Int, val validRows: Int, val importableRows: Int, val errorRows: Int,
    val duplicateRows: Int, val warningRows: Int, val newAccountCount: Int, val newProductCount: Int
)
data class ImportNewAccount(val platform: String, val name: String)
data class ImportNewProduct(val kind: String, val market: String, val code: String, val name: String, val currency: String)
data class ImportRow(
    val rowNumber: Int, val date: String, val platform: String, val accountName: String,
    val kind: String, val productCode: String, val productName: String, val tradeKind: String,
    val summary: String, val status: String, val isDuplicate: Boolean, val willSkip: Boolean,
    val warnings: List<String>, val errors: List<String>
)
data class ImportPreview(
    val previewId: String?, val canCommit: Boolean, val skipDuplicates: Boolean,
    val summary: ImportSummary, val newAccounts: List<ImportNewAccount>,
    val newProducts: List<ImportNewProduct>, val rows: List<ImportRow>
)
data class ImportCommitResult(
    val createdAccounts: Int, val createdProducts: Int, val importedTrades: Int, val skippedDuplicates: Int
)

enum class ExportFormat(val extension: String, val mime: String) {
    Excel("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"), Csv("csv", "text/csv")
}
data class ExportFilter(val account_id: Int?, val start: String?, val end: String?, val format: ExportFormat)

interface LedgerRepository {
    val today: String
    fun ledgers(): List<Ledger>
    fun createLedger(name: String): Ledger
    fun addProduct(context: LedgerContext, input: ProductInput): Product
    fun deleteTrade(context: LedgerContext, tradeId: Int, revision: String)
    fun accounts(context: LedgerContext, ledgerIds: List<Int>? = null): List<Account>
    fun addAccount(context: LedgerContext, name: String, platform: String): Account
    fun products(): List<Product>
    fun requestValuation(context: LedgerContext): ValuationJob
    fun valuationStatus(context: LedgerContext, jobId: Int): ValuationJob
    fun portfolio(context: LedgerContext, accountId: Int? = null): Portfolio
    fun trades(context: LedgerContext, ledgerIds: List<Int>? = null): List<Trade>
    fun previewFx(currency: String, date: String): String? = if (currency == "CNY") "1" else null
    fun save(context: LedgerContext, input: TradeInput, correctionId: Int? = null,
             revision: String? = null, requestId: String = java.util.UUID.randomUUID().toString()): Trade
    fun grants(context: LedgerContext): List<Grant>
    fun invite(context: LedgerContext): Invite
    fun redeem(code: String): LedgerContext
    fun revoke(context: LedgerContext, userId: Int)
    fun export(context: LedgerContext, filter: ExportFilter): ByteArray
}

private val exactPattern = Regex("-?[0-9]{1,30}(?:\\.[0-9]{1,24})?")
private val groupedDecimal = Regex("""-?[0-9]{1,3}([,， ])[0-9]{3}(?:\1[0-9]{3})*(?:\.[0-9]+)?""")

fun normalizeDecimalText(text: String): String {
    val raw = text.trim()
    val match = groupedDecimal.matchEntire(raw) ?: return raw
    return raw.replace(match.groupValues[1], "")
}
fun exactDecimal(text: String): BigDecimal? =
    text.trim().takeIf(exactPattern::matches)?.toBigDecimalOrNull()

fun formatAmount(
    value: String?, hidden: Boolean, currency: String = "", signed: Boolean = false, digits: Int = 2
): String {
    val amount = value?.toBigDecimalOrNull() ?: return "待估值"
    if (hidden) return "****"
    val rounded = amount.setScale(digits, RoundingMode.HALF_UP)
    val format = DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US)).apply {
        minimumFractionDigits = digits
        maximumFractionDigits = digits
        roundingMode = RoundingMode.HALF_UP
    }
    val prefix = when {
        rounded.signum() < 0 -> "-"
        signed && rounded.signum() > 0 -> "+"
        else -> ""
    }
    val symbol = when (currency) {
        "USD" -> "$"
        "HKD" -> "HK$"
        "CNY" -> "¥"
        else -> ""
    }
    return prefix + symbol + format.format(rounded.abs())
}

fun formatQuantity(value: String, hidden: Boolean) = if (hidden) "****" else value
fun Product.supports(kind: TradeKind): Boolean =
    (this.kind == AssetKind.money) == (kind == TradeKind.money_update) &&
        (kind != TradeKind.split || this.kind == AssetKind.us_stock || this.kind == AssetKind.hk_stock)

fun TradeInput.validationError(today: String): String? {
    if (account_id <= 0 || product_id <= 0) return "请选择账户和标的"
    if (!validBusinessDate(date) || date > today) return "请输入有效的业务日期，且不能晚于今天"
    val required = when (kind) {
        TradeKind.buy, TradeKind.sell -> listOf(quantity, price)
        TradeKind.dividend -> listOf(amount)
        TradeKind.reinvest -> listOf(amount, quantity)
        TradeKind.split -> listOf(ratio)
        TradeKind.opening -> listOf(quantity, amount ?: price)
        TradeKind.money_update -> listOf(balance, income)
    }
    if (required.any { it == null }) return "请填写全部必填数值"
    val supplied = listOfNotNull(quantity, price, amount, fee, ratio, balance, income)
    if (supplied.any { exactDecimal(it) == null }) return "请输入十进制数，最多 30 位整数和 24 位小数"
    val fields = buildSet {
        if (quantity != null) add("quantity")
        if (price != null) add("price")
        if (amount != null) add("amount")
        if (exactDecimal(fee)?.signum() != 0) add("fee")
        if (ratio != null) add("ratio")
        if (balance != null) add("balance")
        if (income != null) add("income")
        if (income_mode != null) add("income_mode")
    }
    val allowed = when (kind) {
        TradeKind.opening -> setOf("quantity", "price", "amount", "fee")
        TradeKind.buy, TradeKind.sell -> setOf("quantity", "price", "fee")
        TradeKind.dividend -> setOf("amount", "fee")
        TradeKind.reinvest -> setOf("amount", "quantity", "fee")
        TradeKind.split -> setOf("ratio")
        TradeKind.money_update -> setOf("balance", "income", "income_mode")
    }
    if (!allowed.containsAll(fields)) return "交易类型与提供字段不匹配"
    if (listOfNotNull(quantity, price, ratio).any { exactDecimal(it)!!.signum() <= 0 }) return "份额、单价与拆股比例须大于零"
    if (listOfNotNull(amount, fee, balance).any { exactDecimal(it)!!.signum() < 0 }) return "金额、费用与余额须大于等于零"
    if (kind in listOf(TradeKind.dividend, TradeKind.reinvest) && exactDecimal(fee)!! > exactDecimal(amount.orEmpty())!!) {
        return "税费不能超过分红"
    }
    if (kind == TradeKind.opening && amount != null && price != null) return "请选择总成本或均价"
    if (kind == TradeKind.money_update && income_mode !in listOf("cumulative", "incremental")) return "请选择收益录入口径"
    if (note.length > 500) return "备注最多 500 字"
    return null
}

private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
fun validBusinessDate(value: String): Boolean {
    if (!datePattern.matches(value) || value < "1900-01-01") return false
    return runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient = false }.parse(value)
    }.getOrNull() != null
}

data class AppReleaseInfo(
    val version: String, val versionCode: Int, val releasedAt: String, val notes: String,
    val minSupportedVersionCode: Int?, val forceUpdate: Boolean,
    val apkAvailable: Boolean, val apkSize: Long, val apkSha256: String
) {
    fun newer(current: Int) = versionCode > current
    fun required(current: Int) = newer(current) && (forceUpdate || current < (minSupportedVersionCode ?: 0))
}

data class AppReleasesResponse(val serverVersion: String, val latest: AppReleaseInfo?, val history: List<AppReleaseInfo>)
