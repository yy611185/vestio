package com.example.myapplication.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.*

internal val LocalPagePadding = compositionLocalOf { PaddingValues(16.dp) }

internal fun Modifier.ambient(dark: Boolean) = drawBehind {
    drawRect(if (dark) Color(0xff101521) else Color(0xfff5f8fc))
    fun glow(color: Color, x: Float, y: Float) {
        drawRect(Brush.radialGradient(listOf(color, Color.Transparent),
            Offset(size.width * x, size.height * y), size.maxDimension * .65f))
    }
    glow(if (dark) Color(0x44315ca1) else Color(0x529bdaff), .05f, .1f)
    glow(if (dark) Color(0x303f3992) else Color(0x35b3a5ff), .95f, .72f)
}

@Composable
internal fun Modifier.glass(shape: Shape = CircleShape, haze: HazeState? = null,
    base: Color = MaterialTheme.colorScheme.surface): Modifier {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val clipped = clip(shape)
    val layer = if (haze == null) clipped.background(base.copy(alpha = base.alpha * .77f))
        else clipped.hazeEffect(state = haze) {
            backgroundColor = base
            blurRadius = 23.dp
            noiseFactor = .025f
            tints = listOf(HazeTint(base.copy(alpha = .63f)), HazeTint(Color(0x0a599aff), BlendMode.Saturation))
            fallbackTint = HazeTint(base.copy(alpha = .95f))
        }
    return layer.background(Brush.verticalGradient(listOf(
        Color.White.copy(alpha = if (dark) .075f else .32f), Color.Transparent, Color(0x0785c9ff)
    ))).border(glassRim(), shape)
}

internal val LocalOverlayHaze = compositionLocalOf<HazeState?> { null }

@Composable
internal fun glassOverlay() = MaterialTheme.colorScheme.surface.copy(alpha = .96f)

@Composable
internal fun dialogRim() = Modifier.border(glassRim(), MaterialTheme.shapes.extraLarge)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val lightBars = colors.surface.luminance() > .5f
    val shape = BottomSheetDefaults.ExpandedShape
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        dragHandle = null,
        sheetState = sheetState,
        shape = shape,
        containerColor = Color.Transparent,
        contentColor = colors.onSurface,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = lightBars,
            isAppearanceLightNavigationBars = lightBars
        )
    ) {
        // The sheet's own modifier precedes its drag offset. Clip only the moving content.
        Column(Modifier.fillMaxWidth().glass(shape, LocalOverlayHaze.current)
            .background(colors.surface.copy(alpha = .33f)), horizontalAlignment = Alignment.CenterHorizontally) {
            BottomSheetDefaults.DragHandle()
            content()
        }
    }
}

@Composable
internal fun ActivitySwitch(funds: Boolean, change: () -> Unit) {
    Row(Modifier.fillMaxWidth().glass().padding(4.dp)) {
        listOf("交易历史", "资金与对账").forEachIndexed { index, label ->
            val active = (index == 1) == funds
            val scheme = MaterialTheme.colorScheme
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .then(if (active) Modifier.glass(base = scheme.primaryContainer) else Modifier)
                .clip(CircleShape).selectable(active, role = Role.Tab, onClick = { if (!active) change() }),
                contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.titleSmall,
                    color = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun glassRim(): BorderStroke {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val light = Color.White.copy(alpha = if (dark) .24f else .9f)
    return BorderStroke(.85.dp, Brush.linearGradient(listOf(light, Color(0x3076b4e8), light.copy(alpha = .12f))))
}
