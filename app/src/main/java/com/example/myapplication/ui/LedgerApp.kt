@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.example.myapplication.LedgerSystemBars
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

internal data class Editor(
    val kind: TradeKind = TradeKind.buy,
    val productId: Int? = null,
    val accountId: Int? = null,
    val trade: Trade? = null,
    val requestId: String = java.util.UUID.randomUUID().toString()
)

private val family = LedgerContext("家庭总览", null, "viewer")

private data class LedgerScreenData(
    val contexts: List<LedgerContext>, val context: LedgerContext, val accounts: List<Account>,
    val portfolio: Portfolio, val trades: List<Trade>, val products: List<Product>, val grants: List<Grant>
)

@Composable
internal fun RefreshIcon(spinning: Boolean) {
    val angle = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(spinning) {
        if (spinning) {
            angle.animateTo(360f, infiniteRepeatable(tween(760, easing = LinearEasing)))
        } else if (angle.value > 0f) {
            angle.animateTo(360f, VestioMotion.reveal())
            angle.snapTo(0f)
        }
    }
    AppIcon(VestioIcon.Refresh, tier = IconTier.Sm, modifier = Modifier.graphicsLayer { rotationZ = angle.value })
}

@Composable
fun LedgerApp(
    repository: LedgerRepository, modeLabel: String = "离线演示",
    sessionKey: String = "default",
    onConnection: () -> Unit = {}, onExpired: (String?) -> Unit = {}
) {
    val contextActivity = LocalContext.current as? ComponentActivity
    val flowStore = remember(contextActivity) {
        contextActivity?.let { ViewModelProvider(it)[LedgerFlowStore::class.java] } ?: LedgerFlowStore()
    }
    flowStore.bindSession(sessionKey)
    val settings = LocalContext.current.getSharedPreferences("ledger_display", 0)
    var dark by rememberSaveable { mutableStateOf(settings.getBoolean("dark", false)) }
    var redUp by rememberSaveable { mutableStateOf(settings.getBoolean("red_up", true)) }
    var hidden by rememberSaveable { mutableStateOf(settings.getBoolean("hidden", false)) }
    LedgerSystemBars(dark)
    LaunchedEffect(dark, redUp, hidden) {
        settings.edit().putBoolean("dark", dark).putBoolean("red_up", redUp).putBoolean("hidden", hidden).apply()
    }
    var page by rememberSaveable { mutableStateOf(Page.Assets) }
    var funds by rememberSaveable { mutableStateOf(false) }
    var historyClosed by rememberSaveable { mutableStateOf(false) }
    val alertsPrefKey = "dismissed_alerts_$sessionKey"
    val savedAlerts = remember(alertsPrefKey) { settings.getStringSet(alertsPrefKey, emptySet()).orEmpty() }
    var dismissedAlerts by remember(alertsPrefKey) {
        mutableStateOf(normalizeDismissedAlerts(savedAlerts))
    }
    fun saveDismissedAlerts(keys: Set<String>) {
        dismissedAlerts = keys
        settings.edit().putStringSet(alertsPrefKey, keys).apply()
    }
    LaunchedEffect(alertsPrefKey) {
        if (savedAlerts != dismissedAlerts) saveDismissedAlerts(dismissedAlerts)
    }
    var switching by rememberSaveable { mutableStateOf(false) }
    var showQuickAdd by rememberSaveable { mutableStateOf(false) }
    var confirmLeaveUncertain by remember { mutableStateOf(false) }
    val operation = flowStore.operation
    var snapshot by remember(repository) { mutableStateOf<LedgerScreenData?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(repository, flowStore.selectedLedger, flowStore.selectedExplicitly, flowStore.revision) {
        loading = true
        loadError = null
        val desiredLedger = flowStore.selectedLedger
        val explicitlySelected = flowStore.selectedExplicitly
        try {
            snapshot = ledgerIo {
                val ledgers = repository.ledgers().map { LedgerContext(it.name, it.id, it.role) }
                val owners = ledgers.filter { it.role == "owner" }
                val contexts = owners + family + ledgers.filter { it.role != "owner" }
                val context = if (explicitlySelected) contexts.firstOrNull { it.ledgerId == desiredLedger } ?: family
                else owners.firstOrNull() ?: family
                val portfolio = repository.portfolio(context)
                LedgerScreenData(
                    contexts, context, repository.accounts(context), portfolio, repository.trades(context),
                    repository.products(), if (context.permits(LedgerAction.Invite)) repository.grants(context) else emptyList()
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is LedgerHttpException && error.status in listOf(401, 403, 404)) snapshot = null
            if (error is LedgerHttpException && error.status == 401) onExpired(null)
            else loadError = error.ledgerMessage()
        } finally {
            loading = false
            refreshing = false
        }
    }

    val data = snapshot?.takeIf {
        !flowStore.selectedExplicitly || it.context.ledgerId == flowStore.selectedLedger ||
            (!loading && it.context == family && it.contexts.none { choice -> choice.ledgerId == flowStore.selectedLedger })
    }
    val contexts = snapshot?.contexts.orEmpty()
    val context = data?.context ?: family
    val owner = contexts.firstOrNull { it.permits(LedgerAction.Record) }
    val canRecord = data != null && context.permits(LedgerAction.Record)
    val ready = !loading && !operation.busy && loadError == null
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(flowStore.pendingNotice) {
        flowStore.pendingNotice?.let {
            snackbar.showSnackbar(it)
            flowStore.pendingNotice = null
        }
    }
    LaunchedEffect(flowStore.pendingExpired) {
        if (flowStore.pendingExpired) {
            flowStore.pendingExpired = false
            onExpired(null)
        }
    }
    LaunchedEffect(canRecord) {
        if (!canRecord) showQuickAdd = false
    }

    fun switchTo(target: LedgerContext) {
        flowStore.switchTo(target, context.ledgerId)
        confirmLeaveUncertain = false
        showQuickAdd = false
        switching = false
    }
    fun handleFailure(error: Exception, show: (String) -> Unit) = flowStore.reportFailure(error, show)
    fun inspect(productId: Int) {
        flowStore.selectedProduct = productId
    }

    var showAlerts by remember(context.ledgerId) { mutableStateOf(false) }
    val alerts = remember(data, context.ledgerId, dismissedAlerts) {
        valuationAlerts(
            data?.portfolio?.positions.orEmpty(), context.ledgerId, dismissedAlerts, data?.portfolio?.closed_positions.orEmpty()
        )
    }
    fun restoreAlerts(keys: List<String>) = saveDismissedAlerts(dismissedAlerts - keys.toSet())
    var valuing by remember(repository, context.ledgerId) { mutableStateOf(false) }
    LaunchedEffect(repository, context.ledgerId, valuing) {
        if (!valuing || !canRecord) return@LaunchedEffect
        try {
            val result = withTimeoutOrNull(90_000L) {
                var job = ledgerIo { repository.requestValuation(context) }
                while (job.status == "running" || job.status == "queued") {
                    delay(1_200L)
                    job = ledgerIo { repository.valuationStatus(context, job.id) }
                }
                job
            }
            if (result?.status == "completed") flowStore.revision++
            flowStore.pendingNotice = result?.message ?: "等待估值超时，请稍后重试"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFailure(error) { flowStore.pendingNotice = it }
        } finally {
            valuing = false
        }
    }

    val activeAddRoute = flowStore.resolveActiveAddRoute(data?.context, canRecord)
    val inspecting = flowStore.selectedProduct != null
    val editTrade: (Editor) -> Unit = { req ->
        if (ready && canRecord) {
            flowStore.openAddRoute(AddRoute.Trade(req, fromHub = false), context.ledgerId)
        }
    }

    val inspectedPosition = remember(data, flowStore.selectedProduct) {
        val pid = flowStore.selectedProduct ?: return@remember null
        data?.portfolio?.let { p ->
            p.positions.firstOrNull { it.product_id == pid }
                ?: p.closed_positions.firstOrNull { it.product_id == pid }
                ?: p.positions.firstOrNull()
                ?: p.closed_positions.firstOrNull()
        }
    }
    LaunchedEffect(inspecting, inspectedPosition?.product_id) {
        if (inspecting && inspectedPosition != null && flowStore.selectedProduct != inspectedPosition.product_id) {
            flowStore.selectedProduct = inspectedPosition.product_id
        } else if (inspecting && data != null && inspectedPosition == null) {
            flowStore.selectedProduct = null
        }
    }

    val detailHeader: DetailHeaderInfo? = when {
        activeAddRoute != null -> DetailHeaderInfo(
            title = activeAddRoute.title(),
            ledgerBadge = context.name
        )
        inspecting -> DetailHeaderInfo(
            title = inspectedPosition?.name ?: "标的核对",
            code = inspectedPosition?.code,
            assetKind = inspectedPosition?.kind,
            actionLabel = if (canRecord && ready && inspectedPosition != null) {
                if (inspectedPosition.kind == AssetKind.money) "更新余额" else "+ 记一笔"
            } else null,
            onAction = if (canRecord && ready && inspectedPosition != null) {
                {
                    val kind = if (inspectedPosition.kind == AssetKind.money) TradeKind.money_update else TradeKind.buy
                    val activeIds = data?.accounts.orEmpty().filterNot { it.archived }.map { it.id }.toSet()
                    val preferredAccountId = inspectedPosition.accounts.firstOrNull { it.account_id in activeIds }?.account_id
                        ?: inspectedPosition.accounts.firstOrNull()?.account_id
                    editTrade(Editor(kind, inspectedPosition.product_id, preferredAccountId))
                }
            } else null
        )
        else -> null
    }

    val topSubtitle = remember(page, data, hidden, modeLabel) {
        if (page == Page.Settings) "$modeLabel · 维序 Vestio"
        else {
            val portfolio = data?.portfolio
            val parts = buildList {
                portfolio?.usd_cny?.value?.let { add("USD ${formatAmount(it, hidden, digits = 4)}") }
                portfolio?.hkd_cny?.value?.let { add("HKD ${formatAmount(it, hidden, digits = 4)}") }
            }
            if (parts.isNotEmpty()) parts.joinToString(" · ") else modeLabel
        }
    }

    fun exitCurrentAddRoute() {
        val route = activeAddRoute ?: return
        if (route is AddRoute.BatchImport) {
            flowStore.clearImportSessionIfNotUncertain(context.ledgerId)
        }
        val previous = route.navigateBack(flowStore.importCommitted)
        flowStore.navigateAddRouteTo(previous, context.ledgerId)
    }
    fun goBack() {
        if (operation.busy) return
        val route = activeAddRoute
        if (route != null) {
            if (route is AddRoute.BatchImport && flowStore.hasUncertainImport(context.ledgerId)) {
                confirmLeaveUncertain = true
                return
            }
            exitCurrentAddRoute()
        } else if (inspecting) {
            flowStore.selectedProduct = null
        } else {
            historyClosed = false
            page = Page.Assets
        }
    }
    BackHandler((detailHeader != null || page != Page.Assets) && !switching && !showAlerts && !showQuickAdd && !confirmLeaveUncertain) {
        goBack()
    }

    MyApplicationTheme(darkTheme = dark, redUp = redUp) {
        val configuration = LocalConfiguration.current
        val compact = configuration.screenWidthDp < 384 * configuration.fontScale
        val refreshState = rememberPullToRefreshState()
        val colors = MaterialTheme.colorScheme
        val updates = (repository as? RemoteLedgerRepository)?.let { key(it) { updateSession(it) { onExpired(null) } } }
        val mainPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp)
        val detailPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp)

        CompositionLocalProvider(
            LocalUpdates provides updates,
            LocalContentColor provides colors.onSurface,
            LocalPagePadding provides mainPadding
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(colors.background)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            ) {
                Column(Modifier.fillMaxSize()) {
                    VestioTopBar(
                        detail = detailHeader,
                        ledger = context.name,
                        subtitle = topSubtitle,
                        readOnly = data != null && !canRecord,
                        hidden = hidden,
                        alertCount = alerts.visible.size,
                        canSwitch = contexts.isNotEmpty() && !operation.busy,
                        canBack = !operation.busy,
                        onBack = ::goBack,
                        onTogglePrivacy = { hidden = !hidden },
                        onShowAlerts = { if (data != null) showAlerts = true },
                        onSwitchLedger = { switching = true }
                    )
                    if ((loading && !refreshing) || operation.busy || valuing) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = colors.primary,
                            trackColor = colors.outlineVariant
                        )
                    }
                    loadError?.let {
                        StatusBanner(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), warn = true)
                    }

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val hideUnderlying = activeAddRoute != null
                        val underlyingModifier = if (hideUnderlying) Modifier.layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            layout(child.width, child.height) {}
                        } else Modifier

                        PullToRefreshBox(
                            isRefreshing = refreshing,
                            state = refreshState,
                            onRefresh = {
                                if (!operation.busy && !loading && !refreshing && activeAddRoute == null) {
                                    refreshing = true
                                    flowStore.revision++
                                }
                            },
                            modifier = underlyingModifier.fillMaxSize(),
                            indicator = {
                                if (!operation.busy && activeAddRoute == null && (!loading || refreshing)) {
                                    PullToRefreshDefaults.Indicator(
                                        state = refreshState,
                                        isRefreshing = refreshing,
                                        modifier = Modifier.align(Alignment.TopCenter)
                                    )
                                }
                            }
                        ) {
                            if (data != null) {
                                val mainModifier = if (inspecting) Modifier.layout { measurable, constraints ->
                                    val child = measurable.measure(constraints)
                                    layout(child.width, child.height) {}
                                } else Modifier
                                Box(mainModifier.fillMaxSize()) {
                                    key(context.ledgerId) {
                                        when (page) {
                                            Page.Assets -> AssetsPage(
                                                context = context,
                                                portfolio = data.portfolio,
                                                accounts = data.accounts,
                                                hidden = hidden,
                                                compact = compact,
                                                remote = repository is RemoteLedgerRepository,
                                                trend = if (hidden) null else rememberOverviewTrend(
                                                    repository, context.ledgerId, flowStore.revision, ::handleFailure
                                                ),
                                                valuing = valuing,
                                                onValue = if (canRecord) ({ valuing = true }) else null,
                                                onHistory = { historyClosed = true; funds = false; page = Page.Activity },
                                                onPrivacy = { hidden = !hidden },
                                                onInspect = ::inspect,
                                                onEdit = editTrade,
                                                onAddAccount = {
                                                    if (ready && canRecord) flowStore.openAddRoute(
                                                        AddRoute.SetupForm(Setup.Account, fromHub = false), context.ledgerId
                                                    )
                                                },
                                                onRedeem = {
                                                    if (ready) flowStore.openAddRoute(
                                                        AddRoute.SetupForm(Setup.Invite, fromHub = false), context.ledgerId
                                                    )
                                                }
                                            )
                                            Page.Analysis -> PerformancePage(
                                                repository = repository,
                                                id = context.ledgerId,
                                                revision = flowStore.revision,
                                                hidden = hidden,
                                                onPrivacy = { hidden = !hidden },
                                                onError = ::handleFailure
                                            )
                                            Page.Activity -> if (funds) {
                                                FundsPage(
                                                    repository = repository,
                                                    context = context,
                                                    accounts = data.accounts,
                                                    products = data.products,
                                                    hidden = hidden,
                                                    revision = flowStore.revision,
                                                    flowStore = flowStore,
                                                    operation = operation,
                                                    ready = ready,
                                                    onError = ::handleFailure,
                                                    notify = { flowStore.pendingNotice = it },
                                                    changed = { flowStore.revision++ },
                                                    onHistory = { funds = false }
                                                )
                                            } else {
                                                TradesPage(
                                                    trades = data.trades,
                                                    accounts = data.accounts,
                                                    products = data.products,
                                                    context = context,
                                                    hidden = hidden,
                                                    closed = data.portfolio.closed_positions,
                                                    initialClosed = historyClosed,
                                                    onInspect = ::inspect,
                                                    onEdit = editTrade,
                                                    onFunds = { historyClosed = false; funds = true }
                                                )
                                            }
                                            Page.Settings -> SettingsPage(
                                                repository = repository,
                                                context = context,
                                                contexts = data.contexts,
                                                accounts = data.accounts,
                                                grants = data.grants,
                                                dark = dark,
                                                redUp = redUp,
                                                hidden = hidden,
                                                onDark = { dark = it },
                                                onRedUp = { redUp = it },
                                                onHidden = { hidden = it },
                                                onSwitch = ::switchTo,
                                                owner = owner,
                                                onChange = { flowStore.revision++ },
                                                onSelectLedgerId = { targetId ->
                                                    if (targetId != null) {
                                                        flowStore.selectedLedger = targetId
                                                        flowStore.selectedExplicitly = true
                                                    } else {
                                                        flowStore.selectedLedger = null
                                                        flowStore.selectedExplicitly = false
                                                    }
                                                },
                                                notify = { flowStore.pendingNotice = it },
                                                operation = operation,
                                                ready = ready,
                                                onError = ::handleFailure,
                                                modeLabel = modeLabel,
                                                onConnection = onConnection,
                                                onExpired = onExpired,
                                                ignoredAlertCount = alerts.ignored.size,
                                                onRestoreAlerts = {
                                                    restoreAlerts(alerts.ignored.map { it.key })
                                                    flowStore.pendingNotice = "提示已恢复"
                                                },
                                                onCreateLedger = {
                                                    if (ready) flowStore.openAddRoute(
                                                        AddRoute.SetupForm(Setup.Ledger, fromHub = false), context.ledgerId
                                                    )
                                                },
                                                onAddAccount = {
                                                    if (ready && canRecord) flowStore.openAddRoute(
                                                        AddRoute.SetupForm(Setup.Account, fromHub = false), context.ledgerId
                                                    )
                                                },
                                                onAddProduct = {
                                                    if (ready && canRecord) flowStore.openAddRoute(
                                                        AddRoute.SetupForm(Setup.Product, fromHub = false), context.ledgerId
                                                    )
                                                },
                                                onRedeem = {
                                                    if (ready) flowStore.openAddRoute(
                                                        AddRoute.SetupForm(Setup.Invite, fromHub = false), context.ledgerId
                                                    )
                                                },
                                                onBatchImport = {
                                                    if (ready && canRecord) flowStore.openAddRoute(
                                                        AddRoute.BatchImport(fromHub = false), context.ledgerId
                                                    )
                                                }
                                            )
                                        }
                                    }
                                }
                                if (inspecting) CompositionLocalProvider(LocalPagePadding provides detailPadding) {
                                    VerifyPage(
                                        portfolio = data.portfolio,
                                        trades = data.trades,
                                        selectedId = flowStore.selectedProduct,
                                        hidden = hidden,
                                        context = context,
                                        repository = repository,
                                        revision = flowStore.revision,
                                        onError = ::handleFailure,
                                        ledgerNames = data.contexts.mapNotNull { c -> c.ledgerId?.let { it to c.name } }.toMap(),
                                        onSelect = { flowStore.selectedProduct = it },
                                        onEdit = editTrade
                                    )
                                }
                            } else {
                                Column(
                                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(mainPadding),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    if (!loading) {
                                        BentoCard(padding = PaddingValues(16.dp), spacing = 10.dp) {
                                            SectionTitle("未能加载账本数据")
                                            Meta(loadError ?: "下拉刷新以重试连接，或修改服务器与数据源设置。")
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                PrimaryButton(
                                                    onClick = { flowStore.revision++ },
                                                    modifier = Modifier.weight(1f)
                                                ) { Text("重试加载") }
                                                BentoOutlinedButton(
                                                    onClick = onConnection,
                                                    modifier = Modifier.weight(1f),
                                                    minHeight = 44.dp
                                                ) { Text("切换数据源 / 登录", style = NumericTextStyles.Label) }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (activeAddRoute != null && data != null) {
                            CompositionLocalProvider(LocalPagePadding provides detailPadding) {
                                when (activeAddRoute) {
                                    is AddRoute.Trade -> key(activeAddRoute.request.requestId) {
                                        TradeEditor(
                                            repository = repository,
                                            context = context,
                                            request = activeAddRoute.request,
                                            accounts = data.accounts.filterNot { it.archived },
                                            products = data.products,
                                            portfolio = data.portfolio,
                                            hidden = hidden,
                                            operation = operation,
                                            onError = ::handleFailure,
                                            onSaved = { message ->
                                                flowStore.revision++
                                                flowStore.navigateAddRouteTo(null, context.ledgerId)
                                                flowStore.pendingNotice = message
                                            }
                                        )
                                    }
                                    is AddRoute.SetupForm -> {
                                        val action = activeAddRoute.action
                                        SetupPage(
                                            action = action,
                                            knownPlatforms = data.accounts.map { it.platform }.distinct(),
                                            operation = operation,
                                            onError = ::handleFailure,
                                            onBack = ::goBack,
                                            submit = { values, kind ->
                                                when (action) {
                                                    Setup.Account -> {
                                                        repository.addAccount(context, values[0], values[1])
                                                        null
                                                    }
                                                    Setup.Product -> {
                                                        val usStock = kind == AssetKind.us_stock
                                                        repository.addProduct(
                                                            context,
                                                            ProductInput(
                                                                if (kind == AssetKind.hk_stock) "HK"
                                                                else if (usStock) values[2].replace(" ", "").uppercase(Locale.ROOT).ifEmpty { "NASDAQ" }
                                                                else "FUND",
                                                                values[1].replace(" ", "").uppercase(Locale.ROOT),
                                                                values[0],
                                                                kind,
                                                                if (kind == AssetKind.hk_stock) "HKD" else if (usStock) "USD" else "CNY"
                                                            )
                                                        )
                                                        null
                                                    }
                                                    Setup.Ledger -> repository.createLedger(values.single()).let { LedgerContext(it.name, it.id, it.role) }
                                                    Setup.Invite -> repository.redeem(values.single())
                                                }
                                            },
                                            onSaved = { target ->
                                                flowStore.navigateAddRouteTo(null, context.ledgerId)
                                                flowStore.revision++
                                                target?.let { flowStore.switchTo(it, context.ledgerId) }
                                                flowStore.pendingNotice = when (action) {
                                                    Setup.Account -> "已添加投资账户"
                                                    Setup.Product -> "已登记标的"
                                                    Setup.Ledger -> "已创建账本"
                                                    Setup.Invite -> "已兑换邀请码"
                                                }
                                            }
                                        )
                                    }
                                    is AddRoute.BatchImport -> {
                                        val ledgerKey = context.ledgerId ?: -1
                                        BatchImportPage(
                                            repository = repository,
                                            context = context,
                                            flowStore = flowStore,
                                            session = flowStore.importSession(ledgerKey),
                                            hidden = hidden,
                                            ready = ready,
                                            onFinish = {
                                                flowStore.clearImportSession(ledgerKey)
                                                flowStore.navigateAddRouteTo(null, context.ledgerId)
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
                        )
                    }

                    if (detailHeader == null) {
                        VestioBottomBar(
                            page = page,
                            canRecord = canRecord,
                            ready = ready,
                            busy = operation.busy,
                            onSelect = { historyClosed = false; page = it },
                            onAdd = { if (canRecord && ready) showQuickAdd = true }
                        )
                    }
                }
            }

            if (showQuickAdd && canRecord && ready) {
                QuickAddSheet(
                    onDismiss = { showQuickAdd = false },
                    onSelect = { route -> flowStore.openAddRoute(route, context.ledgerId) }
                )
            }

            if (showAlerts && data != null) {
                AlertCenter(
                    alerts = alerts,
                    dismiss = { saveDismissedAlerts(dismissedAlerts + it) },
                    restore = ::restoreAlerts,
                    inspect = ::inspect,
                    close = { showAlerts = false }
                )
            }

            if (switching) {
                BentoSheet(onDismissRequest = { switching = false }) {
                    Column(
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("切换账本", style = NumericTextStyles.Section, color = colors.onSurface)
                        Spacer(Modifier.height(4.dp))
                        contexts.forEachIndexed { index, option ->
                            val selected = option == context
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(if (selected) colors.background else Color.Transparent)
                                    .border(
                                        1.dp,
                                        if (selected) colors.outlineVariant else Color.Transparent,
                                        MaterialTheme.shapes.medium
                                    )
                                    .clickable { switchTo(option) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        option.name,
                                        style = NumericTextStyles.Amount,
                                        color = colors.onSurface
                                    )
                                    Text(
                                        if (option.role == "owner") "所有者 · 可编辑" else "只读视角",
                                        style = NumericTextStyles.Meta,
                                        color = colors.onSurfaceVariant
                                    )
                                }
                                RadioButton(selected = selected, onClick = null)
                            }
                            if (index < contexts.lastIndex) BentoDivider()
                        }
                    }
                }
            }

            if (confirmLeaveUncertain) {
                AlertDialog(
                    modifier = bentoDialogRim(),
                    containerColor = bentoDialogSurface(),
                    onDismissRequest = { confirmLeaveUncertain = false },
                    title = { Text("当前导入批次待确认") },
                    text = { Text("上次提交尚未收到服务器确认，建议留在当前页面点击「重试导入」复用原批次凭据。即使暂时离开，系统也会为你保留当前账本的待重试批次。") },
                    confirmButton = {
                        PrimaryButton(onClick = { confirmLeaveUncertain = false }) { Text("留在当前页") }
                    },
                    dismissButton = {
                        LedgerTextButton(onClick = {
                            confirmLeaveUncertain = false
                            exitCurrentAddRoute()
                        }) { Text("暂时离开") }
                    }
                )
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String) = Text(text, style = NumericTextStyles.Amount, color = MaterialTheme.colorScheme.onSurface)

@Composable
internal fun Meta(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, color = color, style = NumericTextStyles.Meta)

@Composable
internal fun NumberText(text: String, style: TextStyle = NumericTextStyles.Body, color: Color = Color.Unspecified) =
    Text(text, style = style, color = color)

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    content: @Composable RowScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val background by animateColorAsState(
        targetValue = if (pressed || hovered) LocalLedgerColors.current.primaryHover else MaterialTheme.colorScheme.primary,
        animationSpec = VestioMotion.micro(),
        label = "PrimaryBtnColor"
    )
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp).pressFeedback(interaction),
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        interactionSource = interaction,
        contentPadding = contentPadding,
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = background,
            contentColor = MaterialTheme.colorScheme.onPrimary
        ),
        content = content
    )
}

@Composable
internal fun LedgerTextButton(
    onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    TextButton(
        onClick = onClick,
        modifier = Modifier.pressFeedback(interaction),
        interactionSource = interaction,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.textButtonColors(
            containerColor = colors.background,
            contentColor = colors.onSurface
        ),
        content = content
    )
}

@Composable
internal fun LedgerCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    BentoCard(modifier = modifier, content = content)
}

