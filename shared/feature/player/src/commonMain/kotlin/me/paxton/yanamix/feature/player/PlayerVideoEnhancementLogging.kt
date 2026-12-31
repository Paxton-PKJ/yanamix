package me.paxton.yanamix.feature.player

import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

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
                VideoEnhancementMode.Off -> localizedAppText("关闭", "Off")
                VideoEnhancementMode.Performance -> localizedAppText("性能", "Performance")
                VideoEnhancementMode.Quality -> localizedAppText("质量", "Quality")
            }
            val operation = localizedAppText("切换 Anime4K 画质增强档位", "Change Anime4K enhancement mode")
            appLogger.log(
                level = if (error == null) LogLevel.Info else LogLevel.Warning,
                tag = PlayerVideoEnhancementLogTag,
                message = if (error == null) {
                    localizedAppText("切换 Anime4K 画质增强档位", "Changed Anime4K enhancement mode") + ": $label"
                } else {
                    localizedAppText("保存 Anime4K 画质增强档位失败", "Failed to save Anime4K enhancement mode") + ": $label — ${error.message}"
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
