@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.AssetKind
import com.example.myapplication.ui.theme.LocalLedgerColors
import com.example.myapplication.ui.theme.NumericTextStyles

/** 仅合并展示文本，保留用户录入的原账户名。 */
internal fun accountLabel(platform: String, name: String): String {
    val source = platform.trim()
    val title = name.trim()
    if (source.isEmpty()) return title
    if (title.isEmpty()) return source
    if (title.startsWith(source, ignoreCase = true)) {
        val next = title.getOrNull(source.length)
        if (next == null || next.isWhitespace() || next in "·•/／|｜-–—:：（(") return title
    }
    return "$source · $title"
}

internal val LocalPagePadding = compositionLocalOf { PaddingValues(16.dp) }

@Composable internal fun pageListState() = rememberLazyListState()
@Composable internal fun pageScrollState() = rememberScrollState()

@Composable
internal fun bentoDialogSurface(): Color = MaterialTheme.colorScheme.surface

@Composable
internal fun bentoDialogRim(): Modifier = Modifier.border(
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    MaterialTheme.shapes.extraLarge
)

/** 文字操作保持原有外观，占位与可触区域不小于 48dp。 */
@Composable
internal fun Modifier.tapTarget(enabled: Boolean = true, onClick: () -> Unit): Modifier = this
    .minimumInteractiveComponentSize()
    .clip(RoundedCornerShape(6.dp))
    .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    .padding(horizontal = 4.dp, vertical = 2.dp)

@Composable
internal fun BentoCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(16.dp),
    spacing: Dp = 10.dp,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(containerColor)
            .border(1.dp, borderColor, MaterialTheme.shapes.large)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content
    )
}

@Composable
internal fun BentoDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier, thickness = 1.dp, color = LocalLedgerColors.current.heroDivider)
}

@Composable
internal fun BentoDashedDivider(modifier: Modifier = Modifier) {
    val color = LocalLedgerColors.current.heroDivider
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(
            color = color,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
        )
    }
}

@Composable
internal fun BentoSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    gesturesEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val lightBars = colors.surface.luminance() > .5f
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        sheetGesturesEnabled = gesturesEnabled,
        shape = shape,
        containerColor = colors.surface,
        contentColor = colors.onSurface,
        scrimColor = extended.scrim,
        tonalElevation = 0.dp,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(extended.handle)
            )
        },
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = lightBars,
            isAppearanceLightNavigationBars = lightBars
        ),
        content = content
    )
}

@Composable
internal fun <T> BentoSegmentedBar(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    itemHeight: Dp = 40.dp,
    highContrast: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val trackShape = RoundedCornerShape(10.dp)
    val thumbShape = RoundedCornerShape(6.dp)
    val thumb = remember(options) { SelectionThumb() }
    val rowModifier = modifier
        .selectableGroup()
        .clip(trackShape)
        .background(extended.track)
        .padding(4.dp)
        .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
        .then(if (selected in options) thumb.background(if (highContrast) colors.primary else extended.thumb, radius = 6.dp) else Modifier)

    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEach { option ->
            val active = option == selected
            val source = remember(option) { MutableInteractionSource() }
            val reveal = if (scrollable && active) {
                val requester = remember(option) { BringIntoViewRequester() }
                LaunchedEffect(requester) { requester.bringIntoView() }
                Modifier.bringIntoViewRequester(requester)
            } else Modifier
            Box(
                modifier = (if (scrollable) Modifier.widthIn(min = 60.dp) else Modifier.weight(1f))
                    .then(reveal)
                    .height(itemHeight)
                    .then(thumb.anchor(active))
                    .clip(thumbShape)
                    .selectable(
                        selected = active, role = Role.Tab, interactionSource = source,
                        indication = ripple(), onClick = { if (!active) onSelect(option) }
                    )
                    .padding(horizontal = if (scrollable) 12.dp else 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label(option),
                    modifier = Modifier.pressFeedback(source, .95f),
                    style = NumericTextStyles.Meta.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (!active) colors.onSurfaceVariant else if (highContrast) colors.onPrimary else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun ActivitySwitch(funds: Boolean, change: () -> Unit) {
    BentoSegmentedBar(
        options = listOf(false, true),
        selected = funds,
        label = { if (it) "资金与对账" else "交易历史" },
        onSelect = { if (it != funds) change() },
        modifier = Modifier.fillMaxWidth(),
        itemHeight = 40.dp
    )
}

@Composable
internal fun BentoDropdownButton(
    text: String,
    active: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val borderColor = if (active) colors.primary else colors.outlineVariant
    val source = remember { MutableInteractionSource() }
    Row(
        modifier
            .height(48.dp)
            .pressFeedback(source)
            .clip(shape)
            .background(if (active) colors.primary else colors.surface)
            .border(1.dp, borderColor, shape)
            .clickable(interactionSource = source, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.weight(1f, fill = false),
            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
            color = if (active) colors.onPrimary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        AppIcon(
            VestioIcon.ChevronDown,
            tier = IconTier.Xs,
            tint = if (active) colors.onPrimary else colors.onSurfaceVariant
        )
    }
}

@Composable
internal fun BentoOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentBorder: Boolean = false,
    minHeight: Dp = 32.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    content: @Composable RowScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(10.dp)
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = minHeight).pressFeedback(interaction),
        enabled = enabled,
        shape = shape,
        border = BorderStroke(1.dp, if (accentBorder) colors.primary else colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.surface,
            contentColor = colors.onSurface
        ),
        contentPadding = contentPadding,
        interactionSource = interaction,
        content = content
    )
}

@Composable
internal fun AssetMonogram(
    kind: AssetKind,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp
) {
    val ext = LocalLedgerColors.current
    val bg = ext.monoBg
    val ink = ext.monoInk
    val code = when (kind) {
        AssetKind.us_stock -> "US"
        AssetKind.hk_stock -> "HK"
        AssetKind.qdii -> "QD"
        AssetKind.fund -> "公"
        AssetKind.money -> "¥"
    }
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = code,
            style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.SemiBold),
            color = ink,
            maxLines = 1
        )
    }
}

@Composable
internal fun DonutChart(
    slices: List<Pair<Color, Float>>,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    strokeWidth: Dp = 8.dp
) {
    val trackColor = LocalLedgerColors.current.heroDivider
    Canvas(modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        val inset = strokePx / 2f
        val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokePx, cap = StrokeCap.Butt)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke
        )
        var startAngle = -90f
        slices.forEach { (color, fraction) ->
            if (fraction > 0.001f) {
                val sweep = (fraction * 360f).coerceAtMost(360f - (startAngle + 90f))
                if (sweep > 0.2f) {
                    drawArc(
                        color = color,
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = stroke
                    )
                    startAngle += sweep
                }
            }
        }
    }
}
