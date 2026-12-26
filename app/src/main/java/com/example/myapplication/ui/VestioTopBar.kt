package com.example.myapplication.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.AssetKind
import com.example.myapplication.ui.theme.LocalLedgerColors
import com.example.myapplication.ui.theme.NumericTextStyles

internal data class DetailHeaderInfo(
    val title: String,
    val code: String? = null,
    val assetKind: AssetKind? = null,
    val ledgerBadge: String? = null,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

@Composable
internal fun VestioTopBar(
    detail: DetailHeaderInfo?,
    ledger: String,
    subtitle: String?,
    readOnly: Boolean,
    hidden: Boolean,
    alertCount: Int,
    canSwitch: Boolean,
    canBack: Boolean = true,
    onBack: () -> Unit,
    onTogglePrivacy: () -> Unit,
    onShowAlerts: () -> Unit,
    onSwitchLedger: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalLedgerColors.current

    AnimatedContent(
        targetState = detail,
        label = "VestioTopBar",
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .statusBarsPadding()
    ) { info ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (info != null) {
                IconButton(
                    onClick = onBack,
                    enabled = canBack,
                    modifier = Modifier.size(36.dp)
                ) {
                    AppIcon(VestioIcon.Back, contentDescription = "返回", tier = IconTier.Lg, tint = colors.onSurface)
                }
                info.assetKind?.let { kind ->
                    AssetMonogram(kind = kind, size = 28.dp)
                }
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = info.title,
                        style = NumericTextStyles.Section,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    info.code?.let { code ->
                        Text(
                            text = code,
                            style = NumericTextStyles.Meta,
                            color = colors.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                if (info.actionLabel != null && info.onAction != null) {
                    BentoOutlinedButton(
                        onClick = info.onAction,
                        accentBorder = true,
                        minHeight = 32.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(info.actionLabel, style = NumericTextStyles.Label)
                    }
                } else if (info.ledgerBadge != null) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(colors.surface)
                            .border(1.dp, colors.outlineVariant, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = info.ledgerBadge,
                            style = NumericTextStyles.Meta,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                BrandMark(compact = true)
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = canSwitch, onClick = onSwitchLedger)
                        .padding(vertical = 2.dp)
                        .semantics { contentDescription = "切换账本 $ledger" },
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = ledger,
                            style = NumericTextStyles.Section,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (readOnly) {
                            Text(
                                text = "· 只读",
                                style = NumericTextStyles.Meta.copy(fontWeight = FontWeight.Medium),
                                color = extended.info,
                                maxLines = 1
                            )
                        }
                        AppIcon(VestioIcon.ChevronDown, tier = IconTier.Xs, tint = colors.onSurface)
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = NumericTextStyles.Meta,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = onTogglePrivacy,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Crossfade(hidden, animationSpec = VestioMotion.micro(), label = "TopPrivacyIcon") { masked ->
                            AppIcon(
                                icon = if (masked) VestioIcon.EyeOff else VestioIcon.Eye,
                                tier = IconTier.Lg,
                                tint = colors.onSurface,
                                contentDescription = if (masked) "显示金额" else "隐藏金额"
                            )
                        }
                    }
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        IconButton(
                            onClick = onShowAlerts,
                            modifier = Modifier.size(48.dp)
                        ) {
                            AppIcon(
                                icon = VestioIcon.Bell,
                                tier = IconTier.Lg,
                                tint = colors.onSurface,
                                contentDescription = "提示中心"
                            )
                        }
                        if (alertCount > 0) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 7.dp, end = 5.dp)
                                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                    .clip(CircleShape)
                                    .background(extended.warn)
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (alertCount > 99) "99+" else alertCount.toString(),
                                    style = NumericTextStyles.Micro.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.surface,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
