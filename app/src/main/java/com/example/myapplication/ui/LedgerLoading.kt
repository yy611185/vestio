package com.example.myapplication.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import kotlinx.coroutines.CancellationException

internal val family = LedgerContext("家庭总览", null, "viewer")

/** One independently retriable read. An empty list means loaded, never loading or failed. */
internal class PageRows<T>(val label: String, private val fetch: () -> List<T>) {
    var rows by mutableStateOf<List<T>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var attempt by mutableIntStateOf(0)

    fun retry() {
        error = null
        attempt++
    }

    suspend fun load(onDenied: (LedgerHttpException) -> Unit) {
        if (rows != null || error != null) return
        try {
            rows = ledgerIo(fetch)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: Exception) {
            if (ex is LedgerHttpException && ex.status in listOf(401, 403, 404)) onDenied(ex)
            else error = ex.ledgerMessage()
        }
    }

    @Composable
    fun Request(needed: Boolean, onDenied: (LedgerHttpException) -> Unit) {
        if (needed) LaunchedEffect(this, attempt) { load(onDenied) }
    }
}

@Composable
internal fun ResourceStatus(resource: PageRows<*>) {
    val error = resource.error
    if (error == null) {
        Meta("正在读取${resource.label}…")
    } else {
        StatusBanner("${resource.label}加载失败 · $error", warn = true)
        LedgerTextButton(onClick = resource::retry) { Text("重试加载${resource.label}") }
    }
}

@Composable
internal fun RequireRows(vararg resources: PageRows<*>, content: @Composable () -> Unit) {
    val pending = resources.filter { it.rows == null }
    if (pending.isEmpty()) content()
    else Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        pending.forEach { ResourceStatus(it) }
    }
}

internal class LedgerScreenData(
    val contexts: List<LedgerContext>,
    val context: LedgerContext,
    val portfolio: Portfolio,
    repository: LedgerRepository
) {
    val accounts = PageRows("账户") { repository.accounts(context, portfolio.ledger_ids) }
    val products = PageRows("标的") { repository.products() }
    val trades = PageRows("流水") { repository.trades(context, portfolio.ledger_ids) }
    val grants = PageRows("共享成员") { repository.grants(context) }

    fun requiredRows(nav: LedgerNavigation, inspecting: Boolean, route: AddRoute?): Set<PageRows<*>> = buildSet {
        when (nav.page) {
            Page.Assets -> if (context.permits(LedgerAction.Record) && portfolio.positions.isEmpty()) add(accounts)
            Page.Analysis -> Unit
            Page.Activity -> {
                add(accounts)
                add(products)
                if (!nav.funds) add(trades)
            }
            Page.Settings -> when (nav.settings) {
                SettingsCategory.FamilySharing -> if (context.permits(LedgerAction.Invite)) add(grants)
                SettingsCategory.LedgersAndAccounts, SettingsCategory.DataAndExport ->
                    if (context.permits(LedgerAction.Record)) add(accounts)
                else -> Unit
            }
        }
        if (inspecting) add(trades)
        if (route is AddRoute.Trade) {
            add(accounts)
            add(products)
        }
        if (route is AddRoute.SetupForm && route.action == Setup.Account) add(accounts)
    }

    @Composable
    fun RequestRows(nav: LedgerNavigation, inspecting: Boolean, route: AddRoute?, onDenied: (LedgerHttpException) -> Unit) {
        val needed = requiredRows(nav, inspecting, route)
        accounts.Request(accounts in needed, onDenied)
        products.Request(products in needed, onDenied)
        trades.Request(trades in needed, onDenied)
        grants.Request(grants in needed, onDenied)
    }
}

internal fun loadOverview(repository: LedgerRepository, requested: Int?, explicit: Boolean): LedgerScreenData {
    val ledgers = repository.ledgers().map { LedgerContext(it.name, it.id, it.role) }
    val (owners, shared) = ledgers.partition { it.permits(LedgerAction.Record) }
    val contexts = owners + family + shared
    val context = if (explicit) contexts.firstOrNull { it.ledgerId == requested } ?: family
                  else owners.firstOrNull() ?: family
    val portfolio = repository.portfolio(context)
    return LedgerScreenData(contexts, context, portfolio, repository)
}

internal class OverviewState {
    var data by mutableStateOf<LedgerScreenData?>(null)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    private var generation = 0

    fun beginRead(): Int {
        loading = true
        error = null
        return ++generation
    }

    fun publish(request: Int, result: LedgerScreenData) {
        if (generation == request) data = result
    }

    fun deny(ex: Exception, onExpired: () -> Unit) {
        generation++
        data = null
        if (ex is LedgerHttpException && ex.status == 401) onExpired() else error = ex.ledgerMessage()
    }

    fun readFailure(ex: Exception, onExpired: () -> Unit, show: (String) -> Unit) {
        if (ex is LedgerScopeChanged || ex is LedgerHttpException &&
            (ex.status == 401 || ex.status == 403 || ex.status == 404 && ex.message == "账本不存在")) {
            deny(ex, onExpired)
        } else show(ex.ledgerMessage())
    }
}

/** Changing selection drops the old scope immediately. Only a same-ledger refresh may keep old data. */
@Composable
internal fun rememberOverview(
    repository: LedgerRepository, selected: Int?, explicit: Boolean, revision: Int,
    onExpired: () -> Unit, onComplete: () -> Unit
): OverviewState {
    val state = remember(repository, selected, explicit) { OverviewState() }
    LaunchedEffect(state, revision) {
        val request = state.beginRead()
        try {
            state.publish(request, ledgerIo { loadOverview(repository, selected, explicit) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (ex: Exception) {
            if (ex is LedgerHttpException && ex.status in listOf(401, 403, 404)) state.deny(ex, onExpired)
            else state.error = ex.ledgerMessage()
        } finally {
            state.loading = false
            onComplete()
        }
    }
    return state
}
