package com.example.myapplication.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.KeyboardType
import com.example.myapplication.data.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun SecurityCard(
    repository: RemoteLedgerRepository,
    operation: LedgerOperation, ready: Boolean, notify: (String) -> Unit,
    onError: (Exception, (String) -> Unit) -> Unit, onExpired: (String?) -> Unit
) {
    var devices by remember { mutableStateOf<List<LoginDevice>?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var password by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    var confirmDevice by remember { mutableStateOf<LoginDevice?>(null) }

    val failure: (Exception) -> Unit = { onError(it, notify) }
    var deviceError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, refreshTick) {
        deviceError = null
        devices = null
        try { devices = ledgerIo { repository.devices() } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { onError(e) { deviceError = it } }
    }
    LedgerCard {
        SectionTitle("账户与安全")
        if (deviceError != null) {
            StatusBanner(deviceError.orEmpty(), warn = true)
            LedgerTextButton(enabled = ready, onClick = { refreshTick++ }) { Text("重试读取登录设备") }
        } else if (devices == null) Meta("正在读取登录设备…")
        devices?.let { rows ->
            rows.forEach { d ->
                Meta((if (d.current) "当前设备" else "其他设备") + " · " +
                    formatLocalTime(d.createdAt) + " · " + d.device)
                if (!d.current) LedgerTextButton(enabled = ready, onClick = { confirmDevice = d }) {
                    Text("注销该设备", color = MaterialTheme.colorScheme.error)
                }
            }
            LedgerTextButton(enabled = ready, onClick = { refreshTick++ }) { Text("刷新登录设备") }
            LedgerTextButton(enabled = ready, onClick = { confirmAll = true }) {
                Text("注销全部设备", color = MaterialTheme.colorScheme.error)
            }
        }
        LedgerTextButton(enabled = ready, onClick = { password = !password }) {
            Text(if (password) "收起修改密码" else "修改密码")
        }
        if (password) {
            var old by remember { mutableStateOf("") }
            var next by remember { mutableStateOf("") }
            var repeat by remember { mutableStateOf("") }
            val trimmedNext = next.trim()
            val hasLen = trimmedNext.length in 8..128
            val hasLower = trimmedNext.any { it in 'a'..'z' }
            val hasDigit = trimmedNext.any { it in '0'..'9' }
            Meta("修改密码会注销全部设备，并撤销所有 MCP 令牌。")
            PasswordField("当前密码", old, { old = it })
            PasswordField("新密码（8–128 位，含小写字母和数字）", next, { next = it })
            Meta("${if (hasLen) "✓" else "·"} 至少 8 位   ${if (hasLower) "✓" else "·"} 含小写字母   ${if (hasDigit) "✓" else "·"} 含数字")
            PasswordField("确认新密码", repeat, { repeat = it })
            if (repeat.isNotEmpty() && repeat.trim() != trimmedNext) Meta("两次输入的新密码不一致", MaterialTheme.colorScheme.error)
            PrimaryButton(enabled = ready && old.trim().isNotEmpty() && hasLen && hasLower && hasDigit && repeat.trim() == trimmedNext, onClick = {
                val previous = old.trim()
                val replacement = trimmedNext
                operation.run({ repository.changePassword(previous, replacement) }, { onExpired("密码已更新，请使用新密码登录。") }, failure)
            }) { Text("修改密码并注销全部设备") }
        }
    }
    confirmDevice?.let { d ->
        AlertDialog(modifier = bentoDialogRim(), containerColor = bentoDialogSurface(),
            onDismissRequest = { confirmDevice = null }, title = { Text("注销该设备？") },
            text = { Text("该设备将被强制退出登录，需要重新输入密码。") },
            confirmButton = {
                LedgerTextButton(enabled = ready, onClick = {
                    val target = d
                    confirmDevice = null
                    operation.run({ repository.endSessions(target.id) }, {
                        devices = devices?.filterNot { it.id == target.id }
                        notify("已注销该设备")
                    }, failure)
                }) { Text("确认注销", color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { LedgerTextButton(onClick = { confirmDevice = null }) { Text("取消") } }
        )
    }
    if (confirmAll) AlertDialog(modifier = bentoDialogRim(), containerColor = bentoDialogSurface(),
        onDismissRequest = { confirmAll = false }, title = { Text("注销所有设备，包括本机？") },
        text = { Text("所有已登录的网页和手机端都会立即退出，本机也需要重新登录。") },
        confirmButton = {
            LedgerTextButton(enabled = ready, onClick = {
                confirmAll = false
                operation.run({ repository.endSessions(null) }, { onExpired("已注销所有设备，请重新登录。") }, failure)
            }) { Text("确定注销", color = MaterialTheme.colorScheme.error) }
        }, dismissButton = { LedgerTextButton(onClick = { confirmAll = false }) { Text("取消") } }
    )
}

@Composable
internal fun InviteTools(repository: RemoteLedgerRepository, context: LedgerContext, operation: LedgerOperation,
    ready: Boolean, notify: (String) -> Unit, onError: (Exception, (String) -> Unit) -> Unit, refreshTrigger: Int = 0) {
    var invites by remember { mutableStateOf<List<PendingInvite>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var cancelling by remember { mutableStateOf<PendingInvite?>(null) }
    val failure: (Exception) -> Unit = { onError(it, notify) }
    LaunchedEffect(repository, context.ledgerId, refreshTick, refreshTrigger) {
        loadError = null
        invites = null
        try { invites = ledgerIo { repository.pendingInvites(context) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { onError(e) { loadError = it } }
    }
    LedgerCard {
        SectionTitle("未使用的邀请")
        loadError?.let { StatusBanner(it, warn = true) }
        if (invites == null && loadError == null) Meta("正在读取有效邀请…")
        invites?.let { entries ->
            if (entries.isEmpty()) Meta("暂无有效邀请")
            entries.forEach { item ->
                Meta(formatLocalTime(item.expires) + " 到期")
                LedgerTextButton(enabled = ready, onClick = { cancelling = item }) {
                    Text("撤销邀请", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        LedgerTextButton(enabled = ready, onClick = { refreshTick++ }) { Text("刷新") }
    }
    cancelling?.let { item ->
        AlertDialog(modifier = bentoDialogRim(), containerColor = bentoDialogSurface(),
            onDismissRequest = { cancelling = null }, title = { Text("撤销这份邀请？") },
            text = { Text("撤销后该邀请码立即失效，家人将无法使用它加入账本。") },
            confirmButton = {
                LedgerTextButton(enabled = ready, onClick = {
                    val target = item
                    cancelling = null
                    operation.run({ repository.cancelInvite(context, target.id) }, {
                        invites = invites?.filterNot { it.id == target.id }
                        notify("邀请已撤销")
                    }, failure)
                }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { LedgerTextButton(onClick = { cancelling = null }) { Text("取消") } }
        )
    }
}
