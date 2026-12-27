package com.example.myapplication.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.example.myapplication.data.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.Locale

internal const val MAX_IMPORT_BYTES = 5 * 1024 * 1024

internal data class SelectedImportFile(val name: String, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SelectedImportFile) return false
        return name == other.name && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * name.hashCode() + bytes.contentHashCode()
}

internal enum class RowFilter(val label: String) {
    All("全部"),
    Errors("错误"),
    Warnings("警告"),
    Importable("待导入")
}

internal data class LoadPreviewOutcome(
    val file: SelectedImportFile?,
    val preview: ImportPreview?,
    val failure: Exception?
)

internal fun validateImportExcel(name: String, bytes: ByteArray): String? {
    if (bytes.isEmpty()) return "所选文件为空"
    if (bytes.size > MAX_IMPORT_BYTES) return "文件超过 5 MB 上限，请精简后重试"
    if (!name.lowercase(Locale.ROOT).endsWith(".xlsx")) return "仅支持 .xlsx 格式的 Excel 工作簿"
    val isZip = bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
    if (!isZip) return "文件内容不是有效的 .xlsx 工作簿"
    return null
}

internal fun isDefiniteImportRejection(error: Exception): Boolean =
    error is LedgerHttpException && error.status in setOf(409, 422)

internal fun isUncertainImportError(error: Exception): Boolean = !isDefiniteImportRejection(error)

internal fun formatImportRowSummary(summary: String, hidden: Boolean): String =
    if (hidden && summary.isNotBlank()) "****" else summary

internal fun executeLoadAndPreview(
    loadFile: () -> SelectedImportFile,
    requestPreview: (SelectedImportFile, Boolean) -> ImportPreview,
    skipDuplicates: Boolean
): LoadPreviewOutcome {
    val file = try {
        loadFile()
    } catch (ex: Exception) {
        return LoadPreviewOutcome(file = null, preview = null, failure = ex)
    }
    return try {
        LoadPreviewOutcome(file = file, preview = requestPreview(file, skipDuplicates), failure = null)
    } catch (ex: Exception) {
        LoadPreviewOutcome(file = file, preview = null, failure = ex)
    }
}

internal class BatchImportSession {
    var selectedFile by mutableStateOf<SelectedImportFile?>(null)
    var skipDuplicates by mutableStateOf(false)
    var preview by mutableStateOf<ImportPreview?>(null)
    var commitResult by mutableStateOf<ImportCommitResult?>(null)
    var commitUncertain by mutableStateOf(false)
    var previewExpired by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var filter by mutableStateOf(RowFilter.All)
    var visibleLimit by mutableIntStateOf(30)
    var newEntityLimit by mutableIntStateOf(8)
    var pendingTemplateToSave by mutableStateOf<String?>(null)
    var pendingTemplateAwaitingResult by mutableStateOf<String?>(null)

    fun canCommitCurrentSelection(): Boolean {
        val current = preview ?: return false
        return selectedFile != null &&
            current.canCommit &&
            current.previewId != null &&
            current.skipDuplicates == skipDuplicates &&
            !previewExpired
    }

    fun beginSkipToggle(next: Boolean) {
        if (commitUncertain) return
        skipDuplicates = next
        preview = null
        previewExpired = false
        error = null
        visibleLimit = 30
        newEntityLimit = 8
    }

    /** Engage uncertain lock before sending commit so rotation/interruption can never unlock re-preview. */
    fun beginCommit() {
        error = null
        commitUncertain = true
    }

    fun applyLoadAndPreview(outcome: LoadPreviewOutcome, onFailure: (Exception) -> Unit) {
        commitResult = null
        commitUncertain = false
        previewExpired = false
        visibleLimit = 30
        newEntityLimit = 8
        selectedFile = outcome.file
        preview = outcome.preview
        if (outcome.failure != null) {
            onFailure(outcome.failure)
        } else {
            error = null
            val summary = outcome.preview?.summary
            filter = if (summary != null && summary.errorRows > 0) RowFilter.Errors else RowFilter.All
        }
    }

    fun applyPreviewOnly(result: ImportPreview) {
        error = null
        commitResult = null
        commitUncertain = false
        previewExpired = false
        visibleLimit = 30
        newEntityLimit = 8
        preview = result
        filter = if (result.summary.errorRows > 0) RowFilter.Errors else RowFilter.All
    }

    fun applyPreviewFailure(ex: Exception, onFailure: (Exception) -> Unit) {
        preview = null
        commitResult = null
        commitUncertain = false
        previewExpired = false
        onFailure(ex)
    }

    fun applyCommitSuccess(result: ImportCommitResult) {
        error = null
        commitUncertain = false
        previewExpired = false
        commitResult = result
    }

    fun applyCommitFailure(ex: Exception, onFailure: (Exception) -> Unit) {
        when {
            ex is LedgerHttpException && ex.status == 409 -> {
                commitUncertain = false
                previewExpired = true
                onFailure(ex)
            }
            ex is LedgerHttpException && ex.status == 422 -> {
                commitUncertain = false
                parseImportPreviewFromError(ex.rawBody)?.let { refreshed ->
                    preview = refreshed
                    filter = if (refreshed.summary.errorRows > 0) RowFilter.Errors else RowFilter.All
                }
                onFailure(ex)
            }
            else -> {
                // Only 200, 409, and 422 prove a definitive outcome; keep lock for 401/403/502/504/524/IO/etc.
                commitUncertain = true
                onFailure(ex)
            }
        }
    }

