package com.example.myapplication

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.myapplication.data.LedgerApi
import com.example.myapplication.ui.McpSettings
import com.example.myapplication.ui.rememberLedgerOperation
import com.example.myapplication.data.LedgerContext
import com.example.myapplication.ui.McpDrafts
import com.example.myapplication.ui.McpTokens
import com.example.myapplication.ui.theme.MyApplicationTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class McpSettingsTest {
    @get:Rule val compose = createComposeRule()

    private fun click(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()

    @Test fun sharedLedgerAndScopeDependenciesRestrictWriting() {
        val ledgers = listOf(LedgerContext("本人", 1, "owner"), LedgerContext("家人", 2, "viewer"))
        compose.setContent {
            MyApplicationTheme {
                var secret by remember { mutableStateOf<JSONObject?>(null) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    McpTokens(ledgers, emptyList(), false, secret, { secret = null }, { name, ids, scopes, days ->
                        assertEquals(listOf(1), ids)
                        assertEquals(30, days)
                        assertTrue("trades:write" in scopes)
                        secret = JSONObject().put("token", "one-time").put("grant", JSONObject().put("name", name))
                    }, {})
                }
            }
        }
        click("创建令牌")
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Hermes")
        click("本人")
        val write = compose.onNodeWithText("提交待确认交易草稿")
        write.assertIsNotEnabled()
        click("交易流水")
        click("家人（共享）")
        write.assertIsNotEnabled()
        click("家人（共享）")
        write.performScrollTo().performClick()
        compose.onNodeWithText("家人（共享）").assertIsNotEnabled()
        click("持仓与估值")
        write.assertIsOff().assertIsNotEnabled()
        click("持仓与估值")
        write.performScrollTo().performClick()
        click("生成可提交草稿的令牌")
        compose.onNodeWithText("one-time").assertExists()
        click("已保存，关闭")
        compose.onNodeWithText("one-time").assertDoesNotExist()
    }

    @Test fun revocationRequiresConfirmationAndRefreshesGrantAndLog() {
        val revoked = java.util.concurrent.atomic.AtomicBoolean(false)
        val api = LedgerApi { method, path, _ ->
            when ("$method $path") {
                "GET /api/v1/mcp/tokens" -> {
                    val stamp = if (revoked.get()) "\"2026-01-01T00:00:00Z\"" else "null"
                    """[{"id":42,"name":"Hermes","ledger_ids":[1],"scopes":["portfolio:read"],
                        "expires_at":"2099-01-01T00:00:00Z","revoked_at":$stamp}]"""
                }
                "GET /api/v1/mcp/drafts" -> "[]"
                "GET /api/v1/mcp/logs" ->
                    """[{"name":"Hermes","tool":"list_trades","created_at":"2026-01-01T00:00:00Z","status":403}]"""
                "DELETE /api/v1/mcp/tokens/42" -> {
                    revoked.set(true)
                    ""
                }
                else -> error(path)
            }.encodeToByteArray()
        }
        compose.setContent {
            MyApplicationTheme {
                val operation = rememberLedgerOperation()
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    McpSettings(api, listOf(LedgerContext("本人", 1, "owner")), false, operation,
                        !operation.busy, { error, _ -> throw error }, {}, {})
                }
            }
        }
        fun waitFor(label: String) = compose.waitUntil(5000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor("撤销")
        click("撤销")
        compose.onNodeWithText("取消").performClick()
        assertFalse(revoked.get())
        click("撤销")
        compose.onNodeWithText("确认撤销").performClick()
        waitFor("已撤销")
        assertTrue(revoked.get())
        compose.onNodeWithText("最近访问记录", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("HTTP 403", substring = true).assertExists()
    }

    @Test fun draftRequiresReviewAndExplicitDecision() {
        val draft = JSONObject("""{"id":7,"token_id":2,"token_name":"Hermes","currency":"USD",
            "ledger_name":"本人","ledger_id":1,"platform":"券商","account_name":"长期",
            "market":"NASDAQ","product_code":"AAPL","product_name":"苹果",
            "created_at":"2026-01-01T00:00:00Z","expires_at":"2026-01-01T00:15:00Z",
            "trade":{"date":"2026-01-01","account_id":3,"kind":"buy","quantity":"2","price":"10.123456789"}}""")
        var hidden by mutableStateOf(true)
        val decisions = mutableListOf<Pair<Int, Boolean>>()
        compose.setContent {
            MyApplicationTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    McpDrafts(listOf(draft), false, hidden) { id, confirm -> decisions.add(id to confirm) }
                }
            }
        }
        compose.onNodeWithText("确认新增").assertIsNotEnabled()
        compose.onNodeWithText("金额 20.246913578 USD").assertDoesNotExist()
        compose.runOnIdle { hidden = false }
        click("确认新增")
        compose.onAllNodesWithText("金额 20.246913578 USD").assertCountEquals(2)
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertTrue(decisions.isEmpty()) }
        click("拒绝")
        compose.onNodeWithText("确认拒绝").performClick()
        click("确认新增")
        compose.onNodeWithText("确认入账").performClick()
        compose.runOnIdle { assertEquals(listOf(7 to false, 7 to true), decisions) }
    }
}
