package com.example.myapplication.data

import com.example.myapplication.data.AssetKind.*
import com.example.myapplication.data.TradeKind.*
import java.math.BigDecimal
import java.math.MathContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * In-memory fixtures and replay for the offline demo. Production implementations use API results
 * for valuations, effective permissions, cash flows, and cost lots.
 */
class DemoLedgerRepository(private val fixedToday: String? = null) : LedgerRepository {
    override val today: String
        get() = fixedToday ?: timestamp("yyyy-MM-dd")
    private val ledgerList = mutableListOf(Ledger(1, 1, "我的账本", "owner"), Ledger(2, 2, "配偶账本", "viewer"))
    private val accountList = mutableListOf(
        Account(1, 1, "长桥证券 · 美股", "长桥证券"),
        Account(2, 1, "IBKR · 美股", "IBKR"),
        Account(3, 1, "支付宝 · 基金", "支付宝"),
        Account(4, 1, "广发基金 · 直销", "广发基金"),
        Account(5, 2, "配偶 · 支付宝", "支付宝")
    )
    private val catalog = mutableListOf(
        Product(1, "NASDAQ", "AAPL", "苹果", us_stock, "USD"),
        Product(2, "FUND", "270002", "广发稳健增长", fund, "CNY"),
        Product(3, "FUND", "000179", "广发美国房地产指数", qdii, "CNY"),
        Product(4, "FUND", "000198", "天弘余额宝", money, "CNY"),
        Product(5, "FUND", "270048", "广发纯债", fund, "CNY")
    )
    private val incoming = mutableMapOf(1 to mutableListOf(Grant(2, "配偶")))
    private val entries = mutableListOf<Entry>()
    private var sequence = 0

    init {
        seed(TradeInput(1, 1, "2026-10-12", opening, quantity = "40", amount = "7200"))
        seed(TradeInput(1, 1, "2026-11-02", buy, quantity = "25", price = "198", fee = "1.25"))
        seed(TradeInput(2, 1, "2026-10-15", opening, quantity = "100", amount = "18500"))
        seed(TradeInput(2, 1, "2026-11-25", sell, quantity = "15", price = "214", fee = "1.00"))
        seed(TradeInput(1, 1, "2026-11-14", dividend, amount = "26", fee = "2.60"))
        seed(TradeInput(3, 2, "2026-10-12", opening, quantity = "50000", amount = "68000"))
        seed(TradeInput(3, 2, "2026-11-11", reinvest, quantity = "55.0526", amount = "80"))
        seed(TradeInput(4, 3, "2026-10-22", buy, quantity = "60000", price = "1.1900"))
        seed(TradeInput(3, 4, "2026-12-07", money_update, balance = "86500.75", income = "156.75", income_mode = "cumulative"))
        seed(TradeInput(4, 5, "2026-12-08", buy, quantity = "5500", price = "1.0100"))
        seed(TradeInput(5, 2, "2026-10-20", opening, quantity = "15000", amount = "20000"))
    }

    private fun seed(input: TradeInput) {
        entries += Entry(++sequence, input.copy(date = minOf(today, input.date)), "${minOf(today, input.date)}T09:00:00+08:00")
    }

    override fun ledgers() = ledgerList.toList()
    override fun products() = catalog.toList()

    override fun createLedger(name: String): Ledger {
        require(name.length in 1..120) { "请填写账本名称（最多 120 字）" }
        return Ledger(ledgerList.maxOf { it.id } + 1, 1, name, "owner").also { ledgerList += it }
    }

