package com.example.myapplication.data

import org.json.JSONArray
import org.json.JSONObject

/** A transport can attach the Bearer token, schedule I/O and map API detail errors. */
fun interface LedgerApiTransport {
    fun request(method: String, path: String, body: JSONObject?): ByteArray

    fun downloadApk(version: String, targetFile: java.io.File, expectedSha256: String, onProgress: (Long, Long) -> Unit): Unit =
        throw UnsupportedOperationException("当前连接不支持下载")

    fun multipart(
        path: String,
        fields: Map<String, String>,
        fileField: String,
        fileName: String,
        contentType: String,
        fileBytes: ByteArray
    ): ByteArray = throw UnsupportedOperationException("当前连接不支持文件上传")
}

data class LoginDevice(val id: String, val current: Boolean, val device: String, val createdAt: String)
data class PendingInvite(val id: String, val expires: String)

internal class LedgerScopeChanged : IllegalStateException("家庭账本范围已变更，请重新加载。")

// Older servers omit ledger_ids on secondary reports.
private fun JSONObject.inScope(expectedIds: List<Int>?): JSONObject {
    val actual = optJSONArray("ledger_ids") ?: return this
    if (expectedIds != null && expectedIds.toSet() != (0 until actual.length()).map(actual::getInt).toSet()) {
        throw LedgerScopeChanged()
    }
    return this
}

/** Maps the API's flat wire objects to the grouped models shared with the demo. */
class LedgerApi(private val transport: LedgerApiTransport) {
    fun appReleases() = parseReleases(obj("GET", "${LedgerPaths.ROOT}/app/releases"))
    fun downloadApk(version: String, targetFile: java.io.File, expectedSha256: String, onProgress: (Long, Long) -> Unit) =
        transport.downloadApk(version, targetFile, expectedSha256, onProgress)

    fun productChart(ledgerId: Int?, productId: Int, accountId: Int? = null, expectedIds: List<Int>? = null): JSONObject {
        val prefix = ledgerId?.let(LedgerPaths::ledger) ?: "${LedgerPaths.ROOT}/family"
        val query = accountId?.let { "?account_id=$it" }.orEmpty()
        return obj("GET", "$prefix/products/$productId/chart$query").inScope(expectedIds)
    }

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

    internal val serverOrigin get() = (transport as? HttpLedgerApiTransport)?.base

    fun mcpTokens() = array("${LedgerPaths.ROOT}/mcp/tokens") { this }
    fun mcpLogs() = array("${LedgerPaths.ROOT}/mcp/logs") { this }
    fun mcpDrafts() = array("${LedgerPaths.ROOT}/mcp/drafts") { this }

    fun createMcpToken(name: String, ledgerIds: List<Int>, scopes: List<String>, days: Int) =
        obj("POST", "${LedgerPaths.ROOT}/mcp/tokens", JSONObject().apply {
            put("name", name.trim())
            put("ledger_ids", JSONArray(ledgerIds))
            put("scopes", JSONArray(scopes))
            put("expires_days", days)
        })

    fun revokeMcpToken(id: Int) {
        transport.request("DELETE", "${LedgerPaths.ROOT}/mcp/tokens/$id", null)
    }

    fun resolveMcpDraft(id: Int, confirm: Boolean) {
        val action = if (confirm) "confirm" else "reject"
        transport.request("POST", "${LedgerPaths.ROOT}/mcp/drafts/$id/$action", JSONObject())
    }

    fun devices() = array("${LedgerPaths.ROOT}/auth/sessions") {
        LoginDevice(getString("id"), getBoolean("current"), getString("device"), getString("created_at"))
    }

    fun endSessions(id: String?) {
        transport.request("DELETE", "${LedgerPaths.ROOT}/auth/sessions" + id?.let { "/$it" }.orEmpty(), null)
    }

    fun changePassword(current: String, next: String) {
        transport.request("POST", "${LedgerPaths.ROOT}/auth/password",
            JSONObject().put("current_password", current).put("new_password", next))
    }

    fun pendingInvites(ledger: Int) = array("${LedgerPaths.ledger(ledger)}/invites") {
        PendingInvite(getString("id"), getString("expires"))
    }

    fun cancelInvite(ledger: Int, id: String) {
        transport.request("DELETE", "${LedgerPaths.ledger(ledger)}/invites/$id", null)
    }

    fun updateAccount(ledger: Int, id: Int, name: String, platform: String) {
        obj("PUT", "${LedgerPaths.ledger(ledger)}/accounts/$id",
            JSONObject().put("name", name).put("platform", platform))
    }

    fun analysis(id: Int?, benchmark: Int, expectedIds: List<Int>? = null, compact: Boolean = false): JSONObject {
        val prefix = id?.let(LedgerPaths::ledger) ?: "${LedgerPaths.ROOT}/family"
        val extra = if (compact) "&compact=true" else ""
        return obj("GET", "$prefix/analysis?benchmark=$benchmark$extra").inScope(expectedIds)
    }

