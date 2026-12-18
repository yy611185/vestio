@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.myapplication.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.ui.theme.LocalLedgerColors
import com.example.myapplication.ui.theme.NumericTextStyles

@Composable
internal fun QuickAddSheet(
    onDismiss: () -> Unit,
    onSelect: (AddRoute) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current
    BentoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("新增记录", style = NumericTextStyles.Section, color = colors.onSurface)
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    AppIcon(
                        VestioIcon.Close,
                        tier = IconTier.Md,
                        tint = colors.onSurfaceVariant,
                        contentDescription = "关闭新增记录面板"
                    )
                }
            }

            // Featured Primary Action Card ("记一笔")
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(colors.primary)
                    .clickable {
                        onDismiss()
                        onSelect(AddRoute.Trade(Editor(), fromHub = false))
                    }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(extended.primaryHover),
                    contentAlignment = Alignment.Center
                ) {
                    AppIcon(VestioIcon.PenLine, tier = IconTier.Lg, tint = colors.onPrimary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "记一笔",
                        style = NumericTextStyles.Section,
                        color = colors.onPrimary
                    )
                    Text(
                        text = "买入、卖出、分红、拆股或货基更新",
                        style = NumericTextStyles.Meta,
                        color = colors.onPrimary.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                AppIcon(VestioIcon.ChevronRight, tier = IconTier.Md, tint = colors.onPrimary)
            }

            // Compact 2x2 Bento Action Grid
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickAddTile(
                        title = "批量导入",
                        subtitle = "Excel 模板预检导入",
                        icon = VestioIcon.Spreadsheet,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = {
                            onDismiss()
                            onSelect(AddRoute.BatchImport(fromHub = false))
                        }
                    )
                    QuickAddTile(
                        title = "新增标的",
                        subtitle = "美股 / 港股 / 基金 / 货基",
                        icon = VestioIcon.Candlestick,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = {
                            onDismiss()
                            onSelect(AddRoute.SetupForm(Setup.Product, fromHub = false))
                        }
                    )
                }
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickAddTile(
                        title = "新增账户",
                        subtitle = "添加券商或基金平台",
                        icon = VestioIcon.Building,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = {
                            onDismiss()
                            onSelect(AddRoute.SetupForm(Setup.Account, fromHub = false))
                        }
                    )
                    QuickAddTile(
                        title = "新增账本",
                        subtitle = "创建独立投资账本",
                        icon = VestioIcon.FolderPlus,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = {
                            onDismiss()
                            onSelect(AddRoute.SetupForm(Setup.Ledger, fromHub = false))
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickAddTile(
    title: String,
    subtitle: String,
    icon: VestioIcon,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .clip(shape)
            .background(colors.background)
            .border(1.dp, colors.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.surface)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            AppIcon(icon, tier = IconTier.Md, tint = colors.onSurface)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = NumericTextStyles.Label.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = NumericTextStyles.Meta,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