    override fun addProduct(context: LedgerContext, input: ProductInput): Product {
        owner(context, LedgerAction.Record)
        require(input.name.length in 1..120) { "请填写标的名称（最多 120 字）" }
        require(input.market.matches(Regex("[A-Z0-9._-]{1,24}")) &&
            input.code.matches(Regex("[A-Z0-9._-]{1,40}"))) { "请检查市场与标的代码" }
        val hk = input.kind == hk_stock
        val code = if (hk) input.code.removeSuffix(".HK").padStart(5, '0') else input.code
        require(if (hk) input.market == "HK" && input.currency == "HKD" &&
            input.code.matches(Regex("[0-9]{1,5}([.]HK)?")) && code != "00000"
            else if (input.kind == us_stock) input.market !in setOf("FUND", "FX", "HK", "HKEX", "XHKG", "SEHK") && !input.code.endsWith(".HK") && input.currency == "USD"
            else input.market == "FUND" && input.currency == "CNY" && input.code.matches(Regex("[0-9]{6}"))) {
            "港股使用 HK、数字代码及 HKD，美股使用证券市场及 USD，基金使用 FUND、六位代码及 CNY"
        }
        catalog.firstOrNull { it.market == input.market && it.code == code }?.let {
            require(it.kind == input.kind && it.currency == input.currency) { "标的类别或币种与已有记录不同" }
            return it
        }
        return Product(catalog.maxOf { it.id } + 1, input.market, code, input.name, input.kind, input.currency)
            .also { catalog += it }
    }

    override fun deleteTrade(context: LedgerContext, tradeId: Int, revision: String) {
        owner(context, LedgerAction.Correct)
        val allowed = accounts(context).map { it.id }
        require(entries.any { it.id == tradeId && it.input.account_id in allowed }) { "找不到该交易" }
        val proposed = entries.filterNot { it.id == tradeId }
        evaluate(context, proposed)
        entries.removeAll { it.id == tradeId }
    }
    override fun accounts(context: LedgerContext, ledgerIds: List<Int>?): List<Account> {
        val scope = this.ledgerIds(context)
        return accountList.filter { it.ledger_id in scope && (context.ledgerId != null || ledgerIds == null || it.ledger_id in ledgerIds) }
    }

    override fun addAccount(context: LedgerContext, name: String, platform: String): Account {
        val ledgerId = owner(context, LedgerAction.Record)
        require(name.length in 1..120 && platform.length in 1..120) { "请填写账户名称与平台（最多 120 字）" }
        return Account(accountList.maxOf { it.id } + 1, ledgerId, name, platform).also { accountList += it }
    }

    private fun ledgerIds(context: LedgerContext): List<Int> =
        context.ledgerId?.let { id -> ledgerList.filter { it.id == id }.map { it.id } }
            ?: ledgerList.map { it.id }.distinct()

    private fun owner(context: LedgerContext, action: LedgerAction): Int {
        require(context.permits(action) && ledgerList.any { it.id == context.ledgerId && it.role == "owner" }) {
            "此账本只读，请切换到我的账本"
        }
        return checkNotNull(context.ledgerId)
    }

    override fun grants(context: LedgerContext): List<Grant> {
        return incoming[owner(context, LedgerAction.Invite)].orEmpty().toList()
    }

    override fun invite(context: LedgerContext): Invite {
        owner(context, LedgerAction.Invite)
        return Invite("DEMO-" + java.util.UUID.randomUUID().toString().take(8).uppercase(Locale.ROOT),
            timestamp("yyyy-MM-dd'T'HH:mm:ssXXX", Date(System.currentTimeMillis() + 7 * 86_400_000L)))
    }

    override fun redeem(code: String): LedgerContext {
        require(code == "DEMO-FAMILY") { "邀请码无效。演示邀请码为 DEMO-FAMILY。" }
        val ledger = ledgerList.first { it.role == "viewer" }
        return LedgerContext(ledger.name, ledger.id, ledger.role)
    }

    override fun revoke(context: LedgerContext, userId: Int) {
        incoming[owner(context, LedgerAction.Revoke)]?.removeAll { it.user_id == userId }
    }

    override fun save(context: LedgerContext, input: TradeInput, correctionId: Int?,
                      revision: String?, requestId: String): Trade {
        owner(context, if (correctionId == null) LedgerAction.Record else LedgerAction.Correct)
        input.validationError(today)?.let { throw IllegalArgumentException(it) }
        val allowed = accounts(context).map { it.id }.toSet()
        require(input.account_id in allowed) { "请选择此账本中的账户" }
        require(catalog.any { it.id == input.product_id && it.supports(input.kind) }) { "此标的不支持该交易类型" }
        val previous = correctionId?.let { id ->
            requireNotNull(entries.firstOrNull { it.id == id && it.input.account_id in allowed }) { "找不到该交易" }
        }
        val entry = Entry(correctionId ?: sequence + 1, input, previous?.recordedAt ?: timestamp("yyyy-MM-dd'T'HH:mm:ssXXX"))
        val proposed = entries.filterNot { it.id == correctionId } + entry
        val saved = evaluate(context, proposed).flatMap { it.trades }.first { it.id == entry.id }
        entries.clear()
        entries.addAll(proposed)
        sequence = maxOf(sequence, entry.id)
        return saved
    }

