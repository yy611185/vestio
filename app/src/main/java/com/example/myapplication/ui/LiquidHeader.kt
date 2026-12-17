package com.example.myapplication.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun LiquidHeader(
    detailTitle: String?, ledger: String, readOnly: Boolean, alertCount: Int, switching: Boolean,
    canSwitch: Boolean, canBack: Boolean = true, onBack: () -> Unit, showAlerts: () -> Unit, switch: () -> Unit
) {
    AnimatedContent(detailTitle, label = "LedgerHeader") { title ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (title != null) {
                IconButton(onClick = onBack, enabled = canBack, modifier = Modifier.glass()) {
                    AppIcon(VestioIcon.Back, contentDescription = "返回", tier = IconTier.Lg)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium
                )
            } else {
                BrandMark(compact = true)
                Spacer(Modifier.width(6.dp))
                Text(
                    "维序 Vestio",
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium
                )
                IconButton(onClick = showAlerts) {
                    BadgedBox(badge = {
                        if (alertCount > 0) androidx.compose.material3.Badge {
                            Text(if (alertCount > 99) "99+" else alertCount.toString())
                        }
                    }) {
                        AppIcon(VestioIcon.Bell, tier = IconTier.Lg, contentDescription = "提示中心")
                    }
                }
                Spacer(Modifier.width(4.dp))
                Row(
                    Modifier
                        .widthIn(max = minOf(220.dp, LocalConfiguration.current.screenWidthDp.dp * .45f))
                        .heightIn(min = 48.dp)
                        .glass(CircleShape)
                        .clickable(enabled = canSwitch, onClick = switch)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        ledger,
                        Modifier.weight(1f, fill = false),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (readOnly) Text(" · 只读", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.width(4.dp))
                    val angle by animateFloatAsState(
                        if (switching) 180f else 0f,
                        VestioMotion.capsule(),
                        label = "LedgerArrow"
                    )
                    AppIcon(VestioIcon.ChevronDown, Modifier.graphicsLayer { rotationZ = angle }, IconTier.Xs)
                }
            }
        }
    }
}
