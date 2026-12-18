package com.example.myapplication.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.LocalLedgerColors
import java.io.ByteArrayOutputStream
import java.io.File

private const val TEMPLATE_PREFIX = "vestio-template-"

private data class NewEntityDisplay(val key: String, val label: String, val value: String)

@Composable
internal fun BatchImportPage(
    repository: LedgerRepository,
    context: LedgerContext,
    flowStore: LedgerFlowStore,
    session: BatchImportSession,
    hidden: Boolean,
    ready: Boolean,
    onFinish: () -> Unit
) {
    val operation = flowStore.operation
    val padding = LocalPagePadding.current
    val ledgerId = context.ledgerId
    if (repository !is RemoteLedgerRepository || ledgerId == null || !context.permits(LedgerAction.Import)) {
        Column(
            Modifier.fillMaxSize().navigationBarsPadding().padding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LedgerCard {
                SectionTitle("批量导入不可用")
                Meta(
                    if (repository !is RemoteLedgerRepository) "批量导入需要连接在线账本。请前往「设置 → 登录与安全」切换数据源。"
                    else "仅账本所有者可进行批量导入，当前视角为只读。"
                )
            }
        }
        return
    }

    val api = repository.api
    val android = LocalContext.current
    val cache = android.cacheDir
    val resolver = android.contentResolver
    val colors = LocalLedgerColors.current

    fun cleanupStaleTemplates(keep: String? = null) {
        cache.listFiles { f -> f.name.startsWith(TEMPLATE_PREFIX) && f.name.endsWith(".xlsx") && f.name != keep }
            ?.forEach { runCatching { it.delete() } }
    }

    fun runPreviewForCurrentFile(file: SelectedImportFile, skip: Boolean) {
        session.error = null
        operation.run(
            { api.importPreview(ledgerId, file.name, file.bytes, skip) },
            { result -> session.applyPreviewOnly(result) },
            { ex -> session.applyPreviewFailure(ex) { flowStore.reportFailure(it) { msg -> session.error = msg } } }
        )
    }

    fun writeTemplate(uri: Uri?) {
        val tempName = session.pendingTemplateAwaitingResult ?: return
        session.pendingTemplateAwaitingResult = null
        operation.run(
            {
                val file = File(cache, tempName)
                try {
                    if (uri != null) {
                        checkNotNull(resolver.openOutputStream(uri)) { "无法写入所选位置" }.use { output ->
                            file.inputStream().use { it.copyTo(output) }
                        }
                    }
                } finally {
                    file.delete()
                }
            },
            { if (uri != null) flowStore.pendingNotice = "已保存批量导入模板" },
            { flowStore.reportFailure(it) { msg -> session.error = msg } }
        )
    }

    val saveTemplateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ExportFormat.Excel.mime)
    ) { writeTemplate(it) }

    // Launch the active, registered CreateDocument launcher from current composition even after rotation.
    LaunchedEffect(session.pendingTemplateToSave) {
        val tempName = session.pendingTemplateToSave ?: return@LaunchedEffect
        session.pendingTemplateToSave = null
        session.pendingTemplateAwaitingResult = tempName
        runCatching {
            saveTemplateLauncher.launch("维序Vestio_批量导入模板.xlsx")
        }.onFailure {
            File(cache, tempName).delete()
            session.pendingTemplateAwaitingResult = null
            session.error = "无法打开系统文件保存器"
        }
    }

    val pickExcelLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || session.commitUncertain) return@rememberLauncherForActivityResult
        session.error = null
        val targetSkip = session.skipDuplicates
        operation.run(
            {
                executeLoadAndPreview(
                    loadFile = {
                        val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }?.takeIf { it.isNotBlank() } ?: error("无法读取文件名，请选择 .xlsx 工作簿")
                        val bytes = checkNotNull(resolver.openInputStream(uri)) { "无法读取所选文件" }.use { input ->
                            val buffer = ByteArray(16 * 1024)
                            val out = ByteArrayOutputStream()
                            var total = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                total += read
                                if (total > MAX_IMPORT_BYTES) error("文件超过 5 MB 上限，请精简后重试")
                                out.write(buffer, 0, read)
                            }
                            out.toByteArray()
                        }
                        validateImportExcel(displayName, bytes)?.let { error(it) }
                        SelectedImportFile(displayName, bytes)
                    },
                    requestPreview = { loaded, skip -> api.importPreview(ledgerId, loaded.name, loaded.bytes, skip) },
                    skipDuplicates = targetSkip
                )
            },
            { outcome ->
                session.applyLoadAndPreview(outcome) { ex ->
                    flowStore.reportFailure(ex) { session.error = it }
                }
            },
            { flowStore.reportFailure(it) { session.error = it } }
        )
    }

    val preview = session.preview
    val newEntities = remember(preview) {
        val current = preview ?: return@remember emptyList()
        buildList {
            current.newAccounts.forEachIndexed { idx, acc ->
                add(NewEntityDisplay("acc-$idx-${acc.platform}-${acc.name}", "新账户", "${acc.platform} · ${acc.name}"))
            }
            current.newProducts.forEachIndexed { idx, prod ->
                add(NewEntityDisplay("prod-$idx-${prod.market}-${prod.code}", "新标的", "${prod.code} · ${prod.name}（${prod.market}/${prod.currency}）"))
            }
        }
    }
    val filteredRows = remember(preview, session.filter) {
        val all = preview?.rows.orEmpty()
        when (session.filter) {
            RowFilter.All -> all
            RowFilter.Errors -> all.filter { it.errors.isNotEmpty() }
            RowFilter.Warnings -> all.filter { it.warnings.isNotEmpty() }
            RowFilter.Importable -> all.filter { it.errors.isEmpty() && !it.willSkip }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        session.commitResult?.let { done ->
            item(key = "import-done") {
                LedgerCard {
                    SectionTitle("批量导入完成")
                    StatusBanner("已成功写入交易并完成历史持仓与盈亏重算。", warn = false)
                    ValueRow("成功导入交易", "${done.importedTrades} 笔")
                    ValueRow("跳过疑似重复", "${done.skippedDuplicates} 笔")
                    ValueRow("自动新建账户", "${done.createdAccounts} 个")
                    ValueRow("自动新建标的", "${done.createdProducts} 个")
                    PrimaryButton(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        onClick = onFinish
                    ) { Text("完成并返回") }
                }
            }
            return@LazyColumn
        }

        item(key = "import-step-1") {
            LedgerCard {
                SectionTitle("1. 下载模板并选择文件")
                Meta("支持单个 .xlsx 文件（≤ 5 MB，≤ 2,000 行）。请保留「交易导入」表头与列序，金额与份额建议以文本填写并禁用公式。")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LedgerTextButton(
                        enabled = ready && !operation.busy && session.pendingTemplateToSave == null && session.pendingTemplateAwaitingResult == null,
                        onClick = {
                            session.error = null
                            operation.run(
                                {
                                    cleanupStaleTemplates()
                                    val bytes = api.importTemplate(ledgerId)
                                    File.createTempFile(TEMPLATE_PREFIX, ".xlsx", cache).apply {
                                        writeBytes(bytes)
                                    }.name
                                },
                                { tempName -> session.pendingTemplateToSave = tempName },
                                { flowStore.reportFailure(it) { msg -> session.error = msg } }
                            )
                        }
                    ) { Text("下载模板 (.xlsx)") }
                    PrimaryButton(
                        enabled = ready && !operation.busy && !session.commitUncertain,
                        onClick = {
                            runCatching {
                                pickExcelLauncher.launch(
                                    arrayOf(
                                        ExportFormat.Excel.mime,
                                        "application/octet-stream",
                                        "*/*"
                                    )
                                )
                            }.onFailure { session.error = "无法打开系统文件选择器" }
                        }
                    ) {
                        AppIcon(VestioIcon.Upload, tier = IconTier.Sm)
                        Spacer(Modifier.width(6.dp))
                        Text(if (session.selectedFile == null) "选择 Excel 文件" else "重新选文件")
                    }
                }
                session.selectedFile?.let { file ->
                    val sizeKb = (file.bytes.size + 1023) / 1024
                    ValueRow("已选文件", "${file.name}（${sizeKb} KB）")
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("跳过疑似重复行", style = MaterialTheme.typography.bodyMedium)
                        Meta("开启后将排除与已有流水或表内前行完全一致的记录")
                    }
                    Switch(
                        checked = session.skipDuplicates,
                        enabled = !operation.busy && !session.commitUncertain,
                        onCheckedChange = { next ->
                            session.beginSkipToggle(next)
                            session.selectedFile?.let { runPreviewForCurrentFile(it, next) }
                        }
                    )
                }
                if (session.commitUncertain) {
                    StatusBanner(
                        "上次提交尚未收到服务器明确结果（可能网络超时、网关异常或登录已过期）。原批次凭据与文件已锁定，请点击下方「重试导入」复用原批次提交，直至服务端返回明确结果。",
                        warn = true
                    )
                }
                if (session.previewExpired && !session.commitUncertain && session.selectedFile != null) {
                    LedgerTextButton(
                        enabled = !operation.busy,
                        onClick = { session.selectedFile?.let { runPreviewForCurrentFile(it, session.skipDuplicates) } }
                    ) { Text("重新预检当前文件") }
                }
                FormFeedback(session.error, operation.busy)
            }
        }

        preview?.let { current ->
            val summary = current.summary
            item(key = "import-summary") {
                LedgerCard {
                    SectionTitle("2. 预检汇总")
                    ValueRow("总数据行", "${summary.totalRows} 行")
                    ValueRow("待导入交易", "${summary.importableRows} 笔")
                    ValueRow("错误行", "${summary.errorRows} 行", if (summary.errorRows > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    ValueRow("疑似重复行", "${summary.duplicateRows} 行", if (summary.duplicateRows > 0) colors.warn else MaterialTheme.colorScheme.onSurface)
                    ValueRow("提示/警告行", "${summary.warningRows} 行")
                    if (summary.newAccountCount > 0 || summary.newProductCount > 0) {
                        ValueRow("将新建账户 / 标的", "${summary.newAccountCount} 账户 · ${summary.newProductCount} 标的")
                    }
                    if (!current.canCommit) {
                        StatusBanner(
                            if (summary.errorRows > 0) "存在 ${summary.errorRows} 行错误，修正 Excel 后重新选择文件预检。"
                            else "当前没有可导入的新增交易行。",
                            warn = true
                        )
                    }
                    val activeFile = session.selectedFile
                    val token = current.previewId
                    val canCommitNow = !operation.busy && session.canCommitCurrentSelection()
                    PrimaryButton(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        enabled = canCommitNow,
                        onClick = {
                            if (activeFile == null || token == null || !session.canCommitCurrentSelection()) return@PrimaryButton
                            session.beginCommit()
                            operation.run(
                                { api.importCommit(ledgerId, activeFile.name, activeFile.bytes, current.skipDuplicates, token) },
                                { result ->
                                    session.applyCommitSuccess(result)
                                    flowStore.importCommitted = true
                                    flowStore.revision++
                                    flowStore.pendingNotice = "批量导入成功，已写入 ${result.importedTrades} 笔交易"
                                },
                                { ex ->
                                    session.applyCommitFailure(ex) { failed ->
                                        flowStore.reportFailure(failed) { session.error = it }
                                    }
                                }
                            )
                        }
                    ) {
                        Text(
                            if (session.commitUncertain) "重试导入（复用原批次）"
                            else "确认导入（${summary.importableRows} 笔）"
                        )
                    }
                }
            }

            if (newEntities.isNotEmpty()) {
                item(key = "import-new-entities-header") {
                    SectionTitle("将自动新建档案 · ${newEntities.size} 项")
                }
                items(newEntities.take(session.newEntityLimit), key = { it.key }) { entity ->
                    LedgerCard {
                        ValueRow(entity.label, entity.value)
                    }
                }
                if (newEntities.size > session.newEntityLimit) {
                    item(key = "import-new-entities-more") {
                        LedgerTextButton(onClick = { session.newEntityLimit += 20 }) {
                            Text("加载更多新建档案（剩余 ${newEntities.size - session.newEntityLimit} 项）")
                        }
                    }
                }
            }

            item(key = "import-rows-header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("逐行校验明细 · ${filteredRows.size} 行")
                    Chips(
                        RowFilter.entries,
                        session.filter,
                        { option ->
                            val count = when (option) {
                                RowFilter.All -> current.rows.size
                                RowFilter.Errors -> summary.errorRows
                                RowFilter.Warnings -> summary.warningRows
                                RowFilter.Importable -> summary.importableRows
                            }
                            "${option.label} $count"
                        },
                        { session.filter = it; session.visibleLimit = 30 }
                    )
                }
            }

            if (filteredRows.isEmpty()) {
                item(key = "import-rows-empty") {
                    LedgerCard { Meta("当前筛选下没有记录") }
                }
            }

            items(filteredRows.take(session.visibleLimit), key = { "import-row-${it.rowNumber}" }) { row ->
                LedgerCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("第 ${row.rowNumber} 行 · ${row.date.ifBlank { "无日期" }}", style = MaterialTheme.typography.titleSmall)
                        val (badgeText, ink, bg) = when {
                            row.errors.isNotEmpty() -> Triple("错误", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
                            row.willSkip -> Triple("将跳过", colors.muted, MaterialTheme.colorScheme.surfaceVariant)
                            row.warnings.isNotEmpty() -> Triple("警告", colors.warn, colors.warnBg)
                            else -> Triple("待导入", colors.money, colors.money.copy(alpha = 0.14f))
                        }
                        Badge(badgeText, ink, bg)
                    }
                    Meta("${row.platform} / ${row.accountName} · ${row.productCode} ${row.productName}".trim())
                    val maskedSummary = formatImportRowSummary(row.summary, hidden)
                    if (row.tradeKind.isNotBlank() || maskedSummary.isNotBlank()) {
                        Meta(listOf(tradeKindLabel(row.tradeKind), maskedSummary).filter { it.isNotBlank() }.joinToString(" · "))
                    }
                    row.errors.forEach { msg ->
                        Meta("错误：$msg", MaterialTheme.colorScheme.error)
                    }
                    row.warnings.forEach { msg ->
                        Meta("提示：$msg", colors.warn)
                    }
                }
            }

            if (filteredRows.size > session.visibleLimit) {
                item(key = "import-rows-more") {
                    LedgerTextButton(onClick = { session.visibleLimit += 50 }) {
                        Text("加载更多行（剩余 ${filteredRows.size - session.visibleLimit} 行）")
                    }
                }
            }
        }
    }
}

private fun tradeKindLabel(wire: String): String =
    runCatching { TradeKind.valueOf(wire).label }.getOrDefault(wire)
