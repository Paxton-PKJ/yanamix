package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.MinNonTextContrastRatio
import me.paxton.yanamix.ui.foundation.theme.MinReadableContrastRatio
import me.paxton.yanamix.ui.foundation.theme.contrastRatio
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.readableColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.readableNonTextColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

enum class AppBannerSeverity {
    Info,
    Success,
    Warning,
    Error,
}

@Immutable
data class AppBannerColors(
    val containerColor: Color,
    val contentColor: Color,
    val iconColor: Color,
    val borderColor: Color,
)

/**
 * Resolves accessible banner colors for [severity] against [ColorScheme.surfaceContainerHigh],
 * guaranteeing >= 4.5:1 text contrast (WCAG 2.2 SC 1.4.3) and >= 3:1 icon contrast (WCAG 2.2 SC 1.4.11)
 * across Light, Dark, AMOLED, and seeded color schemes.
 */
fun resolveAppBannerColors(
    severity: AppBannerSeverity,
    colorScheme: ColorScheme,
): AppBannerColors {
    val containerColor = colorScheme.surfaceContainerHigh
    val semantic = colorScheme.semanticColors
    val preferredAccent = when (severity) {
        AppBannerSeverity.Info -> semantic.info
        AppBannerSeverity.Success -> semantic.success
        AppBannerSeverity.Warning -> semantic.warning
        AppBannerSeverity.Error -> semantic.error
    }
    val contentColor = if (contrastRatio(colorScheme.onSurface, containerColor) >= MinReadableContrastRatio) {
        colorScheme.onSurface
    } else {
        readableColorOnBackground(colorScheme.onSurface, containerColor)
    }
    val iconColor = if (contrastRatio(preferredAccent, containerColor) >= MinNonTextContrastRatio) {
        preferredAccent
    } else {
        readableNonTextColorOnBackground(preferredAccent, containerColor)
    }
    return AppBannerColors(
        containerColor = containerColor,
        contentColor = contentColor,
        iconColor = iconColor,
        borderColor = iconColor.copy(alpha = 0.45f),
    )
}

/**
 * Reusable inline status/error banner with semantic severity styling, icon, WCAG 2.2 SC 4.1.3
 * live-region semantics, and optional Retry / Dismiss actions.
 */
@Composable
fun AppBanner(
    message: String,
    modifier: Modifier = Modifier,
    severity: AppBannerSeverity = AppBannerSeverity.Error,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    dismissLabel: String? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = resolveAppBannerColors(severity = severity, colorScheme = MaterialTheme.colorScheme)
    val liveRegionRole = when (severity) {
        AppBannerSeverity.Error -> StatusLiveRegionRole.Alert
        AppBannerSeverity.Info,
        AppBannerSeverity.Success,
        AppBannerSeverity.Warning,
        -> StatusLiveRegionRole.Status
    }
    val resolvedRetryLabel = retryLabel ?: appStringResource(AppStrings.common_retry)
    val resolvedDismissLabel = dismissLabel ?: appStringResource(AppStrings.common_dismiss)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadiusM),
        color = colors.containerColor,
        contentColor = colors.contentColor,
        border = BorderStroke(1.dp, colors.borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacingS),
            ) {
                Icon(
                    imageVector = severity.icon(),
                    contentDescription = null,
                    tint = colors.iconColor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.contentColor,
                    modifier = Modifier
                        .weight(1f)
                        .statusLiveRegion(liveRegionRole),
                )
            }
            if (onRetry != null || onDismiss != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onRetry != null) {
                        YanamixTextButton(
                            text = resolvedRetryLabel,
                            onClick = onRetry,
                        )
                    }
                    if (onDismiss != null) {
                        YanamixTextButton(
                            text = resolvedDismissLabel,
                            onClick = onDismiss,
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
