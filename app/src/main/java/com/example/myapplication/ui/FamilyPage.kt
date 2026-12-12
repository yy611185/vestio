package com.example.myapplication.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import java.io.File
import android.content.Intent
import android.net.Uri

@Composable
internal fun SettingsPage(
    repository: LedgerRepository, context: LedgerContext, contexts: List<LedgerContext>,
    accounts: List<Account>, grants: List<Grant>, dark: Boolean, redUp: Boolean, hidden: Boolean,
    onDark: (Boolean) -> Unit, onRedUp: (Boolean) -> Unit, onHidden: (Boolean) -> Unit,
    onSwitch: (LedgerContext) -> Unit, owner: LedgerContext?, onChange: () -> Unit,
    notify: (String) -> Unit, operation: LedgerOperation, ready: Boolean,
    onError: (Exception, (String) -> Unit) -> Unit, modeLabel: String, onConnection: () -> Unit, onExpired: () -> Unit, onRestoreAlerts: () -> Unit,
    onCreateLedger: () -> Unit, onAddAccount: () -> Unit, onAddProduct: () -> Unit, onRedeem: () -> Unit
) {
    var invite by remember { mutableStateOf<Invite?>(null) }
    var revoke by remember { mutableStateOf<Grant?>(null) }
    val canInvite = context.permits(LedgerAction.Invite)

    val groupDefs = listOf(
        "显示与隐私" to VestioIcon.Eye,
        "登录与安全" to VestioIcon.Shield,
        "账本与账户" to VestioIcon.Landmark,
        "家庭共享" to VestioIcon.Users,
        "数据与导出" to VestioIcon.Spreadsheet,
        "系统状态" to VestioIcon.Activity
    )
    val groups = groupDefs.map { it.first }
    var group by rememberSaveable { mutableStateOf(groups.first()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("设置")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(groupDefs) { (title, icon) ->
                val selected = group == title
                FilterChip(
                    selected = selected,
                    onClick = { group = title },
                    leadingIcon = { AppIcon(icon, tier = IconTier.Sm) },
                    label = { Text(title) },
                    shape = MaterialTheme.shapes.extraSmall,
                    border = null,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                )
            }
        }
        AnimatedContent(
            targetState = group,
            transitionSpec = { fadeIn(VestioMotion.switch()) togetherWith fadeOut(VestioMotion.dismiss()) },
            label = "SettingsGroupContent"
        ) { activeGroup ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (activeGroup == "登录与安全") LedgerCard {
                    SectionTitle("数据源")
                    Meta(modeLabel)
                    LedgerTextButton(onClick = onConnection, enabled = !operation.busy) { Text("切换数据源") }
                }
                if (repository is RemoteLedgerRepository) key(context, activeGroup) {
                    if (activeGroup == "登录与安全") SecurityCard(repository, operation, ready, notify, onError, onExpired)
                    if (activeGroup == "账本与账户") AccountTools(repository.api, context, contexts, accounts, operation,
                        ready, notify, onError, onChange)
                    if (activeGroup == "家庭共享" && canInvite) InviteTools(repository, context, operation, ready, notify, onError)
                    if (activeGroup == "系统状态" || activeGroup == "登录与安全" || (activeGroup == "数据与导出" && canInvite))
                        StatusTools(repository.api, context, activeGroup, operation, ready, notify, onError)
                }
                if (activeGroup == "账本与账户" && context.permits(LedgerAction.Record)) LedgerCard {
                    SectionTitle("账本维护")
                    LedgerTextButton(onClick = onCreateLedger, enabled = ready) { Text("创建账本") }
                    LedgerTextButton(onClick = onAddAccount, enabled = ready) { Text("添加投资账户") }
                    LedgerTextButton(onClick = onAddProduct, enabled = ready) { Text("登记标的") }
                }
                if (activeGroup == "家庭共享") LedgerCard {
                    SectionTitle("我获授权的家人账本")
                    LedgerTextButton(onClick = onRedeem, enabled = ready) { Text("填写家人邀请码") }
                    val viewers = contexts.filter { it.ledgerId != null && it.role == "viewer" }
                    if (viewers.isEmpty()) Meta("暂无家人共享的账本")
                    viewers.forEach {
                        SectionTitle(it.name)
                        Meta("只读 · 已计入家庭总览")
                        LedgerTextButton(onClick = { onSwitch(it) }, enabled = it != context && !operation.busy) {
                            Text(if (it == context) "当前账本" else "切换查看")
                        }
                    }
                }
                if (activeGroup == "家庭共享" && canInvite) LedgerCard {
                    SectionTitle("我授权给家人的账本")
                    if (grants.isEmpty()) Meta("暂无已授权家人")
                    grants.forEach { grant ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("${grant.username} · 只读")
                            if (context.permits(LedgerAction.Revoke)) {
                                LedgerTextButton(onClick = { revoke = grant }, enabled = ready) { Text("撤销") }
                            }
                        }
                    }
                    PrimaryButton(enabled = ready, onClick = {
                        operation.run({ repository.invite(context) }, { invite = it }, { onError(it, notify) })
                    }) {
                        AppIcon(VestioIcon.Plus, tier = IconTier.Sm, strokeWidth = 2.1f)
                        Spacer(Modifier.width(4.dp))
                        Text("生成邀请码")
                    }
                }
                if (activeGroup == "数据与导出" && context.permits(LedgerAction.Export)) {
                    ExportCard(repository, context, accounts, operation, ready, onError, notify)
                } else if (activeGroup == "数据与导出") LedgerCard {
                    SectionTitle("共享与导出")
                    Meta("当前账本为只读。只有所有者可以管理共享授权与导出对账文件。")
                    owner?.let { LedgerTextButton(onClick = { onSwitch(it) }, enabled = !operation.busy) { Text("切回我的账本") } }
                }
                if (activeGroup == "显示与隐私") LedgerCard {
                    SectionTitle("显示偏好")
                    Preference("暗色模式", if (dark) "当前使用护眼暗色" else "当前使用浅色", dark, onDark)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Preference("红涨绿跌", if (redUp) "当前使用红涨绿跌" else "当前使用绿涨红跌", redUp, onRedUp)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Preference("隐藏金额", "在资产、核对、流水和表单中隐藏金额与份额", hidden, onHidden)
                    LedgerTextButton(onClick = onRestoreAlerts) { Text("恢复已忽略的估值提示") }
                }
            }
        }
    }
    val androidContext = LocalContext.current
    invite?.let {
        var copied by remember(it.invite) { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(copied) {
            if (copied) {
                kotlinx.coroutines.delay(1800)
                copied = false
            }
        }
        AlertDialog(onDismissRequest = { invite = null }, title = { Text("一次性邀请码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.foundation.text.selection.SelectionContainer { NumberText(it.invite) }
                    Meta("有效期至 ${it.expires.take(16).replace('T', ' ')}")
                    Meta(if (repository is DemoLedgerRepository) "演示邀请码用于体验生成流程。" else "邀请码只可使用一次。")
                }
            }, confirmButton = {
                PrimaryButton(onClick = {
                    val manager = androidContext.getSystemService(android.content.ClipboardManager::class.java)
                    manager?.setPrimaryClip(android.content.ClipData.newPlainText("invite", it.invite))
                    copied = manager != null
                }) {
                    androidx.compose.animation.Crossfade(copied, animationSpec = VestioMotion.micro(), label = "CopyInvite") { done ->
                        Text(if (done) "✓ 已复制" else "复制邀请码")
                    }
                }
            }, dismissButton = {
                LedgerTextButton(onClick = { invite = null }) { Text("完成") }
            })
    }
    revoke?.let { grant ->
        AlertDialog(onDismissRequest = { if (!operation.busy) revoke = null }, title = { Text("撤销只读授权？") },
            text = { Text("撤销后，${grant.username} 将立即无法查看此账本。") },
            confirmButton = {
                LedgerTextButton(enabled = !operation.busy, onClick = {
                    operation.run({ repository.revoke(context, grant.user_id) }, {
                        revoke = null
                        onChange()
                        notify("已撤销只读授权")
                    }, { onError(it, notify) })
                }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { LedgerTextButton(enabled = !operation.busy, onClick = { revoke = null }) { Text("取消") } })
    }
}

@Composable
private fun Preference(label: String, description: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label)
            Meta(description)
        }
        Switch(enabled, onChange, modifier = Modifier)
    }
}

