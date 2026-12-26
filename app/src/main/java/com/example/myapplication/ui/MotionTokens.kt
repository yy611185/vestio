package com.example.myapplication.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

// Match Web's short, non-overshooting control transitions.
internal object VestioMotion {
    private val enter = CubicBezierEasing(.22f, 1f, .36f, 1f)
    private val exit = CubicBezierEasing(.3f, 0f, 1f, 1f)
    fun <T> micro() = tween<T>(100, easing = FastOutSlowInEasing)
    fun <T> switch() = tween<T>(160, easing = enter)
    fun <T> reveal() = tween<T>(200, easing = enter)
    fun <T> dismiss() = tween<T>(150, easing = exit)
    fun <T> data() = tween<T>(280, easing = enter)
    val expand = expandVertically(reveal()) + fadeIn(reveal())
    val collapse = shrinkVertically(dismiss()) + fadeOut(dismiss())
}

/** Measure in the row's content coordinates, so scrolling, RTL and unequal widths need no index math. */
internal class SelectionThumb {
    private var target by mutableStateOf<Rect?>(null)

    fun anchor(active: Boolean): Modifier = if (!active) Modifier else Modifier.onPlaced {
        target = Rect(it.positionInParent(), it.size.toSize())
    }

    @Composable
    fun background(color: Color, radius: Dp, maxWidth: Dp = Dp.Infinity, inset: Dp = 0.dp): Modifier {
        val bounds = target ?: return Modifier
        val animated = animateRectAsState(bounds, VestioMotion.switch(), label = "Selected tab")
        return Modifier.drawBehind {
            val rect = animated.value
            val width = minOf(rect.width, maxWidth.toPx())
            drawRoundRect(
                color = color,
                topLeft = Offset(rect.center.x - width / 2, rect.top + inset.toPx()),
                size = Size(width, rect.height - 2 * inset.toPx()),
                cornerRadius = CornerRadius(radius.toPx())
            )
        }
    }
}

@Composable
internal fun Modifier.pressFeedback(source: MutableInteractionSource, pressedScale: Float = .98f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) pressedScale else 1f, VestioMotion.micro(), label = "Press")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

@Composable
internal fun FormFeedback(error: String?, busy: Boolean) {
    AnimatedVisibility(error != null, enter = VestioMotion.expand, exit = VestioMotion.collapse) {
        val message = remember { mutableStateOf(error) }
        SideEffect { if (error != null) message.value = error }
        (error ?: message.value)?.let { StatusBanner(it, warn = true) }
    }
    AnimatedVisibility(busy, enter = VestioMotion.expand, exit = VestioMotion.collapse) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** Animate short action labels only. Values and privacy masks always replace immediately. */
@Composable
internal fun ActionLabel(text: String, style: androidx.compose.ui.text.TextStyle) {
    val progress = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        if (text != previous) {
            previous = text
            progress.snapTo(0f)
            progress.animateTo(1f, VestioMotion.switch())
        }
    }
    androidx.compose.material3.Text(text, style = style, modifier = Modifier.graphicsLayer {
        alpha = .4f + .6f * progress.value
        translationY = size.height * .16f * (1f - progress.value)
    })
}
