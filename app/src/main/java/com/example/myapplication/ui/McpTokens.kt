package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.example.myapplication.data.LedgerContext
import org.json.JSONObject

private val tokenPermissions = linkedMapOf(
    "portfolio:read" to "持仓与估值", "analysis:read" to "收益分析",
    "trades:read" to "交易流水", "family:read" to "家庭汇总",
    "trades:write" to "提交待确认交易草稿"
)

@Composable
internal fun McpTokens(
    ledgers: List<LedgerContext>, grants: List<JSONObject>?, busy: Boolean,
    secret: JSONObject?, onCloseSecret: () -> Unit,
    onCreate: (String, List<Int>, List<String>, Int) -> Unit, onRevoke: (Int) -> Unit
) {
    var creating by remember(secret) { mutableStateOf(false) }
    var revokeId by remember { mutableStateOf<Int?>(null) }
    LedgerCard {
        SectionTitle("访问令牌")
        Meta("为每个客户端单独创建令牌，默认只读。")
        when {
            secret != null -> {
                SectionTitle("「${secret.getJSONObject("grant").getString("name")}」令牌仅显示一次")
                Meta("请立即保存。离开此页或关闭后无法再次查看。")
                val token = secret.getString("token")
                Text(token, fontFamily = FontFamily.Monospace)
                McpCopy("复制令牌", token, sensitive = true)
                PrimaryButton(onClick = onCloseSecret) { Text("已保存，关闭") }
            }
            creating -> TokenForm(ledgers, busy, onCreate) { creating = false }
            else -> PrimaryButton(enabled = !busy && ledgers.isNotEmpty(), onClick = { creating = true }) {
                Text("创建令牌")
            }
        }
    }
    LedgerCard {
        SectionTitle("授权列表")
        if (grants?.isEmpty() == true) Meta("尚未创建令牌")
        val names = ledgers.associate { it.ledgerId to it.displayName(ledgers) }
        grants.orEmpty().forEachIndexed { index, grant ->
            if (index > 0) HorizontalDivider()
            val id = grant.getInt("id")
            val name = grant.getString("name")
            val expires = grant.getString("expires_at")
            val revoked = !grant.isNull("revoked_at")
            val status = when {
                revoked -> "已撤销"
                tokenExpired(expires) -> "已过期"
                else -> "有效"
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Meta(status)
                if (status == "有效") {
                    LedgerTextButton(enabled = !busy, onClick = { revokeId = id }) {
                        Text("撤销", color = MaterialTheme.colorScheme.error)
                    }
                    if (revokeId == id) AlertDialog(
                        modifier = bentoDialogRim(), containerColor = bentoDialogSurface(),
                        onDismissRequest = { revokeId = null }, title = { Text("撤销访问令牌？") },
                        text = { Text("使用「$name」的客户端将立即失去访问权限。") },
                        confirmButton = {
                            LedgerTextButton(enabled = !busy, onClick = {
                                revokeId = null
                                onRevoke(id)
                            }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
                        },
                        dismissButton = { LedgerTextButton(onClick = { revokeId = null }) { Text("取消") } }
                    )
                }
            }
            val ids = grant.getJSONArray("ledger_ids")
            val scopes = grant.getJSONArray("scopes")
            Meta((0 until ids.length()).joinToString("、") {
                val ledger = ids.getInt(it)
                names[ledger] ?: "账本 #$ledger"
            })
            Meta((0 until scopes.length()).joinToString("、") {
                val scope = scopes.getString(it)
                tokenPermissions[scope] ?: scope
            })
            val end = if (revoked) mcpTime(grant.getString("revoked_at")) + " 撤销" else mcpTime(expires) + " 到期"
            val last = if (grant.isNull("last_used_at")) "从未使用" else "最近使用 " + mcpTime(grant.getString("last_used_at"))
            Meta("$end · $last")
        }
    }
}

private fun tokenExpiry(value: String): Long? {
    val date = value.replace(Regex("\\.\\d+"), "").replace(Regex("Z$"), "+0000")
        .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
    val parser = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.US)
    return runCatching { parser.parse(date)?.time }.getOrNull()
}

@Composable
private fun tokenExpired(value: String): Boolean {
    val expiry = remember(value) { tokenExpiry(value) } ?: return false
    return key(expiry) {
        val expired by produceState(expiry <= System.currentTimeMillis()) {
            while (!this.value) {
                val remaining = expiry - System.currentTimeMillis()
                if (remaining <= 0) this.value = true else delay(remaining)
            }
        }
        expired
    }
}

@Composable
private fun TokenForm(
    ledgers: List<LedgerContext>, busy: Boolean,
    onCreate: (String, List<Int>, List<String>, Int) -> Unit, onCancel: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("30") }
    var selected by remember(ledgers) { mutableStateOf(emptyList<Int>()) }
    var scopes by remember(ledgers) { mutableStateOf(listOf("portfolio:read")) }
    val owners = ledgers.filter { it.role == "owner" }.mapNotNull { it.ledgerId }
    val writing = "trades:write" in scopes
    fun allowed(scope: String, values: List<String>) = when (scope) {
        "family:read" -> "portfolio:read" in values || "analysis:read" in values
        "trades:write" -> "portfolio:read" in values && "trades:read" in values &&
            owners.isNotEmpty() && selected.all { it in owners }
        else -> true
    }

    InputField("令牌名称（例如 Hermes）", name, { if (!busy && it.length <= 80) name = it })
    InputField("有效天数（1–365）", days, {
        if (!busy && it.all { ch -> ch in '0'..'9' }) days = it
    }, KeyboardType.Number)
    val duration = days.toIntOrNull()
    if (duration == null || duration !in 1..365) Meta("请输入 1 到 365 的整数", MaterialTheme.colorScheme.error)
    SectionTitle("允许访问的账本（至少一个）")
    for (ledger in ledgers) {
        val id = ledger.ledgerId ?: continue
        val label = ledger.displayName(ledgers) + if (ledger.role == "viewer") "（共享）" else ""
        TokenOption(label, id in selected, !busy && (!writing || id in owners)) {
            selected = if (it) selected + id else selected - id
        }
    }
    SectionTitle("访问权限")
    tokenPermissions.forEach { (scope, label) ->
        TokenOption(label, scope in scopes, !busy && allowed(scope, scopes)) { checked ->
            val next = if (checked) scopes + scope else scopes - scope
            scopes = next.filter { allowed(it, next) }
        }
    }
    Meta("所有令牌都能列出所选账本及其账户。家庭汇总仅包含所选账本，需同时授权持仓或分析。")
    Meta("高级分析与报告需勾选「持仓与估值」和「收益分析」。提交草稿仅限本人账本，需勾选「持仓与估值」和「交易流水」。")
    PrimaryButton(
        enabled = !busy && name.isNotBlank() && duration != null && duration in 1..365 &&
            selected.isNotEmpty() && scopes.isNotEmpty() && scopes.all { allowed(it, scopes) },
        onClick = { if (duration != null) onCreate(name.trim(), selected, scopes, duration) }
    ) { Text(if (busy) "创建中…" else if (writing) "生成可提交草稿的令牌" else "生成只读令牌") }
    LedgerTextButton(enabled = !busy, onClick = onCancel) { Text("取消") }
}

@Composable
private fun TokenOption(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled, Role.Checkbox, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(label, color = LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.38f))
    }
}
