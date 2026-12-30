package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters

@Composable
internal actual fun rememberWallClockFormatter(): () -> String =
    remember {
        {
            LocaleFormatters.formatWallClock(
                epochMillis = System.currentTimeMillis(),
                is24Hour = null,
            )
        }
    }

internal actual fun formatWallClockTime(
    epochMillis: Long?,
    is24Hour: Boolean?,
    languageTag: String?,
): String {
    val millis = epochMillis ?: System.currentTimeMillis()
    return if (languageTag != null) {
        LocaleFormatters.formatWallClockForTag(
            epochMillis = millis,
            is24Hour = is24Hour,
            languageTag = languageTag,
        )
    } else {
        LocaleFormatters.formatWallClock(
            epochMillis = millis,
            is24Hour = is24Hour,
        )
    }
}
