package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.MinNonTextContrastRatio
import me.paxton.yanamix.ui.foundation.theme.contrastRatio
import me.paxton.yanamix.ui.foundation.theme.readableColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.readableNonTextColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

enum class AppBannerSeverity {
    Info,
    Success,
    Warning,
    Error,
}

enum class AppBannerDensity {
    Default,
    Compact,
}

@Immutable
data class AppBannerColors(
    val containerColor: Color,
    val contentColor: Color,
    val iconColor: Color,
    val borderColor: Color,
)

/**
 * Resolves WCAG 2.2 AA banner colors for [severity] on any [colorScheme] (Light, Dark, AMOLED,
 * or dynamic seeded themes), guaranteeing >= 4.5:1 text contrast (WCAG 2.2 SC 1.4.3) and
 * >= 3.0:1 icon contrast (WCAG 2.2 SC 1.4.11) against [AppBannerColors.containerColor].
 */
fun resolveAppBannerColors(
    severity: AppBannerSeverity,
    colorScheme: ColorScheme,
): AppBannerColors {
    val semantic = colorScheme.semanticColors
    val accent = when (severity) {
        AppBannerSeverity.Info -> semantic.info
        AppBannerSeverity.Success -> semantic.success
        AppBannerSeverity.Warning -> semantic.warning
        AppBannerSeverity.Error -> semantic.error
    }
    val containerColor = accent.copy(alpha = 0.12f).compositeOver(colorScheme.surfaceContainerHigh)
    val contentColor = readableColorOnBackground(
        preferred = colorScheme.onSurface,
        background = containerColor,
    )
    val iconColor = if (contrastRatio(accent, containerColor) >= MinNonTextContrastRatio) {
        accent
    } else {
        readableNonTextColorOnBackground(contentColor, containerColor)
    }
    val borderColor = iconColor.copy(alpha = 0.35f)
    return AppBannerColors(
        containerColor = containerColor,
        contentColor = contentColor,
        iconColor = iconColor,
        borderColor = borderColor,
    )
}

/**
 * Shared inline feedback banner for persistent or scoped status, warnings, and errors.
 *
 * Uses [ColorScheme.semanticColors] for WCAG 2.2 contrast and announces changes via
 * [Modifier.statusLiveRegion] (`Alert` for [AppBannerSeverity.Error], `Status` otherwise).
 */
@Deprecated(
    message = "Use LocalAppSnackbarManager / AppSnackbarMessage for transient feedback, or ErrorState for full-screen load failure.",
)
@Composable
fun AppBanner(
    message: String,
    severity: AppBannerSeverity = AppBannerSeverity.Info,
    modifier: Modifier = Modifier,
    density: AppBannerDensity = AppBannerDensity.Default,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionTestTag: String? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = null,
    dismissContentDescription: String? = null,
    announceLiveRegion: Boolean = true,
    liveRegionRole: StatusLiveRegionRole = if (severity == AppBannerSeverity.Error) {
        StatusLiveRegionRole.Alert
    } else {
        StatusLiveRegionRole.Status
    },
) {
    val colors = resolveAppBannerColors(severity = severity, colorScheme = MaterialTheme.colorScheme)
    val compact = density == AppBannerDensity.Compact
    val shape = RoundedCornerShape(if (compact) 8.dp else 12.dp)
    val contentPadding = if (compact) {
        PaddingValues(horizontal = 10.dp, vertical = 6.dp)
    } else {
        PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    }
    val spacing = if (compact) 8.dp else 12.dp
    val iconSize = if (compact) 16.dp else 20.dp
    val textStyle = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium
    val resolvedAction = onAction ?: onRetry
    val resolvedActionLabel = when {
        onAction != null -> actionLabel
        onRetry != null -> retryLabel ?: appStringResource(AppStrings.common_retry)
        else -> null
    }
    val resolvedDismissLabel = dismissLabel ?: appStringResource(AppStrings.common_dismiss)

    Surface(
        modifier = modifier,
        shape = shape,
        color = colors.containerColor,
        contentColor = colors.contentColor,
        border = BorderStroke(1.dp, colors.borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            Icon(
                imageVector = severity.icon(),
                contentDescription = null,
                tint = colors.iconColor,
                modifier = Modifier.size(iconSize),
            )
            Text(
                text = message,
                style = textStyle,
                color = colors.contentColor,
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (announceLiveRegion) {
                            Modifier.statusLiveRegion(liveRegionRole)
                        } else {
                            Modifier
                        },
                    ),
            )
            if (resolvedActionLabel != null && resolvedAction != null) {
                TextButton(
                    onClick = resolvedAction,
                    contentPadding = if (compact) {
                        PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    } else {
                        PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 1.dp, minHeight = if (compact) 32.dp else 36.dp)
                        .then(if (actionTestTag != null) Modifier.testTag(actionTestTag) else Modifier),
                ) {
                    Text(
                        text = resolvedActionLabel,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                TextButton(
                    onClick = onSecondaryAction,
                    contentPadding = if (compact) {
                        PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    } else {
                        PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    },
                    modifier = Modifier.defaultMinSize(
                        minWidth = 1.dp,
                        minHeight = if (compact) 32.dp else 36.dp,
                    ),
                ) {
                    Text(
                        text = secondaryActionLabel,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            if (onDismiss != null) {
                if (dismissContentDescription != null && dismissLabel == null) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(if (compact) 28.dp else 32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = dismissContentDescription,
                            tint = colors.contentColor,
                            modifier = Modifier.size(if (compact) 16.dp else 18.dp),
                        )
                    }
                } else {
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = if (compact) {
                            PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        } else {
                            PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        },
                        modifier = Modifier.defaultMinSize(
                            minWidth = 1.dp,
                            minHeight = if (compact) 32.dp else 36.dp,
                        ),
                    ) {
                        Text(
                            text = resolvedDismissLabel,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

private fun AppBannerSeverity.icon(): ImageVector = when (this) {
    AppBannerSeverity.Info -> Icons.Filled.Info
    AppBannerSeverity.Success -> Icons.Filled.CheckCircle
    AppBannerSeverity.Warning -> Icons.Filled.Warning
    AppBannerSeverity.Error -> Icons.Filled.Error
}
