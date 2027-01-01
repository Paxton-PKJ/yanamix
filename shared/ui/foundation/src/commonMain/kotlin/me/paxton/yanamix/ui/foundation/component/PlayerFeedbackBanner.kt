package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.PlayerHudScrimColor
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

const val PlayerFeedbackBannerTag: String = "player-feedback-banner"
const val PlayerFeedbackBannerDismissTag: String = "player-feedback-banner-dismiss"

fun playerFeedbackSeverityIconTag(severity: AppSnackbarSeverity): String =
    "player-feedback-banner-icon-${severity.name.lowercase()}"

/**
 * Resolves a severity icon color for [PlayerFeedbackBanner] against the worst-case bright-frame
 * composited dark scrim (`scrimColor.compositeOver(Color.White)`), delegating to
 * [resolveSnackbarIconColor] so the icon guarantees >= 3:1 non-text contrast (WCAG 2.2 SC 1.4.11)
 * over both pure white and pure black video frames across Light, Dark, AMOLED, and seeded schemes.
 */
fun resolvePlayerFeedbackIconColor(
    severity: AppSnackbarSeverity,
    colorScheme: ColorScheme,
    scrimColor: Color = PlayerHudScrimColor,
): Color {
    val worstCaseScrimBg = scrimColor.compositeOver(Color.White)
    return resolveSnackbarIconColor(
        severity = severity,
        colorScheme = colorScheme.copy(
            inverseSurface = worstCaseScrimBg,
            inverseOnSurface = Color.White,
        ),
    )
}

/**
 * Unified player-scoped feedback banner for non-fatal player notices and errors (playback command
 * errors, screenshot results, lock/unlock notices, and danmaku settings write failures).
 *
 * Uses [ScrimPillSurface] with [PlayerHudScrimColor] for high-contrast readability over arbitrary
 * bright video frames, pairs semantic color with a distinct [AppSnackbarSeverity] icon, exposes
 * accessible status live-region semantics, and provides an explicit dismiss button.
 */
@Composable
fun PlayerFeedbackBanner(
    text: String,
    severity: AppSnackbarSeverity,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    dismissContentDescription: String = appStringResource(AppStrings.player_notice_dismiss),
    maxWidth: Dp = PlayerFeedbackBannerMaxWidth,
    includeLiveRegion: Boolean = true,
) {
    val iconColor = resolvePlayerFeedbackIconColor(
        severity = severity,
        colorScheme = MaterialTheme.colorScheme,
    )
    ScrimPillSurface(
        modifier = modifier
            .testTag(PlayerFeedbackBannerTag)
            .widthIn(max = maxWidth),
        scrimColor = PlayerHudScrimColor,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(
            start = 12.dp,
            end = if (onDismiss != null) 4.dp else 12.dp,
            top = 4.dp,
            bottom = 4.dp,
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = severity.icon(),
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier
                    .size(20.dp)
                    .testTag(playerFeedbackSeverityIconTag(severity)),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .then(
                        if (includeLiveRegion) {
                            Modifier.statusLiveRegion(StatusLiveRegionRole.Status)
                        } else {
                            Modifier
                        },
                    ),
            )
            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(PlayerFeedbackBannerDismissTag),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = dismissContentDescription,
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

private val PlayerFeedbackBannerMaxWidth = 480.dp
