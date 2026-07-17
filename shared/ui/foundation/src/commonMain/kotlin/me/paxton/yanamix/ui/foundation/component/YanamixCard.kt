package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.ui.foundation.theme.cardElevation
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun YanamixCard(
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(spacingS),
    content: @Composable () -> Unit,
) {
    Card(
        onClick = onClick ?: {},
        modifier = modifier,
        enabled = onClick != null,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = cardElevation),
    ) {
        Column(modifier = Modifier.padding(contentPadding)) {
            content()
        }
    }
}