@Composable
internal fun StatusBanner(
    text: String, modifier: Modifier = Modifier, warn: Boolean = false,
    onClick: (() -> Unit)? = null, onDismiss: (() -> Unit)? = null
) {
    val colors = LocalLedgerColors.current
    val bg = if (warn) colors.warnBg else colors.infoBg
    val ink = if (warn) colors.warn else colors.info
    val borderColor = if (warn) colors.warnStripe.copy(alpha = 0.35f) else colors.info.copy(alpha = 0.25f)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, MaterialTheme.shapes.small),
        color = bg,
        contentColor = ink,
        shape = MaterialTheme.shapes.small
    ) {
        Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            if (warn) Box(Modifier.width(3.dp).fillMaxHeight().background(colors.warnStripe))
            Spacer(Modifier.width(10.dp))
            AppIcon(if (warn) VestioIcon.Warn else VestioIcon.Info, tier = IconTier.Sm, tint = ink)
            Text(text, Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp), style = NumericTextStyles.Meta)
            if (onClick != null) TextButton(
                onClick,
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.textButtonColors(contentColor = ink)
            ) { Text("查看溯源", style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium)) }
            if (onDismiss != null) IconButton(
                onDismiss,
                modifier = Modifier.size(48.dp).semantics { contentDescription = "关闭提示" }
            ) {
                AppIcon(VestioIcon.Close, tier = IconTier.Sm, tint = ink)
            }
        }
    }
}

@Composable
internal fun Badge(text: String, ink: Color, background: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = NumericTextStyles.Micro.copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1)
    }
}

@Composable
internal fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options) { option ->
            val active = selected == option
            val shape = RoundedCornerShape(999.dp)
            Box(
                Modifier
                    .minimumInteractiveComponentSize()
                    .height(34.dp)
                    .clip(shape)
                    .background(if (active) colors.primary else colors.surface)
                    .border(
                        1.dp,
                        if (active) colors.primary else colors.outlineVariant,
                        shape
                    )
                    .clickable { onSelect(option) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label(option),
                    style = NumericTextStyles.Meta.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun ValueRow(label: String, value: String, color: Color = Color.Unspecified) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = NumericTextStyles.Meta
        )
        Text(
            value,
            Modifier.weight(1.3f),
            style = NumericTextStyles.Label,
            color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else color,
            textAlign = androidx.compose.ui.text.style.TextAlign.End
        )
    }
}
