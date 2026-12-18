package com.example.myapplication.ui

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.ui.theme.NumericTextStyles

internal enum class Page(val label: String, val icon: VestioIcon) {
    Assets("资产", VestioIcon.Overview),
    Analysis("分析", VestioIcon.Analysis),
    Activity("账务", VestioIcon.History),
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
    val slots = bottomNavSlots(Page.entries, canRecord)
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
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            slots.forEach { target ->
                if (target == null) {
                    val source = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .size(42.dp)
                                .graphicsLayer { alpha = if (ready) 1f else 0.42f }
                                .pressFeedback(source)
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
                                tier = IconTier.Lg,
                                tint = colors.onPrimary,
                                contentDescription = "新增记录"
                            )
                        }
                    }
                } else {
                    val active = target == page
                    val tint = if (active) colors.onSurface else colors.onSurfaceVariant
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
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
