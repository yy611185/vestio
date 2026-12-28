package com.example.myapplication.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import com.example.myapplication.data.LedgerApi
import com.example.myapplication.data.LedgerContext
import com.example.myapplication.data.ledgerIo
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal fun mcpTime(value: String) = formatLocalTime(value)

private class McpList {
    var rows by mutableStateOf<List<JSONObject>?>(null)
    var error by mutableStateOf<String?>(null)

    @Composable
    fun Status() {
        val failure = error
        if (failure != null) StatusBanner(failure, warn = true)
        else if (rows == null) Meta("正在加载…")
    }
}

@Composable
private fun mcpList(
    version: Int, onError: (Exception, (String) -> Unit) -> Unit, fetch: () -> List<JSONObject>
): McpList {
    val result = remember(version) { McpList() }
    LaunchedEffect(result) {
        try {
            result.rows = ledgerIo(fetch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e) { result.error = it }
        }
    }
    return result
}

@Composable
internal fun McpSettings(
    api: LedgerApi, contexts: List<LedgerContext>, hidden: Boolean, operation: LedgerOperation,
    ready: Boolean, onError: (Exception, (String) -> Unit) -> Unit, notify: (String) -> Unit,
    onConfirmed: () -> Unit
) {
    var version by remember { mutableIntStateOf(0) }
    // Never persist a one-time credential in saved instance state.
    var secret by remember { mutableStateOf<JSONObject?>(null) }
    val drafts = mcpList(version, onError, api::mcpDrafts)
    val grants = mcpList(version, onError, api::mcpTokens)
    val logs = mcpList(version, onError, api::mcpLogs)
    val failure: (Exception) -> Unit = {
        onError(it, notify)
        version++
    }
    LedgerCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            SectionTitle("待确认交易")
            LedgerTextButton(enabled = ready, onClick = { version++ }) { Text("刷新草稿") }
        }
        drafts.Status()
        drafts.rows?.let { rows ->
            McpDrafts(rows, !ready, hidden) { id, confirm ->
                operation.run({ api.resolveMcpDraft(id, confirm) }, {
                    version++
                    notify("草稿 #$id " + if (confirm) "已入账" else "已拒绝")
                    if (confirm) onConfirmed()
                }, failure)
            }
        }
    }
    grants.Status()
    McpTokens(
        contexts.filter { it.ledgerId != null }, grants.rows, !ready || grants.rows == null,
        secret, onCloseSecret = { secret = null },
        onCreate = { name, ids, scopes, days ->
            operation.run({ api.createMcpToken(name, ids, scopes, days) }, {
                secret = it
                version++
            }, failure)
        },
        onRevoke = { id ->
            operation.run({ api.revokeMcpToken(id) }, {
                if (secret?.getJSONObject("grant")?.getInt("id") == id) secret = null
                version++
                notify("已撤销访问令牌")
            }, failure)
        }
    )
    LedgerTextButton(enabled = ready, onClick = { version++ }) { Text("刷新列表和记录") }
    api.serverOrigin?.let { McpGuide(it, notify) }
    LedgerCard {
        McpDisclosure("最近访问记录（最多 100 条）") {
            logs.Status()
            logs.rows?.let { rows ->
                if (rows.isEmpty()) Meta("暂无访问记录")
                rows.forEach { log ->
                    BentoDivider()
                    Text("${log.getString("name")} · ${log.getString("tool")}", style = MaterialTheme.typography.bodyMedium)
                    Meta("${mcpTime(log.getString("created_at"))} · HTTP ${log.getInt("status")}")
                }
            }
        }
    }
}

@Composable
private fun McpDisclosure(title: String, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    LedgerTextButton(onClick = { open = !open }) { Text(title + if (open) " ▴" else " ▾") }
    if (open) content()
}

@Composable
internal fun McpCopy(label: String, value: String, sensitive: Boolean = false) {
    val context = LocalContext.current
    LedgerTextButton(onClick = {
        val clip = ClipData.newPlainText(label, value)
        if (sensitive) clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        try {
            clipboard.setPrimaryClip(clip)
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, "无法写入剪贴板", Toast.LENGTH_SHORT).show()
        }
    }) { Text(label) }
}

@Composable
private fun McpGuide(origin: String, notify: (String) -> Unit) {
    val uri = LocalUriHandler.current
    val endpoint = "$origin/mcp"
    val yaml = """
        mcp_servers:
          vestio:
            url: "$endpoint"
            headers:
              Authorization: "Bearer ${'$'}{VESTIO_MCP_TOKEN}"
    """.trimIndent()
    val muse = "请根据 $origin/vestio-muse.json 的 OpenAPI 定义创建 Vestio 连接器。" +
        "通过安全凭据输入框向我索取令牌，使用 HTTP Bearer 认证。仅访问我指定的账本，保留币种、估值日期和缺失值。" +
        "仅在我明确要求新增交易时提交草稿，重试复用原 request_id，提醒我到维序的“设置 → AI 与 MCP”确认入账。"
    LedgerCard {
        SectionTitle("接入客户端")
        Text(endpoint, fontFamily = FontFamily.Monospace)
        McpCopy("复制 MCP 地址", endpoint)
        LedgerTextButton(onClick = {
            try { uri.openUri("$origin/mcp-guide.html") }
            catch (_: IllegalArgumentException) { notify("无法打开教程，请检查浏览器设置") }
        }) { Text("查看 Hermes 和 Muse 接入教程 ↗") }
        McpDisclosure("Hermes 配置") {
            Meta("将令牌保存到 Hermes 的环境变量 VESTIO_MCP_TOKEN，在 config.yaml 中合并以下配置并重启 Hermes。")
            Text(yaml, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            McpCopy("复制 YAML", yaml)
        }
        McpDisclosure("Meta Muse 与其他客户端") {
            Meta("如果 Muse 支持自定义 API 连接器，可发送以下指令。仅在安全凭据栏输入令牌，请勿粘贴到对话中。")
            Text(muse, style = MaterialTheme.typography.bodyMedium)
            McpCopy("复制 Muse 指令", muse)
            Meta("远程 MCP 客户端可使用上方地址，选择 Streamable HTTP 和 Bearer 认证。直接调用 REST 时使用以下地址和请求头。")
            Text("POST $origin/api/v1/mcp/query/{tool}\nAuthorization: Bearer <令牌>",
                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
