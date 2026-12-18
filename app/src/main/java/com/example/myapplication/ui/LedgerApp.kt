@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.lifecycle.ViewModelProvider
import androidx.compose.material3.pulltorefresh.*
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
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
    val modifier = Modifier.graphicsLayer { rotationZ = angle.value }
    AppIcon(VestioIcon.Refresh, tier = IconTier.Sm, modifier = modifier)
}

@Composable
fun LedgerApp(
    repository: LedgerRepository, modeLabel: String = "离线演示",
    sessionKey: String = "default",
    onConnection: () -> Unit = {}, onExpired: () -> Unit = {}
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
    SideEffect {
        settings.edit().putBoolean("dark", dark).putBoolean("red_up", redUp).putBoolean("hidden", hidden).apply()
    }
    var page by rememberSaveable { mutableStateOf(Page.Assets) }
    var funds by rememberSaveable { mutableStateOf(false) }
    var historyClosed by rememberSaveable { mutableStateOf(false) }
    var dismissedAlerts by rememberSaveable { mutableStateOf(listOf<String>()) }
    var switching by rememberSaveable { mutableStateOf(false) }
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
                LedgerScreenData(contexts, context, repository.accounts(context), portfolio, repository.trades(context),
                    repository.products(), if (context.permits(LedgerAction.Invite)) repository.grants(context) else emptyList())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is LedgerHttpException && error.status in listOf(401, 403, 404)) snapshot = null
            if (error is LedgerHttpException && error.status == 401) onExpired()
            else loadError = error.ledgerMessage()
        } finally {
            loading = false
            refreshing = false
        }
    }
    val data = snapshot?.takeIf { !flowStore.selectedExplicitly || it.context.ledgerId == flowStore.selectedLedger ||
        (!loading && it.context == family && it.contexts.none { choice -> choice.ledgerId == flowStore.selectedLedger }) }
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
            onExpired()
        }
    }
    fun switchTo(target: LedgerContext) {
        flowStore.switchTo(target, context.ledgerId)
        confirmLeaveUncertain = false
        switching = false
    }
    fun handleFailure(error: Exception, show: (String) -> Unit) = flowStore.reportFailure(error, show)
    fun inspect(productId: Int) {
        flowStore.selectedProduct = productId
    }
    var showAlerts by remember(context.ledgerId) { mutableStateOf(false) }
    val alerts = remember(data) { valuationAlerts(data?.portfolio?.positions.orEmpty(), context.ledgerId) }
    val visibleAlerts = filterAlerts(alerts, dismissedAlerts.toSet())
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
    val detailTitle = activeAddRoute?.title() ?: if (inspecting) "标的核对" else null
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
            page = Page.Assets
        }
    }
    BackHandler((detailTitle != null || page != Page.Assets) && !switching && !showAlerts && !confirmLeaveUncertain) {
        goBack()
    }

    MyApplicationTheme(darkTheme = dark, redUp = redUp) {
        val configuration = LocalConfiguration.current
        val compact = configuration.screenWidthDp < 384 * configuration.fontScale
        val density = LocalDensity.current
        val haze = rememberHazeState(blurEnabled = Build.VERSION.SDK_INT >= 31)
        val dock = remember(density, context.ledgerId, page, funds, inspecting, activeAddRoute != null) {
            DockScroll(density.density) { refreshing }
        }
        val refreshState = rememberPullToRefreshState()
        val insets = WindowInsets.systemBars.asPaddingValues()
        var topPx by remember { mutableIntStateOf(0) }
        val top = if (topPx == 0) insets.calculateTopPadding() + 56.dp else with(density) { topPx.toDp() }
        val navigation = insets.calculateBottomPadding()
        val dockBottom = navigation + DockHeight + 12.dp
        val bottom = if (detailTitle != null) navigation else dockBottom
        fun pagePadding(clearance: androidx.compose.ui.unit.Dp) = PaddingValues(
            start = 16.dp, end = 16.dp, top = top + 12.dp, bottom = clearance + 16.dp
        )
        val colors = MaterialTheme.colorScheme
        val updates = (repository as? RemoteLedgerRepository)?.let { key(it) { updateSession(it) } }
        CompositionLocalProvider(LocalUpdates provides updates, LocalContentColor provides colors.onSurface,
            LocalPagePadding provides pagePadding(dockBottom), LocalDockScroll provides dock) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                Box(Modifier.fillMaxSize().hazeSource(haze).ambient(dark)) {
                    val hideUnderlying = activeAddRoute != null
                    val underlyingModifier = if (hideUnderlying) Modifier.layout { measurable, constraints ->
                        val child = measurable.measure(constraints)
                        layout(child.width, child.height) {}
                    } else Modifier
                    PullToRefreshBox(
                        isRefreshing = refreshing, state = refreshState,
                        onRefresh = {
                            if (!operation.busy && !loading && !refreshing && activeAddRoute == null) {
                                dock.expand()
                                refreshing = true
                                flowStore.revision++
                            }
                        },
                        modifier = underlyingModifier.fillMaxSize(),
                        indicator = {
                            if (!operation.busy && activeAddRoute == null && (!loading || refreshing)) PullToRefreshDefaults.Indicator(
                                state = refreshState, isRefreshing = refreshing,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = top))
                        }
                    ) {
                        if (data != null) {
                            val editTrade: (Editor) -> Unit = { req ->
                                if (ready && canRecord) {
                                    flowStore.openAddRoute(AddRoute.Trade(req, fromHub = false), context.ledgerId)
                                }
                            }
                            // Keep the originating list, filters and unsaved form state while inspecting.
                            val main = if (inspecting) Modifier.layout { measurable, constraints ->
                                val child = measurable.measure(constraints)
                                layout(child.width, child.height) {}
                            } else Modifier.nestedScroll(dock)
                            Box(main.fillMaxSize()) {
                                key(context.ledgerId) {
                                    when (page) {
                                        Page.Assets -> AssetsPage(context, data.portfolio, data.accounts, hidden, compact,
                                            valuing = valuing, onValue = if (canRecord) ({ valuing = true }) else null,
                                            onHistory = { historyClosed = true; funds = false; page = Page.Activity }, onPrivacy = { hidden = !hidden }, onInspect = ::inspect, onEdit = editTrade,
                                            onAddAccount = { if (ready && canRecord) flowStore.openAddRoute(AddRoute.SetupForm(Setup.Account, fromHub = false), context.ledgerId) },
                                            onRedeem = { if (ready) flowStore.openAddRoute(AddRoute.SetupForm(Setup.Invite, fromHub = false), context.ledgerId) })
                                        Page.Analysis -> PerformancePage(repository, context.ledgerId, flowStore.revision, hidden,
                                            onPrivacy = { hidden = !hidden }, onError = ::handleFailure)
                                        Page.Activity -> if (funds) {
                                            FundsPage(repository, context, data.accounts, data.products, hidden, flowStore.revision, operation,
                                                ready, ::handleFailure, { flowStore.pendingNotice = it }, { flowStore.revision++ }, onHistory = { funds = false })
                                        } else {
                                            TradesPage(data.trades, data.accounts, data.products, context, hidden,
                                                data.portfolio.closed_positions, initialClosed = historyClosed,
                                                onInspect = ::inspect, onEdit = editTrade, onFunds = { funds = true })
                                        }
                                        Page.Settings -> SettingsPage(repository, context, data.contexts, data.accounts, data.grants,
                                            dark, redUp, hidden, { dark = it }, { redUp = it }, { hidden = it },
                                            ::switchTo, owner, onChange = { flowStore.revision++ }, notify = { flowStore.pendingNotice = it },
                                            operation = operation, ready = ready, onError = ::handleFailure, modeLabel = modeLabel, onExpired = onExpired, onRestoreAlerts = { dismissedAlerts = emptyList(); flowStore.pendingNotice = "提示已恢复" },
                                            onConnection = onConnection,
                                            onCreateLedger = { if (ready && canRecord) flowStore.openAddRoute(AddRoute.SetupForm(Setup.Ledger, fromHub = false), context.ledgerId) },
                                            onAddAccount = { if (ready && canRecord) flowStore.openAddRoute(AddRoute.SetupForm(Setup.Account, fromHub = false), context.ledgerId) },
                                            onAddProduct = { if (ready && canRecord) flowStore.openAddRoute(AddRoute.SetupForm(Setup.Product, fromHub = false), context.ledgerId) },
                                            onRedeem = { if (ready) flowStore.openAddRoute(AddRoute.SetupForm(Setup.Invite, fromHub = false), context.ledgerId) })
                                    }
                                }
                            }
                            if (inspecting) CompositionLocalProvider(LocalPagePadding provides pagePadding(navigation)) {
                                VerifyPage(
                                    data.portfolio, data.trades, flowStore.selectedProduct, hidden, context,
                                    repository, flowStore.revision, ::handleFailure,
                                    ledgerNames = data.contexts.mapNotNull { c -> c.ledgerId?.let { it to c.name } }.toMap(),
                                    onSelect = { flowStore.selectedProduct = it }, onEdit = editTrade
                                )
                            }
                        } else {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding(bottom))) {
                                if (!loading) Meta("下拉重试")
                            }
                        }
                    }

                    if (activeAddRoute != null && data != null) {
                        CompositionLocalProvider(LocalPagePadding provides pagePadding(navigation)) {
                            when (activeAddRoute) {
                                AddRoute.Hub -> AddHubPage(onSelect = { target ->
                                    flowStore.openAddRoute(target, context.ledgerId)
                                })
                                is AddRoute.Trade -> key(activeAddRoute.request.requestId) {
                                    TradeEditor(
                                        repository, context, activeAddRoute.request,
                                        data.accounts.filterNot { it.archived }, data.products, data.portfolio,
                                        hidden, operation, ::handleFailure,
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
                }
                Column(Modifier.fillMaxWidth().onSizeChanged { topPx = it.height }
                    .glass(RectangleShape, haze).statusBarsPadding()) {
                    LiquidHeader(
                        detailTitle = detailTitle,
                        ledger = context.name,
                        readOnly = data != null && !canRecord,
                        alertCount = visibleAlerts.size,
                        switching = switching,
                        canSwitch = contexts.isNotEmpty() && !operation.busy,
                        canBack = !operation.busy,
                        onBack = ::goBack,
                        showAlerts = { if (data != null) showAlerts = true },
                        switch = { switching = true }
                    )
                    if ((loading && !refreshing) || operation.busy || valuing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    loadError?.let { StatusBanner(it, Modifier.padding(horizontal = 16.dp), warn = true) }
                }
                if (detailTitle == null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
                    LiquidDock(haze, page, canRecord, ready, operation.busy, dock,
                        select = { historyClosed = false; page = it },
                        add = {
                            if (canRecord && ready) {
                                flowStore.openAddRoute(AddRoute.Hub, context.ledgerId)
                            }
                        })
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 8.dp))
            }
        }
        CompositionLocalProvider(LocalOverlayHaze provides haze) {
            if (showAlerts && data != null) AlertCenter(
                visibleAlerts, alerts.size - visibleAlerts.size,
                dismiss = { dismissedAlerts = dismissedAlerts + it },
                restore = { dismissedAlerts = dismissedAlerts - alerts.map { it.key }.toSet() },
                inspect = ::inspect, close = { showAlerts = false }
            )
            if (switching) GlassSheet(onDismissRequest = { switching = false }) {
                Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 18.dp)) {
                    SectionTitle("切换账本")
                    contexts.forEach { option ->
                        ListItem(
                            headlineContent = { Text(option.name) },
                            supportingContent = { Text(if (option.role == "owner") "所有者" else "只读") },
                            trailingContent = {
                                RadioButton(selected = option == context, onClick = null)
                            },
                            modifier = Modifier.fillMaxWidth().clickable { switchTo(option) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            if (confirmLeaveUncertain) {
                AlertDialog(
                    modifier = dialogRim(),
                    containerColor = glassOverlay(),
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
internal fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium)

@Composable
internal fun Meta(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, color = color, style = NumericTextStyles.Meta)

@Composable
internal fun NumberText(text: String, style: TextStyle = NumericTextStyles.Body, color: Color = Color.Unspecified) =
    Text(text, style = style, color = color)

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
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
    Button(onClick, modifier.pressFeedback(interaction), enabled, border = glassRim(), shape = MaterialTheme.shapes.small, interactionSource = interaction, contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = MaterialTheme.colorScheme.onPrimary), content = content)
}

@Composable
internal fun LedgerTextButton(
    onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    TextButton(onClick, Modifier.pressFeedback(interaction), interactionSource = interaction, enabled = enabled, shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.textButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .32f), contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
        content = content)
}

@Composable
internal fun LedgerCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().glass(MaterialTheme.shapes.large).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun StatusBanner(
    text: String, modifier: Modifier = Modifier, warn: Boolean = false,
    onClick: (() -> Unit)? = null, onDismiss: (() -> Unit)? = null
) {
    val colors = LocalLedgerColors.current
    val bg = if (warn) colors.warnBg else colors.infoBg
    val ink = if (warn) colors.warn else colors.info
    Surface(modifier.fillMaxWidth().glass(MaterialTheme.shapes.small, base = bg), color = Color.Transparent, contentColor = ink, shape = MaterialTheme.shapes.small) {
        Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            if (warn) Box(Modifier.width(3.dp).fillMaxHeight().background(colors.warnStripe))
            Spacer(Modifier.width(10.dp))
            AppIcon(if (warn) VestioIcon.Warn else VestioIcon.Info, tier = IconTier.Sm, tint = ink)
            Text(text, Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp), style = NumericTextStyles.Body)
            if (onClick != null) TextButton(onClick, shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.textButtonColors(contentColor = ink)) { Text("查看溯源") }
            if (onDismiss != null) IconButton(
                onDismiss,
                modifier = Modifier.size(36.dp).semantics { contentDescription = "关闭提示" }
            ) {
                AppIcon(VestioIcon.Close, tier = IconTier.Sm, tint = ink)
            }
        }
    }
}

@Composable
internal fun Badge(text: String, ink: Color, background: Color) {
    Surface(Modifier.glass(MaterialTheme.shapes.extraSmall, base = background), color = Color.Transparent, contentColor = ink, shape = MaterialTheme.shapes.extraSmall) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = NumericTextStyles.Meta)
    }
}

@Composable
internal fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options) { option ->
            val source = remember { MutableInteractionSource() }
            FilterChip(modifier = Modifier.pressFeedback(source), interactionSource = source, selected = selected == option, onClick = { onSelect(option) },
                label = { Text(label(option)) }, shape = MaterialTheme.shapes.extraSmall, border = glassRim(),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .72f),
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                ))
        }
    }
}

@Composable
internal fun ValueRow(label: String, value: String, color: Color = Color.Unspecified) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1.3f), style = NumericTextStyles.Body, color = color,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}