    fun clear() {
        selectedFile = null
        skipDuplicates = false
        preview = null
        commitResult = null
        commitUncertain = false
        previewExpired = false
        error = null
        filter = RowFilter.All
        visibleLimit = 30
        newEntityLimit = 8
        pendingTemplateToSave = null
        pendingTemplateAwaitingResult = null
    }
}

internal class FundsDraft(
    val requestId: String,
    kind: String,
    accountId: Int,
    date: String
) {
    var kind by mutableStateOf(kind)
    var accountId by mutableStateOf(accountId)
    var targetAccountId by mutableStateOf<Int?>(null)
    var productId by mutableStateOf<Int?>(null)
    var date by mutableStateOf(date)
    var currency by mutableStateOf("CNY")
    var otherCurrency by mutableStateOf("USD")
    var amount by mutableStateOf("")
    var received by mutableStateOf("")
    var note by mutableStateOf("")
}

internal class LedgerFlowStore(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) : ViewModel() {
    val operation = LedgerOperation(scope)
    var navigation = LedgerNavigation(this)
        private set
    private var activeSessionKey: String? = null
    var selectedLedger by mutableStateOf<Int?>(null)
    var selectedExplicitly by mutableStateOf(false)
    var selectedProduct by mutableStateOf<Int?>(null)
    var addRoute by mutableStateOf<AddRoute?>(null)
    var addRouteLedgerId by mutableStateOf<Int?>(null)
    var importCommitted by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    private var deferredValuationRevision: Int? = null
    var pendingNotice by mutableStateOf<String?>(null)
    var pendingExpired by mutableStateOf(false)
    private val importSessions = mutableMapOf<Int, BatchImportSession>()
    private val fundsDrafts = mutableMapOf<Pair<Int, Boolean>, FundsDraft>()

    fun bindSession(sessionKey: String) {
        if (activeSessionKey != null && activeSessionKey != sessionKey) {
            navigation = LedgerNavigation(this)
            selectedLedger = null
            selectedExplicitly = false
            selectedProduct = null
            addRoute = null
            addRouteLedgerId = null
            importCommitted = false
            deferredValuationRevision = null
            pendingExpired = false
            pendingNotice = null
            importSessions.clear()
            fundsDrafts.clear()
        }
        activeSessionKey = sessionKey
    }

    fun openAddRoute(route: AddRoute, ledgerId: Int?) {
        addRoute = route
        addRouteLedgerId = if (route.requiresRecord()) ledgerId else null
        importCommitted = false
    }

    fun navigateAddRouteTo(route: AddRoute?, ledgerId: Int?) {
        addRoute = route
        addRouteLedgerId = if (route != null && route.requiresRecord()) ledgerId else null
        if (route == null) {
            importCommitted = false
            if (deferredValuationRevision == revision) revision++
            deferredValuationRevision = null
        }
    }

    fun valuationCompleted() {
        // Replacing PageRows while editing would unmount the form and lose its inputs.
        if (addRoute == null) revision++ else deferredValuationRevision = revision
    }

    fun resolveActiveAddRoute(context: LedgerContext?, canRecord: Boolean): AddRoute? {
        val route = addRoute ?: return null
        if (context == null || !route.allowedIn(context)) return null
        if (route.requiresRecord()) {
            if (!canRecord) return null
            if (addRouteLedgerId != null && addRouteLedgerId != context.ledgerId) return null
        }
        return route
    }

    fun switchTo(target: LedgerContext, currentLedgerId: Int? = selectedLedger) {
        clearImportSessionIfNotUncertain(currentLedgerId)
        navigateAddRouteTo(null, currentLedgerId)
        pendingNotice = null
        selectedLedger = target.ledgerId
        selectedExplicitly = true
        selectedProduct = null
    }

    fun importSession(ledgerId: Int): BatchImportSession =
        importSessions.getOrPut(ledgerId) { BatchImportSession() }

    fun clearImportSession(ledgerId: Int) {
        importSessions.remove(ledgerId)
    }

    fun fundsDraft(
        ledgerId: Int,
        checking: Boolean,
        defaultKind: String,
        defaultAccountId: Int,
        defaultDate: String
    ): FundsDraft = fundsDrafts.getOrPut(ledgerId to checking) {
        FundsDraft(
            requestId = java.util.UUID.randomUUID().toString(),
            kind = defaultKind,
            accountId = defaultAccountId,
            date = defaultDate
        )
    }

    fun clearFundsDraft(ledgerId: Int, checking: Boolean) {
        fundsDrafts.remove(ledgerId to checking)
    }

    /** Clear normal preview buffers when exiting import flow, while keeping any uncertain batch locked. */
    fun clearImportSessionIfNotUncertain(ledgerId: Int?) {
        if (ledgerId != null && !hasUncertainImport(ledgerId)) {
            importSessions.remove(ledgerId)
        }
    }

    fun hasUncertainImport(ledgerId: Int?): Boolean =
        ledgerId != null && importSessions[ledgerId]?.commitUncertain == true

    fun reportFailure(error: Exception, show: (String) -> Unit) {
        if (error is LedgerHttpException && error.status == 401) pendingExpired = true
        else show(error.ledgerMessage())
    }

    override fun onCleared() {
        scope.cancel()
        super.onCleared()
    }
}
