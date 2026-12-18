package com.example.myapplication.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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

internal enum class SettingsCategory(val title: String, val icon: VestioIcon) {
    DisplayAndPrivacy("显示与隐私", VestioIcon.Eye),
    LoginAndSecurity("登录与安全", VestioIcon.Shield),
    LedgersAndAccounts("账本与账户", VestioIcon.Landmark),
    FamilySharing("家庭共享", VestioIcon.Users),
    DataAndExport("数据与导出", VestioIcon.Spreadsheet),
    SystemStatus("系统状态", VestioIcon.Activity)
}

internal data class SettingsCapabilities(
    val showRemoteSecurity: Boolean,
    val showLedgerMaintenance: Boolean,
    val showAccountTools: Boolean,
    val showInviteManagement: Boolean,
    val showPendingInvites: Boolean,
    val showExport: Boolean,
    val showLedgerEvents: Boolean,
    val showRemoteSystemStatus: Boolean
)

internal fun settingsCapabilities(context: LedgerContext, remote: Boolean): SettingsCapabilities {
    val canRecord = context.permits(LedgerAction.Record)
    val canInvite = context.permits(LedgerAction.Invite)
    val canExport = context.permits(LedgerAction.Export)
    return SettingsCapabilities(
        showRemoteSecurity = remote,
        showLedgerMaintenance = canRecord,
        showAccountTools = remote && canRecord,
        showInviteManagement = canInvite,
        showPendingInvites = remote && canInvite,
        showExport = canExport,
        showLedgerEvents = remote && canInvite,
        showRemoteSystemStatus = remote
    )
}

internal data class ExportAccountState(
    val selectedAccountId: Int?,
    val isStale: Boolean
)

internal fun resolveExportAccountState(selectedId: Int?, accounts: List<Account>): ExportAccountState =
    if (selectedId != null && accounts.none { it.id == selectedId }) ExportAccountState(null, isStale = true)
    else ExportAccountState(selectedId, isStale = false)

