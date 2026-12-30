package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters

@Composable
internal actual fun rememberWallClockFormatter(
    nowMillis: () -> Long,
): () -> String =
    remember(nowMillis) {
        {
            formatWallClockTime(epochMillis = nowMillis())
        }
    }

internal actual fun currentWallClockEpochMillis(): Long = System.currentTimeMillis()

internal actual fun formatWallClockTime(
    epochMillis: Long?,
): String = LocaleFormatters.formatWallClockForTag(
    epochMillis = epochMillis ?: System.currentTimeMillis(),
    is24Hour = true,
    languageTag = "und",
)
