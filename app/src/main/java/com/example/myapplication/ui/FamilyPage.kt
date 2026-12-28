package com.example.myapplication.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.LocalLedgerColors
import com.example.myapplication.ui.theme.NumericTextStyles
import java.io.File

internal enum class SettingsCategory(val title: String, val icon: VestioIcon) {
    DisplayAndPrivacy("显示与隐私", VestioIcon.Eye),
    LoginAndSecurity("登录与安全", VestioIcon.Shield),
    LedgersAndAccounts("账本与账户", VestioIcon.Landmark),
    FamilySharing("家庭共享", VestioIcon.Users),
    DataAndExport("数据与导出", VestioIcon.Spreadsheet),
    SystemStatus("系统状态", VestioIcon.Activity),
    Mcp("AI 与 MCP", VestioIcon.Layers)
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
    selectedCategory: SettingsCategory, onCategory: (SettingsCategory) -> Unit,
    accounts: PageRows<Account>, grants: PageRows<Grant>, dark: Boolean, redUp: Boolean, hidden: Boolean,
    onDark: (Boolean) -> Unit, onRedUp: (Boolean) -> Unit, onHidden: (Boolean) -> Unit,
    onSwitch: (LedgerContext) -> Unit, owner: LedgerContext?, onChange: () -> Unit,
    onSelectLedgerId: (Int?) -> Unit = {},
    notify: (String) -> Unit, operation: LedgerOperation, ready: Boolean,
    onError: (Exception, (String) -> Unit) -> Unit, modeLabel: String, onConnection: () -> Unit, onExpired: (String?) -> Unit,
    ignoredAlertCount: Int, onRestoreAlerts: () -> Unit, onCreateLedger: () -> Unit, onAddAccount: () -> Unit,
    onAddProduct: () -> Unit, onRedeem: () -> Unit, onBatchImport: () -> Unit = {}
) {
    var invite by remember { mutableStateOf<Invite?>(null) }
    var inviteRefresh by remember { mutableIntStateOf(0) }
    var revoke by remember { mutableStateOf<Grant?>(null) }
    val remoteRepository = repository as? RemoteLedgerRepository
    val caps = settingsCapabilities(context, remoteRepository != null)
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(pageScrollState())
            .padding(LocalPagePadding.current),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppIcon(VestioIcon.Settings, tint = colors.onSurface)
            Text("设置", style = NumericTextStyles.Section, color = colors.onSurface)
        }
        BentoCard(modifier = Modifier.selectableGroup(), padding = PaddingValues(6.dp), spacing = 2.dp) {
            SettingsCategory.entries.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    pair.forEach { category ->
                        val selected = category == selectedCategory
                        val background by animateColorAsState(
                            if (selected) colors.primary else colors.surface,
                            animationSpec = VestioMotion.switch(),
                            label = "SettingsSelection"
                        )
                        Row(
                            Modifier.weight(1f)
                                .clip(MaterialTheme.shapes.small)
                                .background(background)
                                .selectable(selected = selected, role = Role.Tab) { onCategory(category) }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AppIcon(category.icon, tint = if (selected) colors.onPrimary else colors.onSurfaceVariant)
                            Text(
                                category.title,
                                style = NumericTextStyles.Label,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.onPrimary else colors.onSurface
                            )
                        }
                    }
                }
            }
        }

        AnimatedContent(
            targetState = selectedCategory,
            transitionSpec = { fadeIn(VestioMotion.switch()) togetherWith fadeOut(VestioMotion.dismiss()) },
            label = "SettingsCategorySwitch"
        ) { category ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (category) {
                    SettingsCategory.DisplayAndPrivacy -> {
                        BentoCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
                            SectionTitle("显示偏好")
                            DisplayChoice("外观主题", dark, "浅色", "暗色", onDark)
                            BentoDivider()
                            DisplayChoice("涨跌配色", redUp, "绿涨红跌", "红涨绿跌", onRedUp, trueFirst = true)
                        }
                        BentoCard(padding = PaddingValues(16.dp), spacing = 12.dp) {
                            SectionTitle("隐私与提示")
                            Preference("隐藏金额与份额", "所有页面以 **** 显示", hidden, onHidden)
                            BentoDivider()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = ignoredAlertCount > 0, onClick = onRestoreAlerts)
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("估值提示", style = NumericTextStyles.Body, color = colors.onSurface)
                                    Meta("当前视角已忽略 $ignoredAlertCount 项")
                                }
                                Text(
                                    "恢复已忽略",
                                    style = NumericTextStyles.Label.copy(fontWeight = FontWeight.Medium),
                                    color = if (ignoredAlertCount > 0) colors.onSurface else colors.onSurfaceVariant
                                )
                            }
                        }
                    }

                    SettingsCategory.LoginAndSecurity -> {
                        BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    SectionTitle("数据源")
                                    Meta(modeLabel)
                                }
                                BentoOutlinedButton(
                                    onClick = onConnection,
                                    enabled = !operation.busy,
                                    accentBorder = true
                                ) { Text("切换数据源", style = NumericTextStyles.Meta) }
                            }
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

                    SettingsCategory.Mcp -> {
                        if (remoteRepository == null) {
                            LedgerCard {
                                SectionTitle("AI 与 MCP")
                                Meta("登录后可管理访问令牌、审核交易草稿并查看访问记录。")
                                LedgerTextButton(onClick = onConnection) { Text("连接服务器") }
                            }
                        } else key(remoteRepository) {
                            McpSettings(remoteRepository.api, contexts, hidden, operation, ready, onError, notify, onChange)
                        }
                    }

                    SettingsCategory.LedgersAndAccounts -> {
                        if (caps.showLedgerMaintenance) {
                            BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                                SectionTitle("账本与基础资料维护")
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BentoOutlinedButton(
                                        onClick = onCreateLedger,
                                        enabled = ready,
                                        modifier = Modifier.weight(1f),
                                        minHeight = 40.dp
                                    ) { Text("创建账本", style = NumericTextStyles.Meta) }
                                    BentoOutlinedButton(
                                        onClick = onAddAccount,
                                        enabled = ready,
                                        modifier = Modifier.weight(1f),
                                        minHeight = 40.dp
                                    ) { Text("添加账户", style = NumericTextStyles.Meta) }
                                    BentoOutlinedButton(
                                        onClick = onAddProduct,
                                        enabled = ready,
                                        modifier = Modifier.weight(1f),
                                        minHeight = 40.dp
                                    ) { Text("登记标的", style = NumericTextStyles.Meta) }
                                }
                            }
                            if (caps.showAccountTools && remoteRepository != null) key(remoteRepository, context) {
                                RequireRows(accounts) {
                                    AccountTools(
                                        remoteRepository.api, context, contexts, accounts.rows.orEmpty(), operation,
                                        ready, notify, onError, onChange, onSelectLedgerId
                                    )
                                }
                            }
                        } else {
                            BentoCard {
                                SectionTitle("只读视角")
                                Meta("当前为只读视角，请切换到自己的账本进行账本与账户管理，或直接创建新账本。")
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    owner?.let {
                                        BentoOutlinedButton(onClick = { onSwitch(it) }, enabled = !operation.busy, accentBorder = true, modifier = Modifier.weight(1f)) {
                                            Text("切回我的账本", style = NumericTextStyles.Label)
                                        }
                                    }
                                    BentoOutlinedButton(onClick = onCreateLedger, enabled = ready, modifier = Modifier.weight(1f)) {
                                        Text("创建账本", style = NumericTextStyles.Label)
                                    }
                                }
                            }
                        }
                    }

                    SettingsCategory.FamilySharing -> {
                        if (caps.showInviteManagement) {
                            BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SectionTitle("家庭只读共享")
                                    BentoOutlinedButton(
                                        onClick = {
                                            operation.run({ repository.invite(context) }, { invite = it; inviteRefresh++ }, { onError(it, notify) })
                                        },
                                        enabled = ready,
                                        accentBorder = true
                                    ) { Text("+ 邀请码", style = NumericTextStyles.Meta) }
                                }
                                val members = grants.rows
                                if (members == null) ResourceStatus(grants)
                                else if (members.isEmpty()) {
                                    Meta("暂无已授权家人，点击右上角「+ 邀请码」可生成一次性只读授权码。")
                                } else {
                                    members.forEachIndexed { idx, grant ->
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text("${grant.username} · 只读查看${context.displayName(contexts)}", style = NumericTextStyles.Body, color = colors.onSurface)
                                                Badge("已授权", extended.success, extended.successBg)
                                            }
                                            if (context.permits(LedgerAction.Revoke)) {
                                                Text(
                                                    "撤销",
                                                    style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                                    color = extended.danger,
                                                    modifier = Modifier.tapTarget(enabled = ready) { revoke = grant }
                                                )
                                            }
                                        }
                                        if (idx < members.lastIndex) BentoDivider()
                                    }
                                }
                            }
                            if (caps.showPendingInvites && remoteRepository != null) key(remoteRepository, context) {
                                InviteTools(remoteRepository, context, operation, ready, notify, onError, inviteRefresh)
                            }
                        }
                        BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SectionTitle("我获授权的家人账本")
                                BentoOutlinedButton(onClick = onRedeem, enabled = ready) {
                                    Text("兑换邀请码", style = NumericTextStyles.Meta)
                                }
                            }
                            val viewers = contexts.filter { it.ledgerId != null && it.role == "viewer" }
                            if (viewers.isEmpty()) {
                                Meta("暂无家人共享的账本")
                            } else {
                                viewers.forEachIndexed { idx, ledger ->
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(ledger.displayName(contexts), style = NumericTextStyles.Amount, color = colors.onSurface)
                                            Meta("只读 · 已计入家庭总览")
                                        }
                                        Text(
                                            if (ledger == context) "当前账本" else "切换查看 ›",
                                            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                            color = if (ledger == context) colors.onSurfaceVariant else colors.onSurface,
                                            modifier = Modifier.tapTarget(enabled = ledger != context && !operation.busy) { onSwitch(ledger) }
                                        )
                                    }
                                    if (idx < viewers.lastIndex) BentoDivider()
                                }
                            }
                        }
                    }

                    SettingsCategory.DataAndExport -> {
                        if (caps.showExport) {
                            SettingsUtilityTile(
                                title = "Excel 批量导入",
                                subtitle = "下载模板、预检并整批导入交易",
                                icon = VestioIcon.Spreadsheet,
                                enabled = ready && context.permits(LedgerAction.Import),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = onBatchImport
                            )
                            RequireRows(accounts) {
                                ExportCard(repository, context, accounts.rows.orEmpty(), operation, ready, onError, notify)
                            }
                        } else {
                            BentoCard {
                                SectionTitle("数据与导出")
                                Meta("当前账本为只读。只有所有者可以批量导入与导出对账文件。")
                                owner?.let {
                                    BentoOutlinedButton(onClick = { onSwitch(it) }, enabled = !operation.busy, accentBorder = true) {
                                        Text("切回我的账本", style = NumericTextStyles.Label)
                                    }
                                }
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
                            BentoCard {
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
        LaunchedEffect(copied) {
            if (copied) {
                kotlinx.coroutines.delay(1800)
                copied = false
            }
        }
        AlertDialog(
            modifier = bentoDialogRim(),
            containerColor = bentoDialogSurface(),
            onDismissRequest = { invite = null },
            title = { Text("一次性邀请码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.foundation.text.selection.SelectionContainer { NumberText(it.invite) }
                    Meta("有效期至 ${formatLocalTime(it.expires)}")
                    Meta(if (repository is DemoLedgerRepository) "演示邀请码用于体验生成流程。" else "邀请码只可使用一次。")
                }
            },
            confirmButton = {
                PrimaryButton(onClick = {
                    val manager = androidContext.getSystemService(android.content.ClipboardManager::class.java)
                    manager?.setPrimaryClip(android.content.ClipData.newPlainText("invite", it.invite))
                    copied = manager != null
                }) {
                    Crossfade(copied, animationSpec = VestioMotion.micro(), label = "CopyInvite") { done ->
                        Text(if (done) "✓ 已复制" else "复制邀请码")
                    }
                }
            },
            dismissButton = {
                LedgerTextButton(onClick = { invite = null }) { Text("完成") }
            }
        )
    }
    revoke?.let { grant ->
        AlertDialog(
            modifier = bentoDialogRim(),
            containerColor = bentoDialogSurface(),
            onDismissRequest = { if (!operation.busy) revoke = null },
            title = { Text("撤销只读授权？") },
            text = { Text("撤销后，${grant.username} 将立即无法查看此账本。") },
            confirmButton = {
                LedgerTextButton(enabled = !operation.busy, onClick = {
                    operation.run({ repository.revoke(context, grant.user_id) }, {
                        revoke = null
                        onChange()
                        notify("已撤销只读授权")
                    }, { onError(it, notify) })
                }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LedgerTextButton(enabled = !operation.busy, onClick = { revoke = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun SettingsUtilityTile(
    title: String,
    subtitle: String,
    icon: VestioIcon,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    BentoCard(
        modifier = modifier.then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        padding = PaddingValues(12.dp),
        spacing = 8.dp
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.background)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            AppIcon(icon, tier = IconTier.Md, tint = colors.onSurface)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold), color = colors.onSurface)
            Text(subtitle, style = NumericTextStyles.Micro, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun DisplayChoice(
    title: String, value: Boolean, falseLabel: String, trueLabel: String, onSelect: (Boolean) -> Unit,
    trueFirst: Boolean = false
) {
    val options = if (trueFirst) listOf(true, false) else listOf(false, true)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 276.dp * LocalDensity.current.fontScale
        @Composable
        fun selector(modifier: Modifier) {
            BentoSegmentedBar(
                options = options, selected = value,
                label = { if (it) trueLabel else falseLabel },
                onSelect = onSelect, modifier = modifier
            )
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = NumericTextStyles.Body)
                selector(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = NumericTextStyles.Body, modifier = Modifier.weight(1f))
                selector(Modifier.width(180.dp * LocalDensity.current.fontScale))
            }
        }
    }
}

@Composable
private fun Preference(label: String, description: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = NumericTextStyles.Body, color = MaterialTheme.colorScheme.onSurface)
            Meta(description)
        }
        Switch(checked = enabled, onCheckedChange = null)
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
    val accountNames = remember(accounts) { accountLabels(accounts) }
    val accountState = resolveExportAccountState(accountId, accounts)
    BentoCard {
        SectionTitle("对账导出")
        if (repository is RemoteLedgerRepository) {
            BentoOutlinedButton(
                enabled = ready && pending == null,
                modifier = Modifier.fillMaxWidth(),
                minHeight = 40.dp,
                onClick = {
                    error = null
                    operation.run({
                        val bytes = repository.api.fundsCsv(requireNotNull(context.ledgerId))
                        File.createTempFile("funds", ".csv", cache).apply { writeBytes(bytes) }.name
                    }, { name ->
                        pending = name
                        try {
                            csv.launch("资金与对账.csv")
                        } catch (_: Exception) {
                            File(cache, name).delete()
                            pending = null
                            error = "系统未找到可用的文件保存应用"
                        }
                    }, { onError(it) { msg -> error = msg } })
                }
            ) { Text("导出全部资金与对账 CSV", style = NumericTextStyles.Label) }
        }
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
        BentoSegmentedBar(
            options = ExportFormat.entries,
            selected = format,
            label = { if (it == ExportFormat.Excel) "Excel .xlsx" else "CSV .csv" },
            onSelect = { format = it },
            modifier = Modifier.fillMaxWidth()
        )
        Meta(if (format == ExportFormat.Excel) "包含「持仓」与「交易」两张工作表。日期范围仅筛选交易。" else "导出所选账户与日期范围内的交易流水。")
        error?.let { StatusBanner(it, warn = true) }
        saved?.let { (uri, mime) ->
            BentoOutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                minHeight = 40.dp,
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { android.startActivity(Intent.createChooser(send, "分享对账文件")) }
                        .onFailure { error = "无法分享，请从保存位置打开文件" }
                }
            ) { Text("分享刚保存的文件（含账本明细）", style = NumericTextStyles.Label) }
        }
        PrimaryButton(
            modifier = Modifier.fillMaxWidth(),
            enabled = ready && pending == null && !accountState.isStale,
            onClick = {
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
            }
        ) { Text("导出对账文件") }
    }
}
