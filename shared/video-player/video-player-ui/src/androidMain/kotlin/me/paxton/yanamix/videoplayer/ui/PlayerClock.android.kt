package me.paxton.yanamix.videoplayer.ui

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters

@Composable
internal actual fun rememberWallClockFormatter(): () -> String {
    val context = LocalContext.current
    return remember(context) {
        {
            LocaleFormatters.formatWallClock(
                epochMillis = System.currentTimeMillis(),
                is24Hour = DateFormat.is24HourFormat(context),
            )
        }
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