    override fun previewFx(currency: String, date: String) = businessFx(currency, date).value

    override fun trades(context: LedgerContext, ledgerIds: List<Int>?) = evaluate(context, entries)
        .filter { context.ledgerId != null || ledgerIds == null || it.position.ledger_id in ledgerIds }
        .flatMap { it.trades }
        .sortedWith(compareByDescending<Trade> { it.input.date }.thenByDescending { it.id })

    override fun requestValuation(context: LedgerContext): ValuationJob {
        val id = owner(context, LedgerAction.Value)
        return ValuationJob(id, "completed", "演示估值完成，已保留示例行情", 2, 0, 0, 0)
    }

    override fun valuationStatus(context: LedgerContext, jobId: Int) =
        requestValuation(context).also { require(it.id == jobId) { "估值任务不存在" } }

    override fun portfolio(context: LedgerContext, accountId: Int?): Portfolio {
        val slices = evaluate(context, entries, accountId)
        val (active, closed) = slices.partition {
            val amounts = it.position.metrics
            val holding = if (it.product.kind == money) amounts.market_value else amounts.quantity
            holding.number().signum() > 0
        }
        fun aggregate(rows: List<Replay>) = rows.groupBy { it.product }.map { (product, result) ->
            val accounts = result.map { it.position }
            Position(product.id, product.market, product.code, product.name, product.kind, product.currency,
                sumMetrics(accounts.map { it.metrics }), accounts, result.sumOf { it.trades.size },
                accounts.mapNotNull { it.last_trade_date }.maxOrNull())
        }
        val combined = sumMetrics(slices.map { it.position.metrics })
        val known = slices.mapNotNull { it.position.metrics.market_value_cny }
        return Portfolio(
            ledgerList.firstOrNull { it.id == context.ledgerId }?.role ?: "viewer",
            ledgerIds(context),
            Totals(combined.cost_cny, combined.market_value_cny, sum(known)!!,
                combined.realized_cny, combined.unrealized_cny, combined.dividends_cny, combined.total_pnl_cny),
            businessFx("USD", today, live = true), aggregate(active), businessFx("HKD", today, live = true),
            aggregate(closed).sortedWith(compareByDescending<Position> { it.last_trade_date }.thenByDescending { it.product_id })
        )
    }

    override fun export(context: LedgerContext, filter: ExportFilter): ByteArray {
        owner(context, LedgerAction.Export)
        require(filter.account_id == null || accounts(context).any { it.id == filter.account_id }) { "请选择此账本中的账户" }
        require(listOfNotNull(filter.start, filter.end).all(::validBusinessDate)) { "请输入有效日期" }
        require(filter.start == null || filter.end == null || filter.start <= filter.end) { "起始日期晚于结束日期" }
        val trades = trades(context).filter {
            (filter.account_id == null || it.input.account_id == filter.account_id) &&
                (filter.start == null || it.input.date >= filter.start) &&
                (filter.end == null || it.input.date <= filter.end)
        }
        return exportDemo(filter.format, portfolio(context, filter.account_id).positions, trades)
    }

    private fun evaluate(context: LedgerContext, rows: List<Entry>, accountId: Int? = null): List<Replay> {
        val accounts = accounts(context).associateBy { it.id }
        return rows.filter { it.input.account_id in accounts && (accountId == null || it.input.account_id == accountId) }
            .groupBy { it.input.account_id to it.input.product_id }.map { (key, group) ->
                replay(accounts.getValue(key.first), catalog.first { it.id == key.second }, group, today)
            }
    }
}

private data class Entry(val id: Int, val input: TradeInput, val recordedAt: String)
private data class Replay(val product: Product, val position: AccountPosition, val trades: List<Trade>)
private data class OpenLot(
    val entry: Entry, val kind: String, var quantity: BigDecimal, var cost: BigDecimal, val rate: BigDecimal
)