@Composable
private fun ExportCard(
    repository: LedgerRepository, context: LedgerContext, accounts: List<Account>, operation: LedgerOperation,
    ready: Boolean, onError: (Exception, (String) -> Unit) -> Unit, notify: (String) -> Unit
) {
    var accountId by rememberSaveable { mutableStateOf<Int?>(null) }
    var start by rememberSaveable { mutableStateOf("") }
    var end by rememberSaveable { mutableStateOf("") }
    var format by rememberSaveable { mutableStateOf(ExportFormat.Excel) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val android = LocalContext.current
    var saved by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    val cache = android.cacheDir
    val resolver = android.contentResolver
    fun write(uri: Uri?) {
        val path = pending ?: return
        pending = null
        val mime = if (path.endsWith(".csv")) ExportFormat.Csv.mime else ExportFormat.Excel.mime
        operation.run({
            val file = File(cache, path)
            try {
                if (uri != null) {
                    checkNotNull(resolver.openOutputStream(uri)) { "无法写入所选位置" }.use { output ->
                        file.inputStream().use { it.copyTo(output) }
                    }
                }
            } finally {
                file.delete()
            }
        }, { if (uri != null) { saved = uri to mime; notify("已保存对账文件") } }, { onError(it) { message -> error = message } })
    }
    val excel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.Excel.mime)) { write(it) }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.Csv.mime)) { write(it) }
    val accountNames = accounts.associate { it.id to it.name }
    LedgerCard {
        SectionTitle("对账导出")
        if (repository is RemoteLedgerRepository) LedgerTextButton(enabled = ready, onClick = {
            operation.run({
                val bytes = repository.api.fundsCsv(requireNotNull(context.ledgerId))
                File.createTempFile("funds", ".csv", cache).apply { writeBytes(bytes) }.name
            }, { pending = it; csv.launch("资金与对账.csv") }, { onError(it, notify) })
        }) { Text("导出全部资金与对账 CSV") }
        DropdownField("账户范围", listOf(0) + accounts.map { it.id }, accountId ?: 0,
            { accountNames[it] ?: "全部账户" }, { accountId = it.takeIf { id -> id != 0 } })
        InputField("交易起始日期（选填）", start, { start = it })
        InputField("交易结束日期（选填）", end, { end = it })
        Chips(ExportFormat.entries, format, { if (it == ExportFormat.Excel) "Excel .xlsx" else "CSV .csv" }, { format = it })
        Meta(if (format == ExportFormat.Excel) "包含「持仓」与「交易」两张工作表。日期范围仅筛选交易。" else "导出所选账户与日期范围内的交易流水。")
        error?.let { StatusBanner(it, warn = true) }
        saved?.let { (uri, mime) ->
            LedgerTextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { android.startActivity(Intent.createChooser(send, "分享对账文件")) }
                    .onFailure { error = "无法分享，请从保存位置打开文件" }
            }) { Text("分享刚保存的文件（含账本明细）") }
        }
        PrimaryButton(enabled = ready && pending == null, onClick = {
            saved = null
            error = null
            val filter = ExportFilter(accountId, start.trim().ifBlank { null }, end.trim().ifBlank { null }, format)
            operation.run({
                val bytes = repository.export(context, filter)
                val file = File.createTempFile("ledger-", ".${filter.format.extension}", cache)
                try {
                    file.writeBytes(bytes)
                    file.name
                } catch (exception: Exception) {
                    file.delete()
                    throw exception
                }
            }, {
                pending = it
                val name = "维序 Vestio-${repository.today}.${filter.format.extension}"
                try {
                    if (filter.format == ExportFormat.Excel) excel.launch(name) else csv.launch(name)
                } catch (exception: Exception) {
                    pending = null
                    File(cache, it).delete()
                    onError(exception) { message -> error = message }
                }
            }, { onError(it) { message -> error = message } })
        }) { Text("导出对账文件") }
    }
}
