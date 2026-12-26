@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.ui.theme.LocalLedgerColors
import com.example.myapplication.ui.theme.NumericTextStyles
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

@Composable
internal fun QuickAddSheet(
    onDismiss: () -> Unit,
    onSelect: (AddRoute) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<AddRoute?>(null) }

    // Back, scrim and drag already hide the Material sheet. Button taps must
    // await the same transition before replacing it with a full-screen form.
    fun finish() {
        if (finished) return
        finished = true
        onDismiss()
        pending?.let(onSelect)
    }
    fun close(route: AddRoute? = null) {
        if (closing || finished) return
        closing = true
        pending = route
        scope.launch {
            try {
                sheet.hide()
            } finally {
                // A second pointer can cancel the hide animation. Keep the first
                // action unless the whole sheet left composition (e.g. ledger switch).
                if (scope.isActive) finish()
            }
        }
    }

    BentoSheet(onDismissRequest = ::finish, sheetState = sheet, gesturesEnabled = !closing) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("新增记录", style = NumericTextStyles.Section, color = colors.onSurface)
                val dismissSource = remember { MutableInteractionSource() }
                IconButton(
                    onClick = { close() },
                    enabled = !closing,
                    interactionSource = dismissSource,
                    modifier = Modifier.size(48.dp).pressFeedback(dismissSource, .92f)
                ) {
                    Box(Modifier.size(32.dp).background(extended.track, CircleShape), contentAlignment = Alignment.Center) {
                        AppIcon(
                            VestioIcon.Close, tier = IconTier.Md, tint = colors.onSurface,
                            contentDescription = "关闭新增记录面板"
                        )
                    }
                }
            }
            val primarySource = remember { MutableInteractionSource() }
            val pressed by primarySource.collectIsPressedAsState()
            val primaryColor by animateColorAsState(
                if (pressed || pending is AddRoute.Trade) extended.primaryHover else colors.primary,
                VestioMotion.micro(), label = "Trade action"
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .pressFeedback(primarySource)
                    .clip(MaterialTheme.shapes.large)
                    .background(primaryColor)
                    .clickable(
                        interactionSource = primarySource, indication = ripple(color = colors.onPrimary),
                        enabled = !closing, role = Role.Button
                    ) { close(AddRoute.Trade(Editor())) }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AppIcon(VestioIcon.PenLine, tier = IconTier.Lg, tint = colors.onPrimary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("记一笔", style = NumericTextStyles.Section, color = colors.onPrimary)
                    Text(
                        "买入、卖出、分红、拆股或货基更新",
                        style = NumericTextStyles.Meta, color = colors.onPrimary.copy(alpha = .78f)
                    )
                }
                AppIcon(VestioIcon.ChevronRight, tier = IconTier.Md, tint = colors.onPrimary)
            }

            quickActions.forEach { pair ->
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEach { action ->
                        QuickAddTile(
                            action = action, enabled = !closing, selected = pending == action.route,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onClick = { close(action.route) }
                        )
                    }
                }
            }
        }
    }
}

private data class QuickAction(val route: AddRoute, val icon: VestioIcon, val subtitle: String)

private val quickActions = listOf(
    QuickAction(AddRoute.BatchImport(), VestioIcon.Spreadsheet, "Excel 模板预检导入"),
    QuickAction(AddRoute.SetupForm(Setup.Product), VestioIcon.Candlestick, "美股 / 港股 / 基金 / 货基"),
    QuickAction(AddRoute.SetupForm(Setup.Account), VestioIcon.Building, "添加券商或基金平台"),
    QuickAction(AddRoute.SetupForm(Setup.Ledger), VestioIcon.FolderPlus, "创建独立投资账本")
).chunked(2)

@Composable
private fun QuickAddTile(
    action: QuickAction,
    enabled: Boolean,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val background by animateColorAsState(
        if (selected || pressed) extended.infoBg else colors.background,
        VestioMotion.micro(), label = "Shortcut background"
    )
    val border by animateColorAsState(
        if (selected || pressed) colors.tertiary else colors.outlineVariant,
        VestioMotion.micro(), label = "Shortcut border"
    )
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .pressFeedback(source, .97f)
            .clip(shape)
            .background(background)
            .border(1.dp, border, shape)
            .clickable(
                interactionSource = source, indication = ripple(color = extended.info),
                enabled = enabled, role = Role.Button, onClick = onClick
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            AppIcon(action.icon, tier = IconTier.Md, tint = extended.info)
            Text(
                text = action.route.title(),
                style = NumericTextStyles.Body.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface
            )
        }
        Text(action.subtitle, style = NumericTextStyles.Meta, color = colors.onSurfaceVariant)
    }
}