private val zero = BigDecimal.ZERO
private fun BigDecimal.wire() = stripTrailingZeros().toPlainString()
private fun String?.number() = this?.toBigDecimal() ?: zero
private fun quotient(value: BigDecimal, divisor: BigDecimal) = value.divide(divisor, MathContext(100))
private fun sum(values: List<String?>): String? =
    if (values.any { it == null }) null else values.fold(zero) { total, item -> total + item.number() }.wire()

internal fun sumMetrics(items: List<Metrics>) = Metrics(
    quantity = sum(items.map { it.quantity })!!, cost = sum(items.map { it.cost })!!,
    cost_cny = sum(items.map { it.cost_cny }), market_value = sum(items.map { it.market_value }),
    market_value_cny = sum(items.map { it.market_value_cny }), realized = sum(items.map { it.realized })!!,
    realized_cny = sum(items.map { it.realized_cny }), unrealized = sum(items.map { it.unrealized }),
    unrealized_cny = sum(items.map { it.unrealized_cny }), dividends = sum(items.map { it.dividends })!!,
    dividends_cny = sum(items.map { it.dividends_cny }), total_pnl = sum(items.map { it.total_pnl }),
    total_pnl_cny = sum(items.map { it.total_pnl_cny })
)

private fun timestamp(pattern: String, date: Date = Date()) = SimpleDateFormat(pattern, Locale.ROOT).apply {
    timeZone = TimeZone.getTimeZone("Asia/Shanghai")
}.format(date)

private fun businessFx(currency: String, date: String, live: Boolean = false): Quote {
    if (currency == "CNY") return Quote("1", "CNY", "CNY")
    val value = when {
        currency == "HKD" -> if (live || date >= "2026-12-01") "0.9250" else "0.9100"
        live -> "7.2480"
        date < "2026-11-01" -> "7.1860"
        date < "2026-12-01" -> "7.2110"
        else -> "7.2480"
    }
    return Quote(value, "参考汇率（演示）", currency, "${date}T09:15:00+08:00", date, "reference", "${date}T09:20:00+08:00")
}

private fun valuation(product: Product, day: String, lastMoney: Entry?): Quote = when (product.id) {
    1 -> Quote("218.52", "Alpaca IEX（演示）", "USD", "${day}T05:30:00+08:00", day, "盘后", "${day}T05:35:00+08:00")
    2 -> Quote("1.4820", "AKShare（演示）", "CNY", minOf(day, "2026-12-08"),
        minOf(day, "2026-12-08"), "正式净值", "${day}T08:05:00+08:00")
    3 -> Quote("1.1680", "AKShare（演示）", "CNY", minOf(day, "2026-12-05"),
        minOf(day, "2026-12-05"), "正式净值", "${minOf(day, "2026-12-06")}T08:00:00+08:00", "stale_fallback")
    4 -> Quote(lastMoney?.input?.balance, "manual", "CNY", lastMoney?.input?.date,
        lastMoney?.input?.date, "平台校对", lastMoney?.recordedAt)
    else -> Quote(null, null, product.currency, status = "pending_valuation")
}

