package com.example.myapplication.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class LedgerSnapshot(val accountId: Int, val productId: Int, val date: String, val data: JSONObject)

/** Synchronous business interface. UI callers schedule disk and HTTP via [ledgerIo]. */
class RemoteLedgerRepository(internal val api: LedgerApi) : LedgerRepository {
    override val today: String
        get() = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date())

    fun appReleases() = api.appReleases()
    fun downloadApk(version: String, targetFile: java.io.File, expectedSha256: String, onProgress: (Long, Long) -> Unit) =
        api.downloadApk(version, targetFile, expectedSha256, onProgress)

    fun devices() = api.devices()
    fun endSessions(id: String?) = api.endSessions(id)
    fun changePassword(current: String, next: String) = api.changePassword(current, next)
    fun pendingInvites(context: LedgerContext) = api.pendingInvites(ledgerId(context))
    fun cancelInvite(context: LedgerContext, id: String) = api.cancelInvite(ledgerId(context), id)
    fun updateAccount(context: LedgerContext, id: Int, name: String, platform: String) =
        api.updateAccount(ledgerId(context), id, name, platform)

    override fun ledgers() = api.ledgers()
    override fun createLedger(name: String) = api.createLedger(name)
    override fun accounts(context: LedgerContext, ledgerIds: List<Int>?) =
        readLedgers(context, ledgerIds).flatMap(api::accounts)
    override fun addAccount(context: LedgerContext, name: String, platform: String) =
        api.addAccount(ledgerId(context), name, platform)

    override fun previewFx(currency: String, date: String) =
        if (currency == "CNY") "1" else api.previewFx(currency, date)

    override fun products() = api.products()
    override fun addProduct(context: LedgerContext, input: ProductInput) = api.addProduct(ledgerId(context), input)
    private fun valuationLedger(context: LedgerContext): Int {
        require(context.permits(LedgerAction.Value)) { "仅账本所有者可发起估值" }
        return ledgerId(context)
    }

    override fun requestValuation(context: LedgerContext) = api.requestValuation(valuationLedger(context))
    override fun valuationStatus(context: LedgerContext, jobId: Int) = api.valuationStatus(valuationLedger(context), jobId)
    override fun portfolio(context: LedgerContext, accountId: Int?) = api.portfolio(context.ledgerId, accountId)
    override fun trades(context: LedgerContext, ledgerIds: List<Int>?) =
        readLedgers(context, ledgerIds).flatMap(api::trades)
        .sortedWith(compareByDescending<Trade> { it.input.date }.thenByDescending { it.id })

    override fun save(context: LedgerContext, input: TradeInput, correctionId: Int?,
                      revision: String?, requestId: String) =
        api.save(ledgerId(context), input, correctionId, revision, requestId)

    override fun deleteTrade(context: LedgerContext, tradeId: Int, revision: String) = api.deleteTrade(ledgerId(context), tradeId, revision)
    override fun grants(context: LedgerContext) = api.grants(ledgerId(context))
    override fun invite(context: LedgerContext) = api.invite(ledgerId(context))
    override fun revoke(context: LedgerContext, userId: Int) = api.revoke(ledgerId(context), userId)
    override fun export(context: LedgerContext, filter: ExportFilter) = api.export(ledgerId(context), filter)
    fun snapshots(context: LedgerContext, date: String) = api.snapshots(ledgerId(context), date)

    override fun redeem(code: String): LedgerContext {
        val (id, role) = api.redeem(code)
        return LedgerContext("家人账本", id, role)
    }

    private fun readLedgers(context: LedgerContext, ids: List<Int>?) =
        context.ledgerId?.let(::listOf) ?: ids ?: ledgers().map { it.id }
    private fun ledgerId(context: LedgerContext) = requireNotNull(context.ledgerId) { "请选择一个账本" }
}

internal suspend fun <T> ledgerIo(block: () -> T): T = withContext(Dispatchers.IO) { block() }