    fun funds(id: Int?, expectedIds: List<Int>? = null): FundsReport = obj("GET",
        (id?.let(LedgerPaths::ledger) ?: "${LedgerPaths.ROOT}/family") + "/funds").inScope(expectedIds).fundsReport()

    fun addEntry(id: Int, check: Boolean, request: String, body: JSONObject) =
        obj("POST", LedgerPaths.ledger(id) + (if (check) "/checks" else "/funds") + "?request_id=$request", body)

    fun removalPreview(id: Int, entry: Int, revision: String): RemovalPreview =
        obj("GET", LedgerPaths.ledger(id) + "/funds/$entry/removal-preview" + version(revision)).run {
            RemovalPreview(requireNotNull(string("token")?.takeIf { it.isNotBlank() }), getJSONArray("changes").objects {
                RemovalImpact(getInt("account_id"), getString("currency"), string("old_start"), string("new_start"),
                    decimal("before"), decimal("after"), getInt("excluded_trades"))
            })
        }

    fun removeEntry(id: Int, entry: Int, revision: String, previewToken: String? = null) {
        val token = previewToken?.let { "&preview_token=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
        transport.request("DELETE", LedgerPaths.ledger(id) + "/funds/$entry" + version(revision) + token, null)
    }

    fun fundsCsv(id: Int) = transport.request("GET", LedgerPaths.ledger(id) + "/funds.csv", null)
    fun archived() = array("${LedgerPaths.ROOT}/archived-ledgers") {
        LedgerContext(getString("name"), getInt("id"), "owner")
    }
    fun manage(id: Int, account: Int?, action: String, target: Int? = null, name: String? = null) =
        obj("POST", LedgerPaths.ledger(id) + (account?.let { "/accounts/$it" } ?: "") + "/manage",
            JSONObject().put("action", action).put("target_id", target).put("name", name))

    fun status() = obj("GET", "${LedgerPaths.ROOT}/status").getJSONObject("services")
    private val eventNames = mapOf(
        "ledger.manage" to "账本维护",
        "account.manage" to "账户维护",
        "movement.create" to "记录资金变动",
        "movement.delete" to "撤销资金变动",
        "check.create" to "完成对账",
        "export.funds" to "导出资金与对账",
        "login" to "登录",
        "logout" to "退出登录",
        "logout.all" to "注销全部设备",
        "logout.device" to "注销设备",
        "password.reset" to "管理员重置密码",
        "password.change" to "修改密码",
        "ledger.create" to "创建账本",
        "account.create" to "新增投资账户",
        "account.edit" to "编辑投资账户",
        "product.create" to "新增标的",
        "trade.create" to "新增交易",
        "trade.edit" to "更正交易",
        "trade.delete" to "删除交易",
        "invite.create" to "签发邀请",
        "invite.cancel" to "撤销邀请",
        "grant.accept" to "接受共享",
        "grant.revoke" to "取消共享",
        "import.commit" to "导入流水",
        "export.csv" to "导出 CSV",
        "export.xlsx" to "导出 Excel"
    )

    fun events(ledger: Int?) = array((ledger?.let(LedgerPaths::ledger) ?: "${LedgerPaths.ROOT}/auth") + "/events") {
        getString("created_at").take(16).replace('T', ' ') + " UTC · " + getString("action").let { eventNames[it] ?: it }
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

    private fun version(value: String) = "?revision=" + java.net.URLEncoder.encode(value, "UTF-8")

    fun deleteTrade(ledgerId: Int, tradeId: Int, revision: String) {
        transport.request("DELETE", "${LedgerPaths.ledger(ledgerId)}/trades/$tradeId" + version(revision), null)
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
        Account(getInt("id"), getInt("ledger_id"), getString("name"), getString("platform"), optInt("archived") != 0)
    }

    fun addAccount(ledgerId: Int, name: String, platform: String): Account =
        obj("POST", "${LedgerPaths.ledger(ledgerId)}/accounts", JSONObject().put("name", name).put("platform", platform))
            .run { Account(getInt("id"), getInt("ledger_id"), getString("name"), getString("platform"), optInt("archived") != 0) }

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
                totals.string("unrealized_cny"), totals.string("dividends_cny"), totals.string("total_pnl_cny"),
                totals.string("cash_cny"), totals.string("net_assets_cny"), totals.string("net_pnl_cny"), totals.string("cash_income_cny")),
            json.getJSONObject("usd_cny").quote(), json.getJSONArray("positions").objects { position() },
            json.optJSONObject("hkd_cny")?.quote(),
            json.optJSONArray("closed_positions")?.objects { position() }.orEmpty())
    }

    fun trades(ledgerId: Int) = array("${LedgerPaths.ledger(ledgerId)}/trades") { trade() }

    fun save(ledgerId: Int, input: TradeInput, correctionId: Int?, revision: String?, requestId: String): Trade {
        val path = "${LedgerPaths.ledger(ledgerId)}/trades" + if (correctionId == null)
            "?request_id=$requestId" else "/$correctionId" + version(requireNotNull(revision))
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

    fun importTemplate(ledgerId: Int): ByteArray =
        transport.request("GET", "${LedgerPaths.ledger(ledgerId)}/import/template", null)

    fun importPreview(ledgerId: Int, fileName: String, fileBytes: ByteArray, skipDuplicates: Boolean): ImportPreview {
        val raw = transport.multipart(
            path = "${LedgerPaths.ledger(ledgerId)}/import/preview",
            fields = mapOf("skip_duplicates" to skipDuplicates.toString()),
            fileField = "file",
            fileName = fileName,
            contentType = ExportFormat.Excel.mime,
            fileBytes = fileBytes
        )
        return parseImportPreview(JSONObject(raw.decodeToString()))
    }

    fun importCommit(
        ledgerId: Int,
        fileName: String,
        fileBytes: ByteArray,
        skipDuplicates: Boolean,
        previewId: String
    ): ImportCommitResult {
        val raw = transport.multipart(
            path = "${LedgerPaths.ledger(ledgerId)}/import/commit",
            fields = mapOf(
                "skip_duplicates" to skipDuplicates.toString(),
                "preview_id" to previewId
            ),
            fileField = "file",
            fileName = fileName,
            contentType = ExportFormat.Excel.mime,
            fileBytes = fileBytes
        )
        val json = JSONObject(raw.decodeToString())
        return ImportCommitResult(
            createdAccounts = json.getInt("created_accounts"),
            createdProducts = json.getInt("created_products"),
            importedTrades = json.getInt("imported_trades"),
            skippedDuplicates = json.getInt("skipped_duplicates")
        )
    }

    private fun obj(method: String, path: String, body: JSONObject? = null) =
        JSONObject(transport.request(method, path, body).decodeToString())

    private fun <T> array(path: String, mapper: JSONObject.() -> T): List<T> =
        JSONArray(transport.request("GET", path, null).decodeToString()).objects(mapper)
}

