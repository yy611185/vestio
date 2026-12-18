package com.example.myapplication.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

// Crisp, restrained motion matching vestio_design_system.md (no spring overshoot).
internal object VestioMotion {
    private val enter = CubicBezierEasing(.2f, 0f, 0f, 1f)
    private val exit = CubicBezierEasing(.3f, 0f, 1f, 1f)
    fun <T> micro() = tween<T>(100, easing = FastOutSlowInEasing)
    fun <T> switch() = tween<T>(140, easing = enter)
    fun <T> reveal() = tween<T>(200, easing = enter)
    fun <T> dismiss() = tween<T>(150, easing = exit)
    fun <T> data() = tween<T>(280, easing = enter)
    val expand = expandVertically(reveal()) + fadeIn(reveal())
    val collapse = shrinkVertically(dismiss()) + fadeOut(dismiss())
}

@Composable
internal fun Modifier.pressFeedback(source: MutableInteractionSource): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) .98f else 1f, VestioMotion.micro(), label = "Press")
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
