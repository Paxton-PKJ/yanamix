package me.paxton.yanamix.feature.player

import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

internal const val PlayerVideoEnhancementLogTag = "VideoPlayerUi"

internal suspend fun logVideoEnhancementChange(
    logger: AppLogger?,
    mode: VideoEnhancementMode,
    error: Throwable? = null,
) {
    val appLogger = logger ?: return
    val language = AppLanguageSettings.lockedDisplayLanguage
    withNewTrace {
        withPageScope(PlayerPageScope) {
            val label = when (mode) {
                VideoEnhancementMode.Off -> resolveAppString(language, AppStrings.player_log_enhancement_off)
                VideoEnhancementMode.Performance -> resolveAppString(language, AppStrings.player_log_enhancement_performance)
                VideoEnhancementMode.Quality -> resolveAppString(language, AppStrings.player_log_enhancement_quality)
            }
            val operation = resolveAppString(language, AppStrings.player_log_enhancement_op)
            appLogger.log(
                level = if (error == null) LogLevel.Info else LogLevel.Warning,
                tag = PlayerVideoEnhancementLogTag,
                message = if (error == null) {
                    resolveAppString(language, AppStrings.player_log_enhancement_changed) + ": $label"
                } else {
                    resolveAppString(language, AppStrings.player_log_enhancement_failed) + ": $label — ${error.message}"
                },
                cause = error,
                context = LogContext(
                    domain = LogDomain.Playback,
                    operation = operation,
                ),
            )
        }
    }
}
