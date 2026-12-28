package com.example.myapplication.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.example.myapplication.ui.theme.NumericTextStyles

@Composable
internal fun HoldingSortButton(sort: HoldingSort, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier.heightIn(min = 48.dp).clip(shape).background(colors.surface)
            .border(1.dp, colors.tertiary, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AppIcon(VestioIcon.Sort, tint = colors.secondary)
        val direction = if (sort.field == HoldingField.Name) sort.direction else if (sort.ascending) "↑" else "↓"
        Text("${sort.field.label} $direction", style = NumericTextStyles.Label,
            modifier = Modifier.clearAndSetSemantics {
                contentDescription = "持仓排序，${sort.field.label}，${sort.direction.replace(" → ", "到")}"
            })
        AppIcon(VestioIcon.ChevronDown, tier = IconTier.Xs)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HoldingSortSheet(current: HoldingSort, onDismiss: () -> Unit, onSelect: (HoldingSort) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BentoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("持仓排序", Modifier.weight(1f), style = NumericTextStyles.Section)
                TextButton(onClick = onDismiss) { Text("取消", style = NumericTextStyles.Label) }
            }
            HoldingSort.choices.forEach { choices ->
                val field = choices.first().field
                val icon = when (field) {
                    HoldingField.Name -> VestioIcon.Alphabet
                    HoldingField.Value -> VestioIcon.Banknote
                    HoldingField.Rate -> VestioIcon.Percent
                    HoldingField.Profit -> VestioIcon.Analysis
                    HoldingField.Date -> VestioIcon.History
                }
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AppIcon(icon, tint = colors.secondary)
                    Text(field.label, Modifier.weight(1.2f), style = NumericTextStyles.Label)
                    choices.forEach { option ->
                        val active = current == option
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                                .background(if (active) colors.primary else colors.background)
                                .selectable(active, role = Role.RadioButton) { onSelect(option) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(option.direction, style = NumericTextStyles.Label,
                                color = if (active) colors.onPrimary else colors.onSurface,
                                modifier = Modifier.clearAndSetSemantics {
                                    contentDescription = "${field.label}，${option.direction.replace(" → ", "到")}"
                                })
                        }
                    }
                }
            }
        }
    }
}