internal fun parseImportPreview(json: JSONObject): ImportPreview {
    val summary = json.getJSONObject("summary")
    return ImportPreview(
        previewId = json.string("preview_id"),
        canCommit = json.getBoolean("can_commit"),
        skipDuplicates = json.getBoolean("skip_duplicates"),
        summary = ImportSummary(
            totalRows = summary.getInt("total_rows"),
            validRows = summary.getInt("valid_rows"),
            importableRows = summary.getInt("importable_rows"),
            errorRows = summary.getInt("error_rows"),
            duplicateRows = summary.getInt("duplicate_rows"),
            warningRows = summary.getInt("warning_rows"),
            newAccountCount = summary.getInt("new_account_count"),
            newProductCount = summary.getInt("new_product_count")
        ),
        newAccounts = json.optJSONArray("new_accounts")?.objects {
            ImportNewAccount(getString("platform"), getString("name"))
        }.orEmpty(),
        newProducts = json.optJSONArray("new_products")?.objects {
            ImportNewProduct(getString("kind"), getString("market"), getString("code"), getString("name"), getString("currency"))
        }.orEmpty(),
        rows = json.optJSONArray("rows")?.objects {
            ImportRow(
                rowNumber = getInt("row_number"),
                date = optString("date"),
                platform = optString("platform"),
                accountName = optString("account_name"),
                kind = optString("kind"),
                productCode = optString("product_code"),
                productName = optString("product_name"),
                tradeKind = optString("trade_kind"),
                summary = optString("summary"),
                status = optString("status", "ok"),
                isDuplicate = optBoolean("is_duplicate"),
                willSkip = optBoolean("will_skip"),
                warnings = optJSONArray("warnings")?.strings().orEmpty(),
                errors = optJSONArray("errors")?.strings().orEmpty()
            )
        }.orEmpty()
    )
}

internal fun parseImportPreviewFromError(rawBody: String?): ImportPreview? = rawBody?.let { body ->
    runCatching {
        val detail = JSONObject(body).optJSONObject("detail") ?: return@runCatching null
        if (detail.has("summary") && detail.has("rows")) parseImportPreview(detail) else null
    }.getOrNull()
}

private fun JSONArray.strings() = List(length()) { getString(it) }

internal fun JSONObject.string(name: String): String? {
    if (isNull(name)) return null
    return get(name) as? String ?: error("API field $name must be a JSON string")
}

internal fun JSONObject.decimal(name: String) = requireNotNull(string(name)) { "API field $name is required" }

internal fun <T> JSONArray.objects(mapper: JSONObject.() -> T) =
    List(length()) { getJSONObject(it).mapper() }

internal fun JSONObject.quote() = Quote(
    string("value"), string("source"), string("currency"), string("as_of"),
    string("business_date"), string("session"), string("fetched_at"),
    getString("status"), string("annualized"), string("split_factor")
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
            tradeCount(), string("last_trade_date"), optInt("transfer_count"), string("last_transfer_date"))
    }, tradeCount(), string("last_trade_date"), optInt("transfer_count"), string("last_transfer_date")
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
