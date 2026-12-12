package com.example.myapplication.data

import org.json.JSONArray
import org.json.JSONObject

/** A transport can attach the Bearer token, schedule I/O and map API detail errors. */
fun interface LedgerApiTransport {
    fun request(method: String, path: String, body: JSONObject?): ByteArray
}

/** Maps the API's flat wire objects to the grouped models shared with the demo. */
class LedgerApi(private val transport: LedgerApiTransport) {
    fun logout() {
        transport.request("POST", "${LedgerPaths.ROOT}/auth/logout", null)
    }

    fun login(username: String, password: String) =
        authenticate("login", JSONObject().put("username", username).put("password", password))

    fun register(username: String, password: String, invite: String) =
        authenticate("register", JSONObject().put("username", username).put("password", password).put("invite", invite))

    private fun authenticate(action: String, data: JSONObject) =
        obj("POST", "${LedgerPaths.ROOT}/auth/$action", data).run {
            LedgerSession(getString("access_token"), getInt("user_id"), getString("username"))
        }

    fun createLedger(name: String) =
        obj("POST", LedgerPaths.LEDGERS, JSONObject().put("name", name)).run {
            Ledger(getInt("id"), getInt("owner_id"), getString("name"), getString("role"))
        }

    fun addProduct(ledgerId: Int, input: ProductInput) =
        obj("POST", "${LedgerPaths.ledger(ledgerId)}/products", JSONObject()
            .put("market", input.market).put("code", input.code).put("name", input.name)
            .put("kind", input.kind.name).put("currency", input.currency)).run {
            Product(getInt("id"), getString("market"), getString("code"), getString("name"),
                AssetKind.fromWire(getString("kind")), getString("currency"))
        }

    fun deleteTrade(ledgerId: Int, tradeId: Int) {
        transport.request("DELETE", "${LedgerPaths.ledger(ledgerId)}/trades/$tradeId", null)
    }

    fun requestValuation(ledgerId: Int) =
        obj("POST", "${LedgerPaths.ledger(ledgerId)}/valuations").valuationJob()

    fun valuationStatus(ledgerId: Int, jobId: Int) =
        obj("GET", "${LedgerPaths.ledger(ledgerId)}/valuations/$jobId").valuationJob()

    private fun JSONObject.valuationJob() = ValuationJob(
        getInt("id"), getString("status"), getString("message"), getInt("targets_total"),
        getInt("updated_count"), getInt("missing_count"), getInt("history_fx_count")
    )

    fun snapshots(ledgerId: Int, date: String): List<LedgerSnapshot> {
        require(validBusinessDate(date)) { "请输入有效的业务日期" }
        return array("${LedgerPaths.ledger(ledgerId)}/snapshots?date=$date") {
            LedgerSnapshot(getInt("account_id"), getInt("product_id"), getString("date"), getJSONObject("data"))
        }
    }

    fun ledgers() = array(LedgerPaths.LEDGERS) {
        Ledger(getInt("id"), getInt("owner_id"), getString("name"), getString("role"))
    }

    fun accounts(ledgerId: Int) = array("${LedgerPaths.ledger(ledgerId)}/accounts") {
        Account(getInt("id"), getInt("ledger_id"), getString("name"), getString("platform"))
    }

    fun addAccount(ledgerId: Int, name: String, platform: String): Account =
        obj("POST", "${LedgerPaths.ledger(ledgerId)}/accounts", JSONObject().put("name", name).put("platform", platform))
            .run { Account(getInt("id"), getInt("ledger_id"), getString("name"), getString("platform")) }

    fun previewFx(currency: String, date: String): String? =
        obj("GET", "${LedgerPaths.ROOT}/fx?currency=$currency&day=$date").string("value")

    fun products() = array(LedgerPaths.PRODUCTS) {
        Product(getInt("id"), getString("market"), getString("code"), getString("name"),
            AssetKind.fromWire(getString("kind")), getString("currency"))
    }

    fun portfolio(ledgerId: Int?, accountId: Int? = null): Portfolio {
        val path = ledgerId?.let { "${LedgerPaths.ledger(it)}/portfolio" } ?: LedgerPaths.FAMILY
        val json = obj("GET", path + accountId?.takeIf { ledgerId != null }?.let { "?account_id=$it" }.orEmpty())
        val totals = json.getJSONObject("totals")
        val ids = json.getJSONArray("ledger_ids")
        return Portfolio(json.getString("role"), List(ids.length(), ids::getInt),
            Totals(totals.string("cost_cny"), totals.string("market_value_cny"),
                totals.decimal("known_market_value_cny"), totals.string("realized_cny"),
                totals.string("unrealized_cny"), totals.string("dividends_cny"), totals.string("total_pnl_cny")),
            json.getJSONObject("usd_cny").quote(), json.getJSONArray("positions").objects { position() },
            json.optJSONObject("hkd_cny")?.quote(),
            json.optJSONArray("closed_positions")?.objects { position() }.orEmpty())
    }

    fun trades(ledgerId: Int) = array("${LedgerPaths.ledger(ledgerId)}/trades") { trade() }

