package com.example.myapplication

import com.example.myapplication.data.*
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class LedgerHttpTest {
    @Test
    fun transportSendsAuthenticationAndDecodesDetailResponses() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/v1/auth/login" -> {
                        val body = JSONObject(exchange.requestBody.bufferedReader().readText())
                        if (exchange.requestMethod == "POST" && body.optString("username") == "家庭" &&
                            exchange.requestHeaders.getFirst("Content-Type").startsWith("application/json")
                        ) response(exchange, 200, """{"access_token":"test","user_id":7,"username":"家庭"}""")
                        else response(exchange, 401, """{"detail":"用户名或密码错误"}""")
                    }
                    "/api/v1/ledgers" -> if (exchange.requestHeaders.getFirst("Authorization") == "Bearer test") {
                        response(exchange, 200, """[{"id":3,"owner_id":7,"name":"我的账本","role":"owner"}]""")
                    } else response(exchange, 401, """{"detail":"请登录"}""")
                    "/api/v1/denied" -> response(exchange, 403, """{"detail":"没有账本操作权限"}""")
                    "/api/v1/missing" -> response(exchange, 404, """{"detail":"账本不存在"}""")
                    "/api/v1/conflict" -> response(exchange, 409, """{"detail":"用户名已存在"}""")
                    "/api/v1/invalid" -> response(exchange, 422,
                        """{"detail":[{"loc":["body","quantity"],"msg":"须为十进制字符串"}]}""")
                    else -> exchange.sendResponseHeaders(204, -1)
                }
            }
        }
        server.start()
        try {
            val address = "http://127.0.0.1:${server.address.port}"
            val anonymous = LedgerApi(HttpLedgerApiTransport(address))
            val session = anonymous.login("家庭", "password123")
            assertEquals("家庭", session.username)
            assertEquals(7, session.userId)
            httpError(401, "请登录") { anonymous.ledgers() }
            val transport = HttpLedgerApiTransport(address, session.token)
            val repo = RemoteLedgerRepository(LedgerApi(transport))
            assertEquals(Ledger(3, 7, "我的账本", "owner"), repo.ledgers().single())
            listOf(
                Triple("denied", 403, "没有账本操作权限"),
                Triple("missing", 404, "账本不存在"),
                Triple("conflict", 409, "用户名已存在"),
                Triple("invalid", 422, "quantity：须为十进制字符串")
            ).forEach { (path, status, detail) ->
                httpError(status, detail) { transport.request("GET", "/api/v1/$path", null) }
            }
            assertArrayEquals(ByteArray(0), transport.request("DELETE", "/api/v1/delete", null))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun realFastApiLedgerLifecycle() {
        val address = System.getProperty("ledger.integration.address")
        val bootstrap = System.getProperty("ledger.integration.invite")
        assumeNotNull(address, bootstrap)
        val endpoint = requireNotNull(address)
        val api = LedgerApi(HttpLedgerApiTransport(endpoint))
        val suffix = UUID.randomUUID().toString().take(8)
        val username = "android-$suffix"
        val password = "测试Password123"
        httpError(422, "邀请码无效或已过期") { api.register(username, password, "invalid") }
        val registered = api.register(username, password, requireNotNull(bootstrap))
        httpError(409, "用户名已存在") { api.register(username, password, bootstrap) }
        httpError(401, "用户名或密码错误") { api.login(username, "wrong-pass") }
        httpError(401, "请登录") { LedgerApi(HttpLedgerApiTransport(endpoint, "expired-token")).ledgers() }
        val validation = assertThrows(LedgerHttpException::class.java) { api.login(username, "short") }
        assertEquals(422, validation.status)
        assertTrue(validation.message.orEmpty().startsWith("password："))
        val ownerSession = api.login(username, password)
        assertEquals(registered.userId, ownerSession.userId)
        assertNotEquals(registered.token, ownerSession.token)
        val owner = remote(endpoint, ownerSession)
        val latest = requireNotNull(owner.appReleases().latest)
        assertEquals("v1.0.1", latest.version)
        val target = java.io.File.createTempFile("vestio", ".apk")
        try {
            owner.downloadApk(latest.version, target, latest.apkSha256) { _, _ -> }
            assertEquals("abc", target.readText())
        } finally {
            target.delete()
        }
        assertEquals("owner", owner.ledgers().single().role)
        val context = owner.createLedger("Android 联调").let { LedgerContext(it.name, it.id, it.role) }
        assertTrue(owner.ledgers().any { it.id == context.ledgerId })
        httpError(404, "账本不存在") { owner.portfolio(context.copy(ledgerId = Int.MAX_VALUE)) }
        val account = owner.addAccount(context, "长桥证券", "长桥")
        assertEquals(account, owner.accounts(context).single())
        val stock = owner.addProduct(context, ProductInput("NASDAQ", "AAPL", "苹果", AssetKind.us_stock, "USD"))
        val fund = owner.addProduct(context, ProductInput("FUND", "270002", "普通公募", AssetKind.fund, "CNY"))
        val qdii = owner.addProduct(context, ProductInput("FUND", "000179", "QDII", AssetKind.qdii, "CNY"))
        val money = owner.addProduct(context, ProductInput("FUND", "000198", "货币基金", AssetKind.money, "CNY"))
        assertTrue(owner.products().containsAll(listOf(stock, fund, qdii, money)))

        val date = owner.today
        val precision = "1.000000000000000000000001"
        val opening = owner.save(context, TradeInput(account.id, stock.id, date, TradeKind.opening,
            quantity = precision, amount = "10.000000000000000000000001"))
        assertEquals(precision, opening.input.quantity)
        val requestId = UUID.randomUUID().toString()
        val buyInput = TradeInput(account.id, stock.id, date, TradeKind.buy, quantity = "2", price = "20")
        val buy = owner.save(context, buyInput, requestId = requestId)
        assertEquals(buy.id, owner.save(context, buyInput, requestId = requestId).id)
        val sell = owner.save(context, TradeInput(account.id, stock.id, date, TradeKind.sell, quantity = "1", price = "30"))
        val corrected = owner.save(context, sell.input.copy(quantity = precision), sell.id, sell.recorded_at)
        assertEquals(0, corrected.realized!!.toBigDecimal().compareTo(
            precision.toBigDecimal().multiply("30".toBigDecimal()).subtract(opening.input.amount!!.toBigDecimal())))
        assertEquals(sell.id, corrected.id)
        assertEquals(listOf(sell.id, buy.id, opening.id), owner.trades(context).map { it.id })
        val priced = owner.portfolio(context, account.id).positions.single().accounts.single()
        assertEquals(buy.id, priced.lots.single().trade_id)
        assertEquals("2", priced.lots.single().quantity)
        assertEquals("fixture-stock", priced.valuation.source)
        assertEquals(date, priced.valuation.business_date)
        assertEquals("regular", priced.valuation.session)
        assertNotNull(priced.valuation.as_of)
        assertNotNull(priced.valuation.fetched_at)
        assertEquals("fixture-fx", priced.fx.source)

        owner.save(context, TradeInput(account.id, fund.id, date, TradeKind.buy, quantity = "2", price = "1"))
        val portfolio = owner.portfolio(context)
        assertNull(portfolio.totals.market_value_cny)
        val pending = portfolio.positions.first { it.product_id == fund.id }.accounts.single()
        assertEquals("pending_valuation", pending.valuation.status)
        assertNull(pending.valuation.value)
        assertNull(pending.metrics.market_value)
        val snapshot = owner.snapshots(context, date).single { it.accountId == account.id && it.productId == stock.id }
        assertEquals(date, snapshot.date)
        assertEquals("2", snapshot.data.getString("quantity"))

        var job = owner.requestValuation(context)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (job.status in listOf("queued", "running") && System.nanoTime() < deadline) {
            Thread.sleep(50)
            job = owner.valuationStatus(context, job.id)
        }
        assertEquals("completed", job.status)
        assertEquals(1, job.missing_count)
        assertThrows(LedgerHttpException::class.java) { owner.requestValuation(context) }.let {
            assertEquals(429, it.status)
            assertTrue(it.message.orEmpty().contains("秒后重试"))
        }
        val viewerSession = api.register("viewer-$suffix", password, owner.invite(context).invite)
        val viewer = remote(endpoint, viewerSession)
        assertEquals(Grant(viewerSession.userId, viewerSession.username), owner.grants(context).single())
        assertEquals("viewer", viewer.portfolio(context).role)
        val family = viewer.portfolio(LedgerContext("家庭总览", null, "viewer"))
        assertEquals("viewer", family.role)
        assertEquals(1, family.ledger_ids.count { it == context.ledgerId })
        assertTrue(family.positions.any { it.product_id == stock.id })
        httpError(403, "没有账本操作权限") { viewer.requestValuation(context) }
        httpError(403, "没有账本操作权限") { viewer.valuationStatus(context, job.id) }
        httpError(403, "没有账本操作权限") { viewer.addAccount(context, "Denied", "Denied") }
        httpError(403, "没有账本操作权限") { viewer.export(context, ExportFilter(null, null, null, ExportFormat.Csv)) }
        owner.revoke(context, viewerSession.userId)
        httpError(403, "没有账本操作权限") { viewer.portfolio(context) }
        val invite = owner.invite(context).invite
        assertEquals(context.ledgerId, viewer.redeem(invite).ledgerId)
        httpError(422, "邀请码无效或已过期") { viewer.redeem(invite) }

        val csv = owner.export(context, ExportFilter(account.id, date, date, ExportFormat.Csv))
        assertTrue(csv.decodeToString().startsWith("\uFEFF"))
        assertTrue(csv.decodeToString().contains(precision))
        val xlsx = owner.export(context, ExportFilter(account.id, date, date, ExportFormat.Excel))
        ZipInputStream(ByteArrayInputStream(xlsx)).use { zip ->
            val members = generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
            val workbook = members.getValue("xl/workbook.xml").decodeToString()
            assertTrue(workbook.contains("持仓"))
            assertTrue(workbook.contains("交易"))
            assertTrue(members.getValue("xl/worksheets/sheet2.xml").decodeToString().contains(precision))
        }

        val hk = owner.addProduct(context, ProductInput("HK", "0700.HK", "腾讯", AssetKind.hk_stock, "HKD"))
        assertEquals("00700", hk.code)
        assertEquals("0.91", owner.previewFx("HKD", date))
        owner.save(context, TradeInput(account.id, hk.id, date, TradeKind.buy, "2", "100"))
        val hkReport = owner.portfolio(context)
        assertEquals("0.91", hkReport.hkd_cny?.value)
        assertEquals("fixture-hk", hkReport.positions.single { it.product_id == hk.id }.accounts.single().valuation.source)

        owner.save(context, TradeInput(account.id, hk.id, date, TradeKind.sell, "2", "110"))
        val afterSale = owner.portfolio(context)
        assertFalse(afterSale.positions.any { it.product_id == hk.id })
        val closed = afterSale.closed_positions.single { it.product_id == hk.id }
        assertEquals(2, closed.trade_count)
        assertEquals(date, closed.accounts.single().last_trade_date)
        assertEquals(0, closed.metrics.total_pnl_cny!!.toBigDecimal().compareTo("18.2".toBigDecimal()))

        val oversell = sell.input.copy(quantity = "500")
        httpError(409) { owner.save(context, oversell, sell.id, sell.recorded_at) }
        httpError(422) { owner.save(context, oversell, sell.id, corrected.recorded_at) }
        assertEquals(precision, owner.trades(context).first { it.id == sell.id }.input.quantity)
        owner.deleteTrade(context, sell.id, corrected.recorded_at)
        assertFalse(owner.trades(context).any { it.id == sell.id })
        assertEquals(listOf(opening.id, buy.id),
            owner.portfolio(context).positions.first { it.product_id == stock.id }.accounts.single().lots.map { it.trade_id })
        owner.updateAccount(context, account.id, "长期", account.platform)
        assertEquals("长期", owner.accounts(context).first { it.id == account.id }.name)
        owner.invite(context)
        owner.cancelInvite(context, owner.pendingInvites(context).last().id)
        assertTrue(owner.devices().any { it.current })
        val ledgerId = requireNotNull(context.ledgerId)
        val fundsApi = owner.api
        val fundsRequestId = UUID.randomUUID().toString()
        val deposit = org.json.JSONObject().put("account_id", account.id).put("date", date)
            .put("currency", "CNY").put("kind", "deposit").put("amount", "502.12")
        val entry = fundsApi.addEntry(ledgerId, false, fundsRequestId, deposit)
        assertEquals(entry.getInt("id"), fundsApi.addEntry(ledgerId, false, fundsRequestId, deposit).getInt("id"))
        val balance = fundsApi.funds(ledgerId).balances.single()
        assertEquals("500.12", balance.amount)
        val ledgerAnalysis = fundsApi.analysis(ledgerId, 3)
        assertTrue(ledgerAnalysis.getJSONArray("days").length() >= 1)
        assertTrue(ledgerAnalysis.has("dividend_total") && ledgerAnalysis.has("fx_total"))
        assertTrue(fundsApi.analysis(null, 5).getJSONArray("days").length() >= 1)
        val checkBody = org.json.JSONObject().put("account_id", account.id).put("date", date)
            .put("currency", "CNY").put("metric", "cash").put("actual", "501")
        val checkResult = fundsApi.addEntry(ledgerId, true, UUID.randomUUID().toString(), checkBody)
        assertEquals("0.88", checkResult.getString("difference"))
        assertEquals("长期", checkResult.getString("original_account_name"))
        assertEquals(account.id, checkResult.getInt("original_account_id"))
        val persistedCheck = fundsApi.funds(ledgerId).checks.single()
        assertEquals("0.88", persistedCheck.difference)
        assertEquals("长期", persistedCheck.originalAccountName)
        assertTrue(fundsApi.fundsCsv(ledgerId).isNotEmpty())
        val preview = fundsApi.removalPreview(ledgerId, entry.getInt("id"), entry.getString("recorded_at"))
        assertEquals("500.12", preview.changes.single().before)
        assertEquals(1, preview.changes.single().excludedTrades)
        assertEquals(null, preview.changes.single().newStart)
        fundsApi.removeEntry(ledgerId, entry.getInt("id"), entry.getString("recorded_at"), preview.token)
        assertEquals(0, fundsApi.funds(ledgerId).balances.size)
        fundsApi.manage(ledgerId, account.id, "archive")
        assertTrue(owner.accounts(context).single { it.id == account.id }.archived)
        fundsApi.manage(ledgerId, account.id, "restore")

        // Real FastAPI end-to-end batch import: template -> preview -> commit -> idempotent retry
        val realTemplate = fundsApi.importTemplate(ledgerId)
        assertTrue(realTemplate.size > 4 && realTemplate[0] == 'P'.code.toByte() && realTemplate[1] == 'K'.code.toByte())
        val importWorkbook = minimalImportXlsx(
            listOf("长桥", "长期", "美股", "NASDAQ", "AAPL", "苹果", "USD", date, "买入", "3", "40", "", "1", "", "", "", "", "导入联调")
        )
        val realPreview = fundsApi.importPreview(ledgerId, "联调导入.xlsx", importWorkbook, skipDuplicates = false)
        assertTrue(realPreview.canCommit)
        assertNotNull(realPreview.previewId)
        assertEquals(1, realPreview.summary.importableRows)
        val firstCommit = fundsApi.importCommit(ledgerId, "联调导入.xlsx", importWorkbook, false, requireNotNull(realPreview.previewId))
        assertEquals(ImportCommitResult(0, 0, 1, 0), firstCommit)
        // Idempotent retry with the same preview_id, bytes, and option returns the exact same result without double-writing
        assertEquals(firstCommit, fundsApi.importCommit(ledgerId, "联调导入.xlsx", importWorkbook, false, realPreview.previewId))

        val access = owner.api.createMcpToken("Assistant", listOf(ledgerId),
            listOf("portfolio:read", "trades:read", "trades:write"), 30)
        val assistant = HttpLedgerApiTransport(endpoint, access.getString("token"))
        val tokenId = access.getJSONObject("grant").getInt("id")
        assertEquals(tokenId, owner.api.mcpTokens().single().getInt("id"))
        val beforeDrafts = owner.trades(context).size
        for (confirm in listOf(false, true)) {
            val trade = JSONObject().put("account_id", account.id).put("product_id", stock.id)
                .put("date", date).put("kind", "buy").put("quantity", "2").put("price", "10.123456789")
            val payload = JSONObject().put("ledger_id", ledgerId)
                .put("request_id", UUID.randomUUID().toString()).put("trade", trade)
            repeat(2) { assistant.request("POST", "/api/v1/mcp/query/preview_trade", payload) }
            val draft = owner.api.mcpDrafts().single()
            assertEquals("10.123456789", draft.getJSONObject("trade").getString("price"))
            assertEquals(beforeDrafts, owner.trades(context).size)
            owner.api.resolveMcpDraft(draft.getInt("id"), confirm)
            assertTrue(owner.api.mcpDrafts().isEmpty())
            assertEquals(beforeDrafts + if (confirm) 1 else 0, owner.trades(context).size)
        }
        assertTrue(owner.api.mcpLogs().any { it.getString("tool") == "preview_trade" })
        owner.api.revokeMcpToken(tokenId)
        assertFalse(owner.api.mcpTokens().single().isNull("revoked_at"))
        httpError(401) { assistant.request("POST", "/api/v1/mcp/query/list_ledgers", JSONObject()) }

        owner.changePassword(password, "changed123")
        httpError(401) { owner.devices() }
        val afterPassword = remote(endpoint, api.login(username, "changed123"))
        afterPassword.endSessions(null)
        httpError(401) { afterPassword.ledgers() }
    }

    @Test
    fun importMultipartPreviewCommitAndStructuredErrors() {
        val samplePreviewJson = """{
            "preview_id":"tok123",
            "can_commit":true,
            "skip_duplicates":true,
            "summary":{"total_rows":2,"valid_rows":2,"importable_rows":1,"error_rows":0,"duplicate_rows":1,"warning_rows":1,"new_account_count":1,"new_product_count":1},
            "new_accounts":[{"platform":"IBKR","name":"保证金"}],
            "new_products":[{"kind":"us_stock","market":"NASDAQ","code":"AAPL","name":"苹果","currency":"USD"}],
            "rows":[
                {"row_number":2,"date":"2026-10-01","platform":"IBKR","account_name":"保证金","kind":"us_stock","product_code":"AAPL","product_name":"苹果","trade_kind":"buy","summary":"份额 1 · 单价 200","status":"ok","is_duplicate":false,"will_skip":false,"warnings":[],"errors":[]},
                {"row_number":3,"date":"2026-10-01","platform":"IBKR","account_name":"保证金","kind":"us_stock","product_code":"AAPL","product_name":"苹果","trade_kind":"buy","summary":"份额 1 · 单价 200","status":"warning","is_duplicate":true,"will_skip":true,"warnings":["疑似与表格第 2 行重复"],"errors":[]}
            ]
        }"""
        val invalidDetailJson = """{"detail":{
            "can_commit":false,
            "skip_duplicates":false,
            "summary":{"total_rows":1,"valid_rows":0,"importable_rows":0,"error_rows":1,"duplicate_rows":0,"warning_rows":0,"new_account_count":0,"new_product_count":0},
            "new_accounts":[],"new_products":[],
            "rows":[{"row_number":2,"date":"2026-10-01","platform":"IBKR","account_name":"保证金","kind":"us_stock","product_code":"AAPL","product_name":"苹果","trade_kind":"sell","summary":"份额 99","status":"error","is_duplicate":false,"will_skip":false,"warnings":[],"errors":["卖出份额超过可用持仓"]}]
        }}"""
        val binaryPayload = byteArrayOf(
            'P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04,
            0x00, 0xFF.toByte(), 0x80.toByte(), 0x7F, 0x1A, 0x0D, 0x0A
        )
        val capturedCommitBodies = mutableListOf<ByteArray>()
        var capturedBodyBytes: ByteArray? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1") { exchange ->
            exchange.use {
                val rawBytes = exchange.requestBody.readBytes()
                val payload = rawBytes.decodeToString()
                when (exchange.requestURI.path) {
                    "/api/v1/ledgers/3/import/template" -> {
                        val bytes = "PK\u0003\u0004template".toByteArray(Charsets.UTF_8)
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/v1/ledgers/3/import/preview" -> {
                        capturedBodyBytes = rawBytes
                        val ct = exchange.requestHeaders.getFirst("Content-Type")
                        assertTrue(ct.startsWith("multipart/form-data; boundary="))
                        assertTrue(payload.contains("name=\"skip_duplicates\""))
                        assertTrue(payload.contains("true"))
                        // Chinese filename with injected quotes/CRLF must be sanitized to safe UTF-8 filename
                        assertTrue(payload.contains("filename=\"2026年流水_测试.xlsx\""))
                        assertFalse(payload.contains("X-Injected"))
                        response(exchange, 200, samplePreviewJson)
                    }
                    "/api/v1/ledgers/3/import/commit" -> {
                        if (payload.contains("tok123")) {
                            capturedCommitBodies.add(rawBytes)
                            if (capturedCommitBodies.size == 1) {
                                // Simulate transient 504 gateway timeout on first attempt
                                response(exchange, 504, """{"detail":"Gateway Timeout"}""")
                            } else {
                                response(exchange, 200, """{"created_accounts":1,"created_products":1,"imported_trades":1,"skipped_duplicates":1}""")
                            }
                        } else if (payload.contains("expired")) {
                            response(exchange, 409, """{"detail":"预览已过期或账本、文件、选项发生变化，请重新预览确认"}""")
                        } else {
                            response(exchange, 422, invalidDetailJson)
                        }
                    }
                    else -> exchange.sendResponseHeaders(404, -1)
                }
            }
        }
        server.start()
        try {
            val address = "http://127.0.0.1:${server.address.port}"
            val api = LedgerApi(HttpLedgerApiTransport(address, "test"))
            val template = api.importTemplate(3)
            assertTrue(template.decodeToString().startsWith("PK"))

            val dirtyName = "2026年流水_\"测试\".xlsx\r\nX-Injected: 1"
            val preview = api.importPreview(3, "2026年流水_\"测试\".xlsx", binaryPayload, skipDuplicates = true)
            assertEquals("tok123", preview.previewId)
            assertTrue(preview.canCommit)
            assertTrue(preview.skipDuplicates)
            assertEquals(1, preview.summary.importableRows)
            assertEquals(1, preview.summary.duplicateRows)
            assertEquals("保证金", preview.newAccounts.single().name)
            assertEquals("AAPL", preview.newProducts.single().code)
            assertEquals(2, preview.rows.size)
            assertTrue(preview.rows[1].willSkip)
            // Verify raw binary bytes survived multipart encoding intact
            val captured = requireNotNull(capturedBodyBytes)
            assertTrue(containsSubArray(captured, binaryPayload))

            // Verify CRLF sanitization does not inject headers
            api.importPreview(3, dirtyName, binaryPayload, skipDuplicates = true)

            // First commit gets 504 -> manual retry reuses exact same preview_id, skip_duplicates, and binary bytes
            httpError(504, "Gateway Timeout") {
                api.importCommit(3, "2026年流水_\"测试\".xlsx", binaryPayload, true, "tok123")
            }
            val committed = api.importCommit(3, "2026年流水_\"测试\".xlsx", binaryPayload, true, "tok123")
            assertEquals(ImportCommitResult(1, 1, 1, 1), committed)
            assertEquals(2, capturedCommitBodies.size)
            capturedCommitBodies.forEach { body ->
                val text = body.decodeToString()
                assertTrue(text.contains("name=\"preview_id\"\r\n\r\ntok123\r\n"))
                assertTrue(text.contains("name=\"skip_duplicates\"\r\n\r\ntrue\r\n"))
                assertTrue(containsSubArray(body, binaryPayload))
            }

            httpError(409, "预览已过期或账本、文件、选项发生变化，请重新预览确认") {
                api.importCommit(3, "trades.xlsx", binaryPayload, true, "expired")
            }

            val rejected = assertThrows(LedgerHttpException::class.java) {
                api.importCommit(3, "trades.xlsx", binaryPayload, false, "bad")
            }
            assertEquals(422, rejected.status)
            val parsed = parseImportPreviewFromError(rejected.rawBody)
            assertNotNull(parsed)
            assertFalse(parsed!!.canCommit)
            assertEquals(1, parsed.summary.errorRows)
            assertEquals("卖出份额超过可用持仓", parsed.rows.single().errors.single())
        } finally {
            server.stop(0)
        }
    }

    private fun minimalImportXlsx(row: List<String>): ByteArray {
        val headers = listOf(
            "平台*", "账户名称*", "资产类别*", "市场", "标的代码*", "标的名称", "币种", "业务日期*",
            "交易类型*", "份额", "原币单价", "原币金额", "原币费用/税费", "拆股比例", "货基余额(CNY)",
            "货基收益(CNY)", "收益口径", "备注"
        )
        fun xmlEscape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        fun rowXml(num: Int, cells: List<String>) = buildString {
            append("<row r=\"$num\">")
            cells.forEachIndexed { idx, value ->
                if (value.isNotEmpty()) {
                    val col = ('A'.code + idx).toChar()
                    append("<c r=\"$col$num\" t=\"inlineStr\"><is><t>${xmlEscape(value)}</t></is></c>")
                }
            }
            append("</row>")
        }
        val sheetXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>${rowXml(1, headers)}${rowXml(2, row)}</sheetData></worksheet>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            entry("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="交易导入" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            entry("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            entry("xl/worksheets/sheet1.xml", sheetXml)
        }
        return out.toByteArray()
    }

    private fun containsSubArray(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun remote(address: String, session: LedgerSession) =
        RemoteLedgerRepository(LedgerApi(HttpLedgerApiTransport(address, session.token)))

    private fun httpError(status: Int, detail: String? = null, call: () -> Unit) {
        val error = assertThrows(LedgerHttpException::class.java, call)
        assertEquals(status, error.status)
        if (detail != null) assertEquals(detail, error.message)
    }

    private fun response(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }
}
