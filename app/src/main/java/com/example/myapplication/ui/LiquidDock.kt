package com.example.myapplication.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState

internal enum class Page(val label: String, val icon: VestioIcon) {
    Assets("资产", VestioIcon.Overview),
    Analysis("分析", VestioIcon.Analysis),
    Activity("账务", VestioIcon.History),
    Settings("设置", VestioIcon.Settings)
}

internal class DockScroll(private val density: Float, private val refreshing: () -> Boolean) : NestedScrollConnection {
    private val controller = DockScrollController()
    var collapsed by mutableStateOf(false)
        private set

    fun expand() {
        controller.reset()
        collapsed = false
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        collapsed = controller.scroll(-consumed.y / density, atTop = available.y > 0f, refreshing = refreshing())
        return Offset.Zero
    }
}

internal val LocalDockScroll = compositionLocalOf<DockScroll?> { null }

@Composable
private fun <T : ScrollableState> observeTop(state: T): T {
    val dock = LocalDockScroll.current
    LaunchedEffect(state, dock) {
        if (dock != null) snapshotFlow { state.canScrollBackward }.collect { if (!it) dock.expand() }
    }
    return state
}

@Composable internal fun pageListState() = observeTop(rememberLazyListState())
@Composable internal fun pageScrollState() = observeTop(rememberScrollState())

internal val DockHeight = 76.dp
internal val DockMiniSize = 58.dp

@Composable
internal fun LiquidDock(
    haze: HazeState, page: Page, canRecord: Boolean, ready: Boolean, busy: Boolean,
    scroll: DockScroll, select: (Page) -> Unit, add: () -> Unit
) {
    val mini = scroll.collapsed
    val hideReadOnly = mini && !canRecord
    val showMiniAdd = mini && canRecord
    val slots = dockSlots(Page.entries, canRecord)
    val addWidth by animateDpAsState(if (canRecord) 52.dp else 0.dp, VestioMotion.dock(), label = "AddSpace")
    val height by animateDpAsState(if (showMiniAdd) DockMiniSize else DockHeight, VestioMotion.dock(), label = "DockHeight")
    val visibilityAlpha by animateFloatAsState(if (hideReadOnly) 0f else 1f, VestioMotion.dock(), label = "DockAlpha")
    val visibilityScale by animateFloatAsState(if (hideReadOnly) 0.84f else 1f, VestioMotion.dock(), label = "DockScale")
    val visibilityShiftY by animateDpAsState(if (hideReadOnly) 22.dp else 0.dp, VestioMotion.dock(), label = "DockShiftY")

    BoxWithConstraints(
        Modifier.fillMaxWidth().height(DockHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        val expandedWidth = minOf(maxWidth, 520.dp)
        val expandedOffsetX = ((maxWidth - expandedWidth) / 2f).coerceAtLeast(0.dp)
        val targetWidth = if (showMiniAdd) DockMiniSize else expandedWidth
        val targetOffsetX = if (showMiniAdd) (maxWidth - DockMiniSize).coerceAtLeast(0.dp) else expandedOffsetX

        val width by animateDpAsState(targetWidth, VestioMotion.dock(), label = "DockWidth")
        val offsetX by animateDpAsState(targetOffsetX, VestioMotion.dock(), label = "DockOffsetX")
        val cell = ((width - 12.dp - addWidth) / Page.entries.size).coerceAtLeast(0.dp)
        val selectionLeft by animateDpAsState(
            if (showMiniAdd) 0.dp else cell * page.ordinal + (if (page.ordinal >= 2) addWidth else 0.dp),
            VestioMotion.capsule(),
            label = "Selection"
        )
        val scheme = MaterialTheme.colorScheme
        if (hideReadOnly && visibilityAlpha < 0.02f) return@BoxWithConstraints
        Box(
            Modifier
                .offset(x = offsetX)
                .graphicsLayer {
                    alpha = visibilityAlpha
                    scaleX = visibilityScale
                    scaleY = visibilityScale
                    translationY = visibilityShiftY.toPx()
                }
                .width(width)
                .height(height)
                .shadow(if (hideReadOnly) 0.dp else 9.dp, CircleShape)
                .glass(CircleShape, haze = haze)
                .padding(6.dp)
        ) {
            if (showMiniAdd) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AddButton(ready = ready, width = DockMiniSize - 12.dp, mini = true, add = add)
                }
            } else {
                Box(
                    Modifier
                        .offset(x = selectionLeft)
                        .width(cell)
                        .fillMaxHeight()
                        .glass(base = scheme.primaryContainer)
                )
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    slots.forEach { target ->
                        if (target == null) AddButton(ready = ready && !hideReadOnly, width = addWidth, mini = false, add = add)
                        else {
                            if (!canRecord && target == Page.Activity) Spacer(Modifier.width(addWidth))
                            val active = target == page
                            val tint = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant
                            Column(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(CircleShape)
                                    .selectable(
                                        selected = active,
                                        enabled = !busy && !hideReadOnly,
                                        role = Role.Tab,
                                        onClick = {
                                            scroll.expand()
                                            select(target)
                                        }
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                AppIcon(target.icon, tier = IconTier.Lg, tint = tint)
                                Text(target.label, color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddButton(ready: Boolean, width: Dp, mini: Boolean, add: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .width(width)
            .fillMaxHeight()
            .pressFeedback(source)
            .clickable(source, indication = null, enabled = ready, role = Role.Button, onClick = add),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(if (mini) 46.dp else 50.dp)
                .graphicsLayer { alpha = if (ready) 1f else .44f }
                .clip(CircleShape)
                .background(colors.primary)
                .glass(base = colors.primary),
            contentAlignment = Alignment.Center
        ) {
            AppIcon(VestioIcon.Plus, tier = IconTier.Lg, tint = colors.onPrimary, contentDescription = "新增")
        }
    }
}
