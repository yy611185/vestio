@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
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
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

private enum class Page(val title: String, val label: String, val icon: VestioIcon) {
    Assets("资产总览", "资产", VestioIcon.Overview),
    Analysis("收益分析", "分析", VestioIcon.Analysis),
    Verify("标的核对", "核对", VestioIcon.Verify),
    Trades("交易历史", "历史", VestioIcon.History),
    Funds("资金与对账", "资金", VestioIcon.Funds),
    Settings("设置", "设置", VestioIcon.Settings)
}

internal data class Editor(val kind: TradeKind = TradeKind.buy, val productId: Int? = null,
    val accountId: Int? = null, val trade: Trade? = null)

private val family = LedgerContext("家庭总览", null, "viewer")

private data class LedgerScreenData(
    val contexts: List<LedgerContext>, val context: LedgerContext, val accounts: List<Account>,
    val portfolio: Portfolio, val trades: List<Trade>, val products: List<Product>, val grants: List<Grant>
)

private enum class Setup { Account, Product, Ledger, Invite }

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
    onConnection: () -> Unit = {}, onExpired: () -> Unit = {}
) {
    val settings = LocalContext.current.getSharedPreferences("ledger_display", 0)
    var dark by rememberSaveable { mutableStateOf(settings.getBoolean("dark", false)) }
    var redUp by rememberSaveable { mutableStateOf(settings.getBoolean("red_up", true)) }
    var hidden by rememberSaveable { mutableStateOf(settings.getBoolean("hidden", false)) }
    SideEffect {
        settings.edit().putBoolean("dark", dark).putBoolean("red_up", redUp).putBoolean("hidden", hidden).apply()
    }
    var selectedLedger by rememberSaveable { mutableStateOf<Int?>(null) }
    var selectedExplicitly by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(Page.Assets) }
    var historyClosed by rememberSaveable { mutableStateOf(false) }
    var selectedProduct by rememberSaveable { mutableStateOf<Int?>(null) }
    var dismissedAlerts by rememberSaveable { mutableStateOf(listOf<String>()) }
    var switching by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var setup by rememberSaveable { mutableStateOf<Setup?>(null) }
    var editor by remember { mutableStateOf<Editor?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val operation = rememberLedgerOperation()
    var snapshot by remember(repository) { mutableStateOf<LedgerScreenData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, selectedLedger, selectedExplicitly, revision) {
        loading = true
        loadError = null
        val desiredLedger = selectedLedger
        val explicitlySelected = selectedExplicitly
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
        }
    }
    val data = snapshot?.takeIf { !selectedExplicitly || it.context.ledgerId == selectedLedger ||
        (!loading && it.context == family && it.contexts.none { choice -> choice.ledgerId == selectedLedger }) }
    val contexts = snapshot?.contexts.orEmpty()
    val context = data?.context ?: family
    val owner = contexts.firstOrNull { it.permits(LedgerAction.Record) }
    val canRecord = data != null && context.permits(LedgerAction.Record)
    val ready = !loading && !operation.busy && loadError == null
    val snackbar = remember { SnackbarHostState() }
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(notice) {
        notice?.let {
            snackbar.showSnackbar(it)
            notice = null
        }
    }
    fun switchTo(target: LedgerContext) {
        editor = null
        setup = null
        notice = null
        selectedLedger = target.ledgerId
        selectedExplicitly = true
        selectedProduct = null
        switching = false
        adding = false
    }
    fun handleFailure(error: Exception, show: (String) -> Unit) {
        if (error is LedgerHttpException && error.status == 401) onExpired()
        else show(error.ledgerMessage())
    }
    fun inspect(productId: Int) {
        selectedProduct = productId
        page = Page.Verify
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
            if (result?.status == "completed") revision++
            notice = result?.message ?: "等待估值超时，请稍后重试"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleFailure(error) { notice = it }
        } finally {
            valuing = false
        }
    }
    BackHandler(page != Page.Assets && editor == null && !switching && !adding && !operation.busy) { page = Page.Assets }

    MyApplicationTheme(darkTheme = dark, redUp = redUp) {
        val configuration = LocalConfiguration.current
        val compact = configuration.screenWidthDp < 384 * configuration.fontScale
        val showAdd = canRecord && ready && (page == Page.Assets || page == Page.Trades)
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                val spinning = loading || valuing
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.statusBarsPadding()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                BrandMark(compact = true)
                                Text("维序 Vestio", style = MaterialTheme.typography.titleLarge)
                            }
                            FilledTonalButton(shape = MaterialTheme.shapes.small, onClick = { switching = true }, enabled = contexts.isNotEmpty() && !operation.busy) {
                                AppIcon(VestioIcon.Layers, tier = IconTier.Xs)
                                Spacer(Modifier.width(6.dp))
                                Text(context.name + if (canRecord) "" else " · 只读")
                                Spacer(Modifier.width(4.dp))
                                val arrow = animateFloatAsState(if (switching) 180f else 0f, VestioMotion.switch(), label = "LedgerArrow")
                                AppIcon(VestioIcon.ChevronDown, tier = IconTier.Xs, modifier = Modifier.graphicsLayer { rotationZ = arrow.value })
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            LedgerTextButton(onClick = onConnection, enabled = !operation.busy) {
                                AppIcon(if (modeLabel.contains("在线")) VestioIcon.Cloud else VestioIcon.CloudOff, tier = IconTier.Sm)
                                Spacer(Modifier.width(4.dp))
                                Text(if (compact) modeLabel.take(2) else modeLabel)
                            }
                            LedgerTextButton(onClick = { showAlerts = true }, enabled = data != null) {
                                AppIcon(VestioIcon.Bell, tier = IconTier.Sm)
                                Spacer(Modifier.width(4.dp))
                                Text("提示")
                                AnimatedVisibility(visible = visibleAlerts.isNotEmpty()) {
                                    Row {
                                        Spacer(Modifier.width(4.dp))
                                        val colors = LocalLedgerColors.current
                                        Badge(visibleAlerts.size.toString(), colors.warn, colors.warnBg)
                                    }
                                }
                            }
                            if (compact && showAdd) PrimaryButton(
                                onClick = { adding = true }, contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                AppIcon(VestioIcon.Plus, tier = IconTier.Sm, strokeWidth = 2.1f)
                                Spacer(Modifier.width(4.dp))
                                Text("新增")
                            }
                            LedgerTextButton(onClick = { revision++ }, enabled = !loading && !operation.busy) {
                                RefreshIcon(spinning)
                                Spacer(Modifier.width(4.dp))
                                Text("刷新")
                            }
                        }
                        AnimatedVisibility(
                            visible = loading || operation.busy || valuing,
                            enter = VestioMotion.expand,
                            exit = VestioMotion.collapse
                        ) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        AnimatedVisibility(
                            visible = loadError != null,
                            enter = VestioMotion.expand,
                            exit = VestioMotion.collapse
                        ) {
                            loadError?.let { StatusBanner(it, Modifier.padding(horizontal = 16.dp), warn = true) }
                        }
                        AnimatedVisibility(
                            visible = data != null && !canRecord,
                            enter = VestioMotion.expand,
                            exit = VestioMotion.collapse
                        ) {
                            StatusBanner(
                                if (context.ledgerId == null) "家庭汇总为只读，包含你和家人共享的账本。"
                                else "你正在查看家人授权的只读账本。",
                                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                            )
                        }
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    Page.entries.forEach { destination ->
                        val selected = destination == page
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1.0f,
                            animationSpec = VestioMotion.reveal(),
                            label = "NavIconScale"
                        )
                        NavigationBarItem(
                            selected = selected, onClick = { historyClosed = false; page = destination }, enabled = !operation.busy,
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            icon = {
                                AppIcon(
                                    destination.icon,
                                    tier = IconTier.Lg,
                                    modifier = Modifier.graphicsLayer { scaleX = iconScale; scaleY = iconScale }
                                )
                            },
                            label = { Text(destination.label) }
                        )
                    }
                }
            },
            floatingActionButton = {
                androidx.compose.animation.AnimatedVisibility(!compact && showAdd,
                    enter = fadeIn(VestioMotion.reveal()) + androidx.compose.animation.scaleIn(VestioMotion.reveal(), .94f),
                    exit = fadeOut(VestioMotion.dismiss())) {
                    ExtendedFloatingActionButton(
                        shape = MaterialTheme.shapes.small,
                        text = { Text("新增") }, icon = { AppIcon(VestioIcon.Plus, tier = IconTier.Lg, strokeWidth = 2.1f) },
                        onClick = { if (showAdd) adding = true }, containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (data != null) {
                    val editTrade: (Editor) -> Unit = { if (ready) editor = it }
                    AnimatedContent(
                        targetState = context.ledgerId to page,
                        transitionSpec = {
                            if (initialState.first != targetState.first) {
                                fadeIn(VestioMotion.reveal()) togetherWith fadeOut(VestioMotion.dismiss())
                            } else {
                                val dir = if (targetState.second.ordinal >= initialState.second.ordinal) 1 else -1
                                (fadeIn(VestioMotion.reveal()) + slideInHorizontally(
                                    animationSpec = VestioMotion.reveal()
                                ) { fullWidth -> dir * (fullWidth / 16) }) togetherWith
                                    (fadeOut(VestioMotion.dismiss()) + slideOutHorizontally(VestioMotion.dismiss()) { fullWidth -> -dir * (fullWidth / 20) })
                            }
                        },
                        label = "LedgerPageTransition"
                    ) { (ledgerKey, targetPage) ->
                        key(ledgerKey) {
                            when (targetPage) {
                                Page.Assets -> AssetsPage(context, data.portfolio, data.accounts, hidden, compact,
                                    valuing = valuing, onValue = if (canRecord) ({ valuing = true }) else null,
                                    onHistory = { historyClosed = true; page = Page.Trades }, onPrivacy = { hidden = !hidden }, onInspect = ::inspect, onEdit = editTrade,
                                    onAddAccount = { if (ready) setup = Setup.Account }, onRedeem = { if (ready) setup = Setup.Invite })
                                Page.Analysis -> PerformancePage(repository, context.ledgerId, revision, hidden,
                                    onPrivacy = { hidden = !hidden }, onError = ::handleFailure)
                                Page.Verify -> VerifyPage(
                                    data.portfolio, data.trades, selectedProduct, hidden, context,
                                    ledgerNames = data.contexts.mapNotNull { c -> c.ledgerId?.let { it to c.name } }.toMap(),
                                    onSelect = { selectedProduct = it }, onEdit = editTrade
                                )
                                Page.Trades -> TradesPage(data.trades, data.accounts, data.products, context, hidden,
                                    compact, data.portfolio.closed_positions, initialClosed = historyClosed, onInspect = ::inspect, onEdit = editTrade)
                                Page.Funds -> key(context) {
                                    FundsPage(repository, context, data.accounts, data.products, hidden, revision, operation,
                                        ready, ::handleFailure, { notice = it }, { revision++ })
                                }
                                Page.Settings -> SettingsPage(repository, context, data.contexts, data.accounts, data.grants,
                                    dark, redUp, hidden, { dark = it }, { redUp = it }, { hidden = it },
                                    ::switchTo, owner, onChange = { revision++ }, notify = { notice = it },
                                    operation = operation, ready = ready, onError = ::handleFailure, modeLabel = modeLabel, onExpired = onExpired, onRestoreAlerts = { dismissedAlerts = emptyList(); notice = "提示已恢复" },
                                    onConnection = onConnection, onCreateLedger = { setup = Setup.Ledger },
                                    onAddAccount = { setup = Setup.Account }, onAddProduct = { setup = Setup.Product },
                                    onRedeem = { setup = Setup.Invite })
                            }
                        }
                    }
                }
            }
        }
        if (showAlerts && data != null) AlertCenter(
            visibleAlerts, alerts.size - visibleAlerts.size,
            dismiss = { dismissedAlerts = dismissedAlerts + it },
            restore = { dismissedAlerts = dismissedAlerts - alerts.map { it.key }.toSet() },
            inspect = ::inspect, close = { showAlerts = false }
        )
        if (adding && canRecord) ModalBottomSheet(
            onDismissRequest = { adding = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 18.dp)) {
                SectionTitle("新增")
                data class AddItem(val label: String, val subtitle: String, val icon: VestioIcon, val act: () -> Unit)
                listOf(
                    AddItem("记一笔", "记录买入、卖出、分红或货基更新", VestioIcon.PenLine) { editor = Editor() },
                    AddItem("新增标的", "登记美股、港股、基金或货基", VestioIcon.Candlestick) { setup = Setup.Product },
                    AddItem("新增账户", "添加券商或基金平台账户", VestioIcon.Building) { setup = Setup.Account },
                    AddItem("新增账本", "创建独立的投资账本", VestioIcon.FolderPlus) { setup = Setup.Ledger }
                ).forEachIndexed { index, item ->
                    ListItem(
                        leadingContent = {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                AppIcon(item.icon, tier = IconTier.Md, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        },
                        headlineContent = { Text(item.label) },
                        supportingContent = { Text(item.subtitle) },
                        modifier = Modifier.fillMaxWidth().clickable { adding = false; item.act() },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface)
                    )
                    if (index < 3) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        if (switching) ModalBottomSheet(onDismissRequest = { switching = false }) {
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
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface)
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        if (data != null && canRecord) editor?.let { request ->
            TradeEditor(repository, context, request, data.accounts.filterNot { it.archived }, data.products, data.portfolio, hidden,
                operation, ::handleFailure, onDismiss = { editor = null }, onSaved = { message ->
                    revision++
                    editor = null
                    notice = message
                })
        }
        val action = setup
        if (action != null && data != null && (canRecord || action in listOf(Setup.Ledger, Setup.Invite))) {
            SetupDialog(action, data.accounts.map { it.platform }.distinct(), operation, ::handleFailure, onDismiss = { setup = null },
                submit = { values, kind ->
                    when (action) {
                        Setup.Account -> {
                            repository.addAccount(context, values[0], values[1])
                            null
                        }
                        Setup.Product -> {
                            val usStock = kind == AssetKind.us_stock
                            repository.addProduct(context, ProductInput(
                                if (kind == AssetKind.hk_stock) "HK" else if (usStock) values[2].replace(" ", "").uppercase(Locale.ROOT).ifEmpty { "NASDAQ" } else "FUND",
                                values[1].replace(" ", "").uppercase(Locale.ROOT), values[0], kind, if (kind == AssetKind.hk_stock) "HKD" else if (usStock) "USD" else "CNY"))
                            null
                        }
                        Setup.Ledger -> repository.createLedger(values.single()).let { LedgerContext(it.name, it.id, it.role) }
                        Setup.Invite -> repository.redeem(values.single())
                    }
                },
                onSaved = { target ->
                    setup = null
                    revision++
                    target?.let(::switchTo)
                    notice = when (action) {
                        Setup.Account -> "已添加投资账户"
                        Setup.Product -> "已登记标的"
                        Setup.Ledger -> "已创建账本"
                        Setup.Invite -> "已兑换邀请码"
                    }
                })
        }
    }
}

@Composable
private fun SetupDialog(
    action: Setup, knownPlatforms: List<String>, operation: LedgerOperation, onError: (Exception, (String) -> Unit) -> Unit,
    onDismiss: () -> Unit, submit: (List<String>, AssetKind) -> LedgerContext?, onSaved: (LedgerContext?) -> Unit
) {
    val (title, labels) = when (action) {
        Setup.Account -> "添加投资账户" to listOf("账户名称", "平台")
        Setup.Product -> "登记标的" to listOf("名称", "代码", "市场（如 NASDAQ）")
        Setup.Ledger -> "创建账本" to listOf("账本名称")
        Setup.Invite -> "填写家人邀请码" to listOf("邀请码")
    }
    val values = remember(action) {
        mutableStateListOf(*Array(labels.size) { idx ->
            if (action == Setup.Product && idx == 2) "NASDAQ" else ""
        })
    }
    var kind by remember(action) { mutableStateOf(AssetKind.us_stock) }
    var error by remember(action) { mutableStateOf<String?>(null) }
    val platformPresets = remember(knownPlatforms) {
        (knownPlatforms + listOf("长桥证券", "IBKR", "支付宝", "广发基金")).distinct()
    }
    AlertDialog(onDismissRequest = { if (!operation.busy) onDismiss() }, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (action == Setup.Product) {
                Chips(AssetKind.entries, kind, { it.label }, { kind = it })
                Meta(if (kind == AssetKind.hk_stock) "自动匹配 HK 市场 · HKD · 如 00700 或 0700.HK"
                    else if (kind == AssetKind.us_stock) "自动使用 USD 核算 · 默认 NASDAQ" else "自动匹配 FUND 市场 · CNY · 六位基金代码")
            }
            val visible = if (action == Setup.Product && kind != AssetKind.us_stock) labels.take(2) else labels
            visible.forEachIndexed { index, label -> InputField(label, values[index], { values[index] = it }) }
            if (action == Setup.Account) {
                Meta("常用平台（点击填入）")
                Chips(platformPresets, values[1], { it }, { values[1] = it })
            }
            FormFeedback(error, operation.busy)
        }
    }, confirmButton = {
        PrimaryButton(enabled = !operation.busy, onClick = {
            val fields = values.map(String::trim)
            val productKind = kind
            error = null
            operation.run({ submit(fields, productKind) }, onSaved, { onError(it) { message -> error = message } })
        }) { Text("确认") }
    }, dismissButton = { LedgerTextButton(onClick = onDismiss, enabled = !operation.busy) { Text("取消") } })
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
    Button(onClick, modifier.pressFeedback(interaction), enabled, shape = MaterialTheme.shapes.small, interactionSource = interaction, contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = MaterialTheme.colorScheme.onPrimary), content = content)
}

@Composable
internal fun LedgerTextButton(
    onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    TextButton(onClick, Modifier.pressFeedback(interaction), interactionSource = interaction, enabled = enabled, shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
        content = content)
}

@Composable
internal fun LedgerCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun StatusBanner(
    text: String, modifier: Modifier = Modifier, warn: Boolean = false,
    onClick: (() -> Unit)? = null, onDismiss: (() -> Unit)? = null
) {
    val colors = LocalLedgerColors.current
    val bg = if (warn) colors.warnBg else colors.infoBg
    val ink = if (warn) colors.warn else colors.info
    Surface(modifier.fillMaxWidth(), color = bg, contentColor = ink, shape = MaterialTheme.shapes.small) {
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
    Surface(color = background, contentColor = ink, shape = MaterialTheme.shapes.extraSmall) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = NumericTextStyles.Meta)
    }
}

@Composable
internal fun <T> Chips(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options) { option ->
            val source = remember { MutableInteractionSource() }
            FilterChip(modifier = Modifier.pressFeedback(source), interactionSource = source, selected = selected == option, onClick = { onSelect(option) },
                label = { Text(label(option)) }, shape = MaterialTheme.shapes.extraSmall, border = null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surface,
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