private const val STALE_ACCOUNT_SENTINEL = -1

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
    val remoteRepository = repository as? RemoteLedgerRepository
    val caps = settingsCapabilities(context, remoteRepository != null)

    Column(Modifier.fillMaxSize().verticalScroll(pageScrollState()).padding(LocalPagePadding.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("设置")
        SettingsCategory.entries.forEach { category ->
            SettingsSection(category.title, category.icon) {
                when (category) {
                    SettingsCategory.DisplayAndPrivacy -> {
                        LedgerCard {
                            SectionTitle("显示偏好")
                            Preference("暗色模式", if (dark) "当前使用护眼暗色" else "当前使用浅色", dark, onDark)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Preference("红涨绿跌", if (redUp) "当前使用红涨绿跌" else "当前使用绿涨红跌", redUp, onRedUp)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Preference("隐藏金额", "在资产、核对、流水和表单中隐藏金额与份额", hidden, onHidden)
                            LedgerTextButton(onClick = onRestoreAlerts) { Text("恢复已忽略的估值提示") }
                        }
                    }
                    SettingsCategory.LoginAndSecurity -> {
                        LedgerCard {
                            SectionTitle("数据源")
                            Meta(modeLabel)
                            LedgerTextButton(onClick = onConnection, enabled = !operation.busy) { Text("切换数据源") }
                        }
                        LocalUpdates.current?.let { UpdateCard(it) }
                        if (caps.showRemoteSecurity && remoteRepository != null) {
                            key(remoteRepository) {
                                SecurityCard(remoteRepository, operation, ready, notify, onError, onExpired)
                            }
                            key(remoteRepository) {
                                StatusTools(remoteRepository.api, context, StatusScope.AuthEvents, ready, onError)
                            }
                        }
                    }
                    SettingsCategory.LedgersAndAccounts -> {
                        if (caps.showLedgerMaintenance) {
                            LedgerCard {
                                SectionTitle("账本维护")
                                LedgerTextButton(onClick = onCreateLedger, enabled = ready) { Text("创建账本") }
                                LedgerTextButton(onClick = onAddAccount, enabled = ready) { Text("添加投资账户") }
                                LedgerTextButton(onClick = onAddProduct, enabled = ready) { Text("登记标的") }
                            }
                            if (caps.showAccountTools && remoteRepository != null) key(remoteRepository, context) {
                                AccountTools(remoteRepository.api, context, contexts, accounts, operation,
                                    ready, notify, onError, onChange)
                            }
                        } else {
                            LedgerCard {
                                Meta("当前为只读视角，请切换到自己的账本进行管理。")
                                owner?.let { LedgerTextButton(onClick = { onSwitch(it) }, enabled = !operation.busy) { Text("切回我的账本") } }
                            }
                        }
                    }
                    SettingsCategory.FamilySharing -> {
                        LedgerCard {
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
                        if (caps.showInviteManagement) {
                            LedgerCard {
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
                            if (caps.showPendingInvites && remoteRepository != null) key(remoteRepository, context) {
                                InviteTools(remoteRepository, context, operation, ready, notify, onError)
                            }
                        }
                    }
                    SettingsCategory.DataAndExport -> {
                        if (caps.showExport) {
                            ExportCard(repository, context, accounts, operation, ready, onError, notify)
                        } else {
                            LedgerCard {
                                SectionTitle("共享与导出")
                                Meta("当前账本为只读。只有所有者可以管理共享授权与导出对账文件。")
                                owner?.let { LedgerTextButton(onClick = { onSwitch(it) }, enabled = !operation.busy) { Text("切回我的账本") } }
                            }
                        }
                        if (caps.showLedgerEvents && remoteRepository != null) key(remoteRepository, context) {
                            StatusTools(remoteRepository.api, context, StatusScope.LedgerEvents, ready, onError)
                        }
                    }
                    SettingsCategory.SystemStatus -> {
                        if (caps.showRemoteSystemStatus && remoteRepository != null) key(remoteRepository) {
                            StatusTools(remoteRepository.api, context, StatusScope.SystemServices, ready, onError)
                        } else {
                            LedgerCard {
                                SectionTitle("服务运行状态")
                                Meta("当前为本地演示模式，连接服务器后可查看定时估值、数据库备份与恢复演练状态。")
                            }
                        }
                    }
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
        AlertDialog(modifier = dialogRim(), containerColor = glassOverlay(), onDismissRequest = { invite = null }, title = { Text("一次性邀请码") },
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
        AlertDialog(modifier = dialogRim(), containerColor = glassOverlay(), onDismissRequest = { if (!operation.busy) revoke = null }, title = { Text("撤销只读授权？") },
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
private fun SettingsSection(
    title: String,
    icon: VestioIcon,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AppIcon(icon, tier = IconTier.Sm, tint = MaterialTheme.colorScheme.primary)
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        content()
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
    val accountState = resolveExportAccountState(accountId, accounts)
    LedgerCard {
        SectionTitle("对账导出")
        if (repository is RemoteLedgerRepository) LedgerTextButton(enabled = ready, onClick = {
            operation.run({
                val bytes = repository.api.fundsCsv(requireNotNull(context.ledgerId))
                File.createTempFile("funds", ".csv", cache).apply { writeBytes(bytes) }.name
            }, { pending = it; csv.launch("资金与对账.csv") }, { onError(it, notify) })
        }) { Text("导出全部资金与对账 CSV") }
        DropdownField(
            "账户范围",
            listOf(0) + accounts.map { it.id },
            if (accountState.isStale) STALE_ACCOUNT_SENTINEL else (accountState.selectedAccountId ?: 0),
            { id ->
                when (id) {
                    0 -> "全部账户"
                    STALE_ACCOUNT_SENTINEL -> "原所选账户已移除，请重新选择"
                    else -> accountNames[id] ?: "账户 #$id"
                }
            },
            { id ->
                accountId = id.takeIf { it != 0 }
                error = null
            }
        )
        if (accountState.isStale) {
            StatusBanner("原所选账户已被合并或删除，请重新选择账户范围后再导出。", warn = true)
        }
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
        PrimaryButton(enabled = ready && pending == null && !accountState.isStale, onClick = {
            val activeAccount = resolveExportAccountState(accountId, accounts)
            if (activeAccount.isStale) {
                error = "原所选账户已被合并或删除，请重新选择账户范围后再导出。"
                return@PrimaryButton
            }
            saved = null
            error = null
            val filter = ExportFilter(activeAccount.selectedAccountId, start.trim().ifBlank { null }, end.trim().ifBlank { null }, format)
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
