package me.paxton.yanamix.feature.player

import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.player_log_enhancement_changed
import me.paxton.yanamix.ui.strings.player_log_enhancement_failed
import me.paxton.yanamix.ui.strings.player_log_enhancement_off
import me.paxton.yanamix.ui.strings.player_log_enhancement_op
import me.paxton.yanamix.ui.strings.player_log_enhancement_performance
import me.paxton.yanamix.ui.strings.player_log_enhancement_quality
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import org.jetbrains.compose.resources.getString

internal const val PlayerVideoEnhancementLogTag = "VideoPlayerUi"

internal suspend fun logVideoEnhancementChange(
    logger: AppLogger?,
    mode: VideoEnhancementMode,
    error: Throwable? = null,
) {
    val appLogger = logger ?: return
    withNewTrace {
        withPageScope(PlayerPageScope) {
            val label = when (mode) {
                VideoEnhancementMode.Off -> getString(Res.string.player_log_enhancement_off)
                VideoEnhancementMode.Performance -> getString(Res.string.player_log_enhancement_performance)
                VideoEnhancementMode.Quality -> getString(Res.string.player_log_enhancement_quality)
            }
            val operation = getString(Res.string.player_log_enhancement_op)
            appLogger.log(
                level = if (error == null) LogLevel.Info else LogLevel.Warning,
                tag = PlayerVideoEnhancementLogTag,
                message = if (error == null) {
                    getString(Res.string.player_log_enhancement_changed) + ": $label"
                } else {
                    getString(Res.string.player_log_enhancement_failed) + ": $label — ${error.message}"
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
