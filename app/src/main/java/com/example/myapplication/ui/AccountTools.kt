package com.example.myapplication.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.example.myapplication.data.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun AccountTools(api: LedgerApi, context: LedgerContext, contexts: List<LedgerContext>,
    accounts: List<Account>, operation: LedgerOperation, ready: Boolean, notify: (String) -> Unit,
    onError: (Exception, (String) -> Unit) -> Unit, changed: () -> Unit) {
    val failure: (Exception) -> Unit = { onError(it, notify) }
    var archived by remember { mutableStateOf<List<LedgerContext>?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var selected by remember(accounts) { mutableStateOf<Account?>(null) }
    var confirm by remember { mutableStateOf<Triple<String, Boolean, () -> Unit>?>(null) }
    LaunchedEffect(api, refreshTick) {
        try { archived = ledgerIo { api.archived() } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure(e) }
    }
    LedgerCard {
        if (context.permits(LedgerAction.Record)) {
            val book = requireNotNull(context.ledgerId)
            val source = selected
            val subject = if (source == null) "账本" else "账户"
            val other = if (source == null) contexts.filter { it.ledgerId != book && it.role == "owner" }
                .associate { requireNotNull(it.ledgerId) to it.name }
            else accounts.filter { it.id != source.id && !it.archived }.associate { it.id to (it.platform + " · " + it.name) }
            var target by remember(source) { mutableStateOf<Int?>(null) }
            var name by remember(source, context) { mutableStateOf(source?.name ?: context.name) }
            var platform by remember(source) { mutableStateOf(source?.platform.orEmpty()) }
            DropdownField("管理对象", listOf(0) + accounts.map { it.id }, source?.id ?: 0, { id ->
                accounts.find { it.id == id }?.let {
                    "${it.platform} · ${it.name} #$id" + if (it.archived) "（已归档）" else ""
                } ?: "当前账本 · ${context.name}"
            }, { id -> selected = accounts.find { it.id == id } })
            if (source != null) InputField("平台", platform, { platform = it })
            InputField(subject + "名称", name, { name = it })
            fun run(action: String) {
                val nextName = name.trim()
                val nextPlatform = platform.trim()
                val to = if (action == "merge") target else null
                operation.run({
                    if (source != null && action == "rename") api.updateAccount(book, source.id, nextName, nextPlatform)
                    else api.manage(book, source?.id, action, to, nextName.takeIf { action == "rename" })
                    Unit
                }, { selected = null; refreshTick++; changed(); notify("已更新" + subject) }, failure)
            }
            PrimaryButton(enabled = ready, onClick = { run("rename") }) { Text("保存" + subject) }
            if (other.isNotEmpty()) {
                DropdownField("合并至", other.keys.toList(), target, { other[it].orEmpty() }, { target = it })
                LedgerTextButton(enabled = ready && target != null, onClick = {
                    confirm = Triple("合并至「${other[target]}」后原$subject 将移除，持仓成本会重新计算。此操作无法撤销。", true) { run("merge") }
                }) { Text("合并" + subject, color = MaterialTheme.colorScheme.error) }
            }
            if (source?.archived == true) LedgerTextButton(enabled = ready, onClick = { run("restore") }) { Text("恢复账户") }
            else LedgerTextButton(enabled = ready, onClick = {
                confirm = Triple(if (source == null) "归档后将撤销全部共享与邀请，并移出家庭汇总。之后可随时恢复。" else "归档后不能新增交易，资产仍计入总览。之后可随时恢复。", false) { run("archive") }
            }) { Text("归档" + subject) }
            LedgerTextButton(enabled = ready, onClick = {
                confirm = Triple("永久删除空$subject 后无法恢复。", true) { run("delete") }
            }) { Text("删除空" + subject, color = MaterialTheme.colorScheme.error) }
        }
        archived?.takeIf { it.isNotEmpty() }?.let { books ->
            SectionTitle("已归档账本")
            books.forEach { book ->
                LedgerTextButton(enabled = ready, onClick = {
                    operation.run({ api.manage(requireNotNull(book.ledgerId), null, "restore") },
                        { refreshTick++; changed(); notify("账本已恢复") }, failure)
                }) { Text("恢复账本 · ${book.name}") }
            }
        }
    }
    confirm?.let { (message, danger, action) ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认操作") }, text = { Text(message) },
            confirmButton = {
                LedgerTextButton(onClick = { confirm = null; action() }) {
                    Text("确认", color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer)
                }
            },
            dismissButton = { LedgerTextButton(onClick = { confirm = null }) { Text("取消") } })
    }
}

@Composable
internal fun StatusTools(api: LedgerApi, context: LedgerContext, group: String, operation: LedgerOperation,
    ready: Boolean, notify: (String) -> Unit, onError: (Exception, (String) -> Unit) -> Unit) {
    var rows by remember { mutableStateOf<List<String>?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val system = group == "系统状态"
    LaunchedEffect(api, context.ledgerId, group, refreshTick) {
        try {
            rows = ledgerIo {
                if (!system) api.events(if (group == "登录与安全") null else context.ledgerId)
                else {
                    val data = api.status()
                    mapOf("market" to "定时估值", "backup" to "数据库备份", "offsite" to "异地加密备份", "drill" to "恢复演练").map { (k,v) ->
                        val service = data.getJSONObject(k)
                        v + " · " + if (service.isNull("last_success")) "暂无记录"
                        else (if (service.getBoolean("ok")) "正常 " else "超时 ") + service.getString("last_success").take(16) + " UTC"
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e, notify)
        }
    }
    LedgerCard {
        SectionTitle(if (system) "服务运行状态" else "最近操作记录")
        if (rows == null) Meta("正在读取…")
        else if (rows!!.isEmpty()) Meta("暂无记录")
        else rows!!.forEach { Meta(it) }
        LedgerTextButton(enabled = ready, onClick = { refreshTick++ }) { Text("刷新") }
    }
}
