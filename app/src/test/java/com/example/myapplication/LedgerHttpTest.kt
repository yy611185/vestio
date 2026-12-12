package com.example.myapplication

import com.example.myapplication.data.*
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.util.UUID
import java.util.zip.ZipInputStream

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
        val balance = fundsApi.funds(ledgerId).getJSONArray("balances").getJSONObject(0)
        assertEquals("500.12", balance.getString("amount"))
        val ledgerAnalysis = fundsApi.analysis(ledgerId, 3)
        assertTrue(ledgerAnalysis.getJSONArray("days").length() >= 1)
        assertTrue(ledgerAnalysis.has("dividend_total") && ledgerAnalysis.has("fx_total"))
        assertTrue(fundsApi.analysis(null, 5).getJSONArray("days").length() >= 1)
        val checkBody = org.json.JSONObject().put("account_id", account.id).put("date", date)
            .put("currency", "CNY").put("metric", "cash").put("actual", "501")
        val checkResult = fundsApi.addEntry(ledgerId, true, UUID.randomUUID().toString(), checkBody)
        assertEquals("0.88", checkResult.getString("difference"))
        assertTrue(fundsApi.fundsCsv(ledgerId).isNotEmpty())
        fundsApi.removeEntry(ledgerId, entry.getInt("id"), entry.getString("recorded_at"))
        assertEquals(0, fundsApi.funds(ledgerId).getJSONArray("balances").length())
        fundsApi.manage(ledgerId, account.id, "archive")
        assertTrue(owner.accounts(context).single { it.id == account.id }.archived)
        fundsApi.manage(ledgerId, account.id, "restore")
        owner.changePassword(password, "changed123")
        httpError(401) { owner.devices() }
        val afterPassword = remote(endpoint, api.login(username, "changed123"))
        afterPassword.endSessions(null)
        httpError(401) { afterPassword.ledgers() }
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