private fun replay(account: Account, product: Product, entries: List<Entry>, day: String): Replay {
    val lots = mutableListOf<OpenLot>()
    val reinvestments = mutableListOf<Reinvestment>()
    var realized = zero
    var realizedCny = zero
    var dividends = zero
    var dividendsCny = zero
    var income = zero
    var lastMoney: Entry? = null
    val weighted = product.kind == fund || product.kind == qdii
    val trades = entries.sortedWith(compareBy<Entry> { it.input.date }.thenBy { it.id }).map { entry ->
        val trade = entry.input
        val fx = businessFx(product.currency, trade.date)
        val rate = fx.value.number()
        val quantity = trade.quantity.number()
        val fee = trade.fee.number()
        var profit: BigDecimal? = null
        var profitCny: BigDecimal? = null
        val cash = when (trade.kind) {
            money_update -> {
                lastMoney = entry
                income = if (trade.income_mode == "cumulative") trade.income.number() else income + trade.income.number()
                realized = income
                realizedCny = income
                trade.income.number()
            }
            split -> {
                lots.forEach { it.quantity *= trade.ratio.number() }
                null
            }
            sell -> {
                require(quantity <= lots.fold(zero) { accumulator, lot -> accumulator + lot.quantity }) {
                    "卖出份额超过可用持仓（交易 ${entry.id}）"
                }
                var remaining = quantity
                var soldCost = zero
                var soldCostCny = zero
                for (lot in lots) {
                    if (remaining.signum() == 0) break
                    val share = remaining.min(lot.quantity)
                    val cost = if (share == lot.quantity) lot.cost else quotient(lot.cost * share, lot.quantity)
                    lot.quantity -= share
                    lot.cost -= cost
                    remaining -= share
                    soldCost += cost
                    soldCostCny += cost * lot.rate
                }
                lots.removeAll { it.quantity.signum() == 0 }
                val proceeds = trade.price.number() * quantity - fee
                profit = proceeds - soldCost
                profitCny = proceeds * rate - soldCostCny
                realized += profit
                realizedCny += profitCny
                proceeds
            }
            opening, buy, dividend, reinvest -> {
                val distribution = trade.kind == dividend || trade.kind == reinvest
                val net = trade.amount.number() - fee
                if (distribution) {
                    dividends += net
                    dividendsCny += net * rate
                }
                val cost = if (trade.kind == reinvest) net else
                    (trade.amount?.toBigDecimal() ?: trade.price.number() * quantity) + fee
                if (trade.kind != dividend) {
                    if (weighted && lots.isNotEmpty()) {
                        lots.first().quantity += quantity
                        lots.first().cost += cost
                    } else {
                        lots += OpenLot(entry, if (weighted) "weighted_average" else trade.kind.name, quantity, cost, rate)
                    }
                }
                if (trade.kind == reinvest) reinvestments += Reinvestment(entry.id, trade.date, net.wire(), quantity.wire())
                if (distribution) net else -cost
            }
        }
        Trade(entry.id, trade, product.currency, entry.recordedAt, fx.value, fx, cash?.wire(),
            cash?.times(rate)?.wire(), profit?.wire(), profitCny?.wire())
    }

    val liveFx = businessFx(product.currency, day, live = true)
    val quote = valuation(product, day, lastMoney)
    val quantity = lots.fold(zero) { accumulator, lot -> accumulator + lot.quantity }
    val balance = lastMoney?.input?.balance.number()
    val cost = if (product.kind == money) balance else lots.fold(zero) { accumulator, lot -> accumulator + lot.cost }
    val costCny = if (product.kind == money) balance else lots.fold(zero) { accumulator, lot -> accumulator + lot.cost * lot.rate }
    val value = when {
        product.kind == money -> balance
        quantity.signum() == 0 -> zero
        else -> quote.value?.toBigDecimal()?.times(quantity)
    }
    val valueCny = value?.times(liveFx.value.number())
    val unrealized = value?.minus(cost)
    val unrealizedCny = valueCny?.minus(costCny)
    val metrics = Metrics(quantity.wire(), cost.wire(), costCny.wire(), value?.wire(), valueCny?.wire(),
        realized.wire(), realizedCny.wire(), unrealized?.wire(), unrealizedCny?.wire(), dividends.wire(),
        dividendsCny.wire(), unrealized?.plus(realized + dividends)?.wire(),
        unrealizedCny?.plus(realizedCny + dividendsCny)?.wire())
    val position = AccountPosition(
        account.id, account.name, account.ledger_id, account.platform, metrics,
        quantity.takeIf { it.signum() > 0 }?.let { quotient(cost, it).wire() },
        when (product.kind) { us_stock, hk_stock -> "fifo"; money -> "manual_balance"; else -> "weighted_average" },
        lots.map { Lot(it.entry.id, it.entry.input.date, it.kind, it.quantity.wire(), it.cost.wire(),
            quotient(it.cost, it.quantity).wire(), (it.cost * it.rate).wire(), it.rate.wire()) },
        reinvestments, quote, liveFx,
        if (product.kind == money) Quote("0.3840", "AKShare（演示）", "CNY", day, day, annualized = "1.4100") else null,
        quote.status != "pending_valuation", income.wire().takeIf { lastMoney != null },
        trades.size, trades.maxOfOrNull { it.input.date }
    )
    return Replay(product, position, trades)
}
