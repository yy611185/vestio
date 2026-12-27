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
    onError: (Exception, (String) -> Unit) -> Unit, changed: () -> Unit,
    onSelectLedger: (Int?) -> Unit = {}) {
    val failure: (Exception) -> Unit = { onError(it, notify) }
    var archived by remember { mutableStateOf<List<LedgerContext>?>(null) }
    var archivedError by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var selected by remember(accounts) { mutableStateOf<Account?>(null) }
    var confirm by remember { mutableStateOf<Triple<String, Boolean, () -> Unit>?>(null) }
    LaunchedEffect(api, refreshTick) {
        archivedError = null
        try { archived = ledgerIo { api.archived() } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { onError(e) { archivedError = it } }
    }
    LedgerCard {
        SectionTitle("账本与账户管理")
        if (context.permits(LedgerAction.Record)) {
            val book = requireNotNull(context.ledgerId)
            val source = selected
            val subject = if (source == null) "账本" else "账户"
            val origin = source?.let { "${accountLabel(it.platform, it.name)} #${it.id}" } ?: "${context.name} #$book"
            val other = if (source == null) contexts.filter { it.ledgerId != book && it.role == "owner" }
                .associate { requireNotNull(it.ledgerId) to "${it.name} #${it.ledgerId}" }
            else accounts.filter { it.id != source.id && !it.archived }.associate { it.id to "${accountLabel(it.platform, it.name)} #${it.id}" }
            var target by remember(source) { mutableStateOf<Int?>(null) }
            var name by remember(source, context) { mutableStateOf(source?.name ?: context.name) }
            var platform by remember(source) { mutableStateOf(source?.platform.orEmpty()) }
            DropdownField("管理对象", listOf(0) + accounts.map { it.id }, source?.id ?: 0, { id ->
                accounts.find { it.id == id }?.let {
                    "${it.platform} · ${it.name} #$id" + if (it.archived) "（已归档）" else ""
                } ?: "当前账本 · ${context.name} #$book"
            }, { id -> selected = accounts.find { it.id == id } })
            if (source != null) InputField("平台", platform, { platform = it })
            InputField(subject + "名称", name, { name = it })
            fun run(action: String, to: Int? = null) {
                val nextName = name.trim()
                val nextPlatform = platform.trim()
                operation.run({
                    if (source != null && action == "rename") api.updateAccount(book, source.id, nextName, nextPlatform)
                    else api.manage(book, source?.id, action, to, nextName.takeIf { action == "rename" })
                    Unit
                }, {
                    if (source == null && action in listOf("archive", "merge", "delete")) {
                        val nextLedgerId = if (action == "merge") to else other.keys.firstOrNull()
                        onSelectLedger(nextLedgerId)
                    }
                    selected = null
                    refreshTick++
                    changed()
                    notify("已更新" + subject)
                }, failure)
            }
            PrimaryButton(enabled = ready, onClick = { run("rename") }) { Text("保存" + subject) }
            if (other.isNotEmpty()) {
                DropdownField("合并至", other.keys.toList(), target, { other[it].orEmpty() }, { target = it })
                LedgerTextButton(enabled = ready && target?.let(other::containsKey) == true, onClick = {
                    val destination = target ?: return@LedgerTextButton
                    val impact = if (source == null) "将迁移 ${accounts.size} 个账户并撤销原账本的共享与邀请。"
                        else "将合并两个账户的历史流水并重新计算持仓成本。"
                    confirm = Triple("将「$origin」合并至「${other.getValue(destination)}」。$impact 原$subject 将移除，此操作无法撤销。", true) {
                        run("merge", destination)
                    }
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
        archivedError?.let {
            StatusBanner(it, warn = true)
            LedgerTextButton(enabled = ready, onClick = { refreshTick++ }) { Text("重试读取已归档账本") }
        }
        archived?.takeIf { it.isNotEmpty() }?.let { books ->
            SectionTitle("已归档账本")
            books.forEach { book ->
                LedgerTextButton(enabled = ready, onClick = {
                    operation.run({ api.manage(requireNotNull(book.ledgerId), null, "restore") },
                        { refreshTick++; changed(); notify("账本已恢复") }, failure)
                }) { Text("恢复账本 · ${book.name} #${book.ledgerId}") }
            }
        }
    }
    confirm?.let { (message, danger, action) ->
        AlertDialog(modifier = bentoDialogRim(), containerColor = bentoDialogSurface(), onDismissRequest = { confirm = null }, title = { Text("确认操作") }, text = { Text(message) },
            confirmButton = {
                LedgerTextButton(enabled = ready, onClick = { confirm = null; action() }) {
                    Text("确认", color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer)
                }
            },
            dismissButton = { LedgerTextButton(onClick = { confirm = null }) { Text("取消") } })
    }
}

internal enum class StatusScope { AuthEvents, LedgerEvents, SystemServices }

internal const val STATUS_PREVIEW_LIMIT = 5

internal fun visibleStatusRows(rows: List<String>, scope: StatusScope, expanded: Boolean): List<String> =
    if (scope == StatusScope.SystemServices || expanded || rows.size <= STATUS_PREVIEW_LIMIT) rows
    else rows.take(STATUS_PREVIEW_LIMIT)

@Composable
internal fun StatusTools(
    api: LedgerApi, context: LedgerContext, scope: StatusScope,
    ready: Boolean, onError: (Exception, (String) -> Unit) -> Unit
) {
    var rows by remember { mutableStateOf<List<String>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val ledgerKey = if (scope == StatusScope.LedgerEvents) context.ledgerId else null
    LaunchedEffect(api, ledgerKey, scope, refreshTick) {
        loadError = null
        rows = null
        try {
            rows = ledgerIo {
                when (scope) {
                    StatusScope.AuthEvents -> api.events(null)
                    StatusScope.LedgerEvents -> api.events(context.ledgerId)
                    StatusScope.SystemServices -> {
                        val data = api.status()
                        mapOf("market" to "定时估值", "backup" to "数据库备份", "offsite" to "异地加密备份", "drill" to "恢复演练").map { (k, v) ->
                            val service = data.getJSONObject(k)
                            v + " · " + if (service.isNull("last_success")) "暂无记录"
                            else (if (service.getBoolean("ok")) "正常 " else "超时 ") + formatLocalTime(service.getString("last_success"))
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e) { loadError = it }
        }
    }
    LedgerCard {
        SectionTitle(when (scope) {
            StatusScope.AuthEvents -> "登录与安全记录"
            StatusScope.LedgerEvents -> "账本操作记录"
            StatusScope.SystemServices -> "服务运行状态"
        })
        loadError?.let { StatusBanner(it, warn = true) }
        val loaded = rows
        if (loaded == null && loadError == null) Meta("正在读取…")
        else if (loaded?.isEmpty() == true) Meta("暂无记录")
        else if (loaded != null) {
            visibleStatusRows(loaded, scope, expanded).forEach { Meta(it) }
            if (scope != StatusScope.SystemServices && loaded.size > STATUS_PREVIEW_LIMIT) {
                LedgerTextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起记录" else "展开全部（共 ${loaded.size} 条）")
                }
            }
        }
        LedgerTextButton(enabled = ready, onClick = { refreshTick++ }) { Text("刷新") }
    }
}
