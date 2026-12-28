package com.example.myapplication

import com.example.myapplication.data.LedgerApi
import com.example.myapplication.data.LedgerApiTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpApiTest {
    @Test fun listsUseAccountRoutesAndKeepDraftDecimals() {
        val api = LedgerApi(LedgerApiTransport { method, path, body ->
            assertEquals("GET", method)
            assertNull(body)
            when (path) {
                "/api/v1/mcp/tokens" -> """[{"id":7}]"""
                "/api/v1/mcp/logs" -> """[{"status":403},{"status":200}]"""
                "/api/v1/mcp/drafts" -> """[{"trade":{"price":"123.0000000000000001"}}]"""
                else -> error(path)
            }.encodeToByteArray()
        })
        assertEquals(7, api.mcpTokens().single().getInt("id"))
        assertEquals(listOf(403, 200), api.mcpLogs().map { it.getInt("status") })
        assertEquals("123.0000000000000001", api.mcpDrafts().single().getJSONObject("trade").getString("price"))
    }

    @Test fun createReturnsTokenAndGrantAndRevokeAcceptsEmptyResponse() {
        val api = LedgerApi(LedgerApiTransport { method, path, body ->
            when ("$method $path") {
                "POST /api/v1/mcp/tokens" -> {
                    requireNotNull(body)
                    assertEquals(4, body.length())
                    assertEquals("Reader", body.getString("name"))
                    assertEquals("[2,5]", body.getJSONArray("ledger_ids").toString())
                    assertEquals("""["portfolio:read","trades:read"]""", body.getJSONArray("scopes").toString())
                    assertEquals(30, body.get("expires_days"))
                    """{"token":"once","grant":{"id":7}}""".encodeToByteArray()
                }
                "DELETE /api/v1/mcp/tokens/7" -> {
                    assertNull(body)
                    byteArrayOf()
                }
                else -> error("$method $path")
            }
        })
        val result = api.createMcpToken(" Reader ", listOf(2, 5), listOf("portfolio:read", "trades:read"), 30)
        assertEquals("once", result.getString("token"))
        assertEquals(7, result.getJSONObject("grant").getInt("id"))
        api.revokeMcpToken(7)
    }

    @Test fun draftDecisionsSendEmptyObjects() {
        val paths = mutableListOf<String>()
        val api = LedgerApi(LedgerApiTransport { method, path, body ->
            assertEquals("POST", method)
            assertEquals("{}", body.toString())
            paths.add(path)
            "{}".encodeToByteArray()
        })
        api.resolveMcpDraft(8, true)
        api.resolveMcpDraft(9, false)
        assertEquals(listOf("/api/v1/mcp/drafts/8/confirm", "/api/v1/mcp/drafts/9/reject"), paths)
    }
}
