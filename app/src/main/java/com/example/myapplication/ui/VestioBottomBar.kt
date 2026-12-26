package com.example.myapplication.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.ui.theme.LocalLedgerColors
import com.example.myapplication.ui.theme.NumericTextStyles

internal enum class Page(val label: String, val icon: VestioIcon) {
    Assets("总览", VestioIcon.Overview),
    Analysis("收益", VestioIcon.Analysis),
    Activity("财务", VestioIcon.History),
    Settings("设置", VestioIcon.Settings)
}

internal fun <T : Any> bottomNavSlots(pages: List<T>, canRecord: Boolean): List<T?> =
    if (!canRecord) pages else pages.take(2) + listOf(null) + pages.drop(2)

internal val BottomBarHeight = 64.dp

@Composable
internal fun VestioBottomBar(
    page: Page,
    canRecord: Boolean,
    ready: Boolean,
    busy: Boolean,
    onSelect: (Page) -> Unit,
    onAdd: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val slots = bottomNavSlots(Page.entries, canRecord)
    val thumb = remember(canRecord) { SelectionThumb() }
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surface)
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(BottomBarHeight)
                .padding(horizontal = 8.dp)
                .then(thumb.background(extended.infoBg, radius = 12.dp, maxWidth = 58.dp, inset = 6.dp)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            slots.forEach { target ->
                if (target == null) {
                    val source = remember { MutableInteractionSource() }
                    val pressed by source.collectIsPressedAsState()
                    val turn = animateFloatAsState(if (pressed) 45f else 0f, VestioMotion.switch(), label = "Add action")
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .size(48.dp)
                                .graphicsLayer { alpha = if (ready && !busy) 1f else 0.42f }
                                .pressFeedback(source, pressedScale = .93f)
                                .clip(CircleShape)
                                .background(colors.primary)
                                .clickable(
                                    interactionSource = source,
                                    indication = null,
                                    enabled = ready && !busy,
                                    role = Role.Button,
                                    onClick = onAdd
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            AppIcon(
                                icon = VestioIcon.Plus,
                                modifier = Modifier.graphicsLayer { rotationZ = turn.value },
                                tier = IconTier.Lg,
                                tint = colors.onPrimary,
                                contentDescription = "新增记录"
                            )
                        }
                    }
                } else {
                    val active = target == page
                    val tint by animateColorAsState(
                        if (active) extended.info else colors.onSurfaceVariant,
                        VestioMotion.switch(), label = "Navigation tint"
                    )
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(thumb.anchor(active))
                            .clip(MaterialTheme.shapes.small)
                            .selectable(
                                selected = active,
                                enabled = !busy,
                                role = Role.Tab,
                                onClick = { onSelect(target) }
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        AppIcon(
                            icon = target.icon,
                            tier = IconTier.Lg,
                            tint = tint,
                            strokeWidth = if (active) 2.2f else 1.7f
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = target.label,
                            style = NumericTextStyles.Micro.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = tint,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