    fun save(ledgerId: Int, input: TradeInput, correctionId: Int? = null): Trade {
        val path = "${LedgerPaths.ledger(ledgerId)}/trades" + correctionId?.let { "/$it" }.orEmpty()
        return obj(if (correctionId == null) "POST" else "PUT", path, input.json()).trade()
    }

    fun grants(ledgerId: Int) = array("${LedgerPaths.ledger(ledgerId)}/grants") {
        Grant(getInt("user_id"), getString("username"), getString("role"))
    }

    fun invite(ledgerId: Int): Invite {
        val response = obj("POST", "${LedgerPaths.ledger(ledgerId)}/invites")
        return Invite(response.getString("invite"), response.getString("expires"))
    }

    fun redeem(code: String): Pair<Int, String> =
        obj("POST", LedgerPaths.REDEEM, JSONObject().put("invite", code)).run { getInt("ledger_id") to getString("role") }

    fun revoke(ledgerId: Int, userId: Int) {
        transport.request("DELETE", "${LedgerPaths.ledger(ledgerId)}/grants/$userId", null)
    }

    fun export(ledgerId: Int, filter: ExportFilter): ByteArray {
        require(listOfNotNull(filter.start, filter.end).all(::validBusinessDate))
        require(filter.start == null || filter.end == null || filter.start <= filter.end) { "起始日期不能晚于结束日期" }
        val query = listOfNotNull(filter.account_id?.let { "account_id=$it" },
            filter.start?.let { "start=$it" }, filter.end?.let { "end=$it" })
        val path = "${LedgerPaths.ledger(ledgerId)}/export/${filter.format.extension}" +
            if (query.isEmpty()) "" else query.joinToString("&", prefix = "?")
        return transport.request("GET", path, null)
    }

    private fun obj(method: String, path: String, body: JSONObject? = null) =
        JSONObject(transport.request(method, path, body).decodeToString())

    private fun <T> array(path: String, mapper: JSONObject.() -> T): List<T> =
        JSONArray(transport.request("GET", path, null).decodeToString()).objects(mapper)
}

private fun JSONObject.string(name: String): String? {
    if (isNull(name)) return null
    return get(name) as? String ?: error("API field $name must be a JSON string")
}

private fun JSONObject.decimal(name: String) = requireNotNull(string(name)) { "API field $name is required" }

private fun <T> JSONArray.objects(mapper: JSONObject.() -> T) =
    List(length()) { getJSONObject(it).mapper() }

private fun JSONObject.quote() = Quote(
    string("value"), string("source"), string("currency"), string("as_of"),
    string("business_date"), string("session"), string("fetched_at"),
    getString("status"), string("annualized")
)

private fun JSONObject.metrics() = Metrics(
    decimal("quantity"), decimal("cost"), string("cost_cny"), string("market_value"),
    string("market_value_cny"), decimal("realized"), string("realized_cny"),
    string("unrealized"), string("unrealized_cny"), decimal("dividends"), string("dividends_cny"),
    string("total_pnl"), string("total_pnl_cny")
)

private fun JSONObject.tradeCount() = if (isNull("trade_count")) null else getInt("trade_count")

private fun JSONObject.position() = Position(
    getInt("product_id"), getString("market"), getString("code"), getString("name"),
    AssetKind.fromWire(getString("kind")), getString("currency"), metrics(),
    getJSONArray("accounts").objects {
        AccountPosition(getInt("account_id"), getString("account_name"), getInt("ledger_id"),
            getString("platform"), metrics(), string("average_cost"), getString("cost_method"),
            getJSONArray("lots").objects {
                Lot(getInt("trade_id"), getString("date"), getString("kind"), decimal("quantity"),
                    decimal("cost"), decimal("unit_cost"), string("cost_cny"), string("fx_rate"))
            },
            getJSONArray("reinvestments").objects {
                Reinvestment(getInt("trade_id"), getString("date"), decimal("amount"), decimal("quantity"))
            },
            getJSONObject("valuation").quote(), getJSONObject("fx").quote(),
            optJSONObject("public_yield")?.quote(), getBoolean("snapshot_ready"), string("money_income"),
            tradeCount(), string("last_trade_date"))
    }, tradeCount(), string("last_trade_date")
)

private fun JSONObject.trade(): Trade {
    val input = TradeInput(getInt("account_id"), getInt("product_id"), getString("date"),
        TradeKind.valueOf(getString("kind")), string("quantity"), string("price"), string("amount"),
        decimal("fee"), string("ratio"), string("balance"), string("income"), string("income_mode"), getString("note"))
    return Trade(getInt("id"), input, getString("currency"), getString("recorded_at"), string("fx_rate"),
        getJSONObject("business_fx").quote(), string("cash"), string("cash_cny"), string("realized"), string("realized_cny"))
}

internal fun TradeInput.json() = JSONObject().apply {
    put("account_id", account_id)
    put("product_id", product_id)
    put("date", date)
    put("kind", kind.name)
    put("quantity", quantity)
    put("price", price)
    put("amount", amount)
    put("fee", fee)
    put("ratio", ratio)
    put("balance", balance)
    put("income", income)
    put("income_mode", income_mode)
    put("note", note)
}
