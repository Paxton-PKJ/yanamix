package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun <T> YanamixSegmentedControl(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val interactionSource = remember(option) { MutableInteractionSource() }
            val isHovered by interactionSource.collectIsHoveredAsState()
            val isUnselectedHover = isHovered && !isSelected

            FilterChip(
                selected = isSelected,
                onClick = { onSelected(option) },
                label = { Text(label(option)) },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = if (isUnselectedHover) {
                        MaterialTheme.colorScheme.focusHighlight
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ),
                border = if (isUnselectedHover) {
                    null
                } else {
                    FilterChipDefaults.filterChipBorder(
                        enabled = enabled,
                        selected = isSelected,
                    )
                },
                interactionSource = interactionSource,
            )
        }
    }
}
