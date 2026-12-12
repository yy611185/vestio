package com.example.myapplication.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.KeyboardType
import com.example.myapplication.data.*

@Composable
internal fun SecurityCard(
    repository: RemoteLedgerRepository, 
    operation: LedgerOperation, ready: Boolean, notify: (String) -> Unit,
    onError: (Exception, (String) -> Unit) -> Unit, onExpired: () -> Unit
) {
    var devices by remember { mutableStateOf<List<LoginDevice>?>(null) }


    var password by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }

    val failure: (Exception) -> Unit = { onError(it, notify) }
    LedgerCard {
        SectionTitle("账户与安全")
        LedgerTextButton(enabled = ready, onClick = {
            operation.run({
                repository.devices()
            }, { devices = it }, failure)
        }) { Text(if (devices == null) "管理登录设备" else "刷新安全信息") }
        devices?.let { rows ->
            rows.forEach { d ->
                Meta((if (d.current) "当前设备" else "其他设备") + " · " +
                    d.createdAt.take(16).replace('T', ' ') + " UTC · " + d.device)
                if (!d.current) LedgerTextButton(enabled = ready, onClick = {
                    operation.run({ repository.endSessions(d.id) }, {
                        devices = rows.filterNot { it.id == d.id }
                        notify("已注销该设备")
                    }, failure)
                }) { Text("注销该设备") }
            }
            LedgerTextButton(enabled = ready, onClick = { confirmAll = true }) { Text("注销全部设备") }
            LedgerTextButton(enabled = ready, onClick = { password = !password }) {
                Text(if (password) "取消修改密码" else "修改密码")
            }
            if (password) {
                var old by remember { mutableStateOf("") }
                var next by remember { mutableStateOf("") }
                var repeat by remember { mutableStateOf("") }
                InputField("当前密码", old, { old = it }, KeyboardType.Password, true)
                InputField("新密码（8–128 位，含小写字母和数字）", next, { next = it }, KeyboardType.Password, true)
                InputField("确认新密码", repeat, { repeat = it }, KeyboardType.Password, true)
                if (repeat.isNotEmpty() && repeat != next) Meta("两次输入的新密码不一致")
                PrimaryButton(enabled = ready && old.isNotEmpty() && next.isNotBlank() && repeat == next, onClick = {
                    val previous = old
                    val replacement = next
                    operation.run({ repository.changePassword(previous, replacement) }, { onExpired() }, failure)
                }) { Text("修改密码并注销全部设备") }
            }
        }
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false }, title = { Text("注销所有设备，包括本机？") },
        confirmButton = {
            LedgerTextButton(enabled = ready, onClick = {
                confirmAll = false
                operation.run({ repository.endSessions(null) }, { onExpired() }, failure)
            }) { Text("确定注销") }
        }, dismissButton = { LedgerTextButton(onClick = { confirmAll = false }) { Text("取消") } }
    )
}

@Composable
internal fun InviteTools(repository: RemoteLedgerRepository, context: LedgerContext, operation: LedgerOperation,
    ready: Boolean, notify: (String) -> Unit, onError: (Exception, (String) -> Unit) -> Unit) {
    var invites by remember { mutableStateOf<List<PendingInvite>?>(null) }
    val failure: (Exception) -> Unit = { onError(it, notify) }
    LedgerCard {
        LedgerTextButton(enabled = ready, onClick = {
            operation.run({ repository.pendingInvites(context) }, { invites = it }, failure)
        }) { Text("查询未使用的邀请") }
        invites?.let { entries ->
                if (entries.isEmpty()) Meta("暂无有效邀请")
                entries.forEach { item ->
                    Meta(item.expires.take(16).replace('T', ' ') + " UTC 到期")
                    LedgerTextButton(enabled = ready, onClick = {
                        operation.run({ repository.cancelInvite(context, item.id) }, {
                            invites = entries.filterNot { it.id == item.id }
                            notify("邀请已撤销")
                        }, failure)
                    }) { Text("撤销邀请") }
                }

        }
    }
}
