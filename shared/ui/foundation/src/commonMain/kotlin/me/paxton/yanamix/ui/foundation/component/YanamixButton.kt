package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.buttonMinHeight
import me.paxton.yanamix.ui.foundation.theme.iconSizeSmall
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun YanamixButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = buttonMinHeight),
        enabled = enabled && !loading,
        colors = ButtonDefaults.buttonColors(),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(iconSizeSmall),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
            )
            Spacer(modifier = Modifier.width(spacingS))
        }
        Text(text = text)
    }
}

@Composable
fun YanamixTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = buttonMinHeight),
        enabled = enabled && !loading,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(iconSizeSmall),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                strokeWidth = 2.dp,
            )
            Spacer(modifier = Modifier.width(spacingS))
        }
        Text(text = text)
    }
}

@Composable
fun YanamixTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = buttonMinHeight),
        enabled = enabled,
    ) {
        Text(text = text)
    }
}

@Composable
fun YanamixIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: androidx.compose.ui.graphics.Color? = null,
    icon: @Composable () -> Unit,
) {
    val finalModifier = modifier.semantics {
        this.contentDescription = contentDescription
    }
    if (tint != null) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides tint
        ) {
            IconButton(
                onClick = onClick,
                modifier = finalModifier,
                enabled = enabled,
            ) {
                icon()
            }
        }
    } else {
        IconButton(
            onClick = onClick,
            modifier = finalModifier,
            enabled = enabled,
        ) {
            icon()
        }
    }
}
