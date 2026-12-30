package me.paxton.yanamix.feature.player

import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.player_log_danmaku_autoload_op
import me.paxton.yanamix.ui.strings.player_log_danmaku_autoload_skipped
import me.paxton.yanamix.ui.strings.player_log_danmaku_disabled
import me.paxton.yanamix.ui.strings.player_log_danmaku_enabled
import me.paxton.yanamix.ui.strings.player_log_danmaku_state_off
import me.paxton.yanamix.ui.strings.player_log_danmaku_state_on
import me.paxton.yanamix.ui.strings.player_log_danmaku_toggle_failed
import me.paxton.yanamix.ui.strings.player_log_danmaku_toggle_op
import org.jetbrains.compose.resources.getString

internal const val PlayerDanmakuLogTag = "PlayerDanmakuEffect"

internal suspend fun logDanmakuToggle(
    logger: AppLogger?,
    enabled: Boolean,
    error: Throwable? = null,
) {
    val appLogger = logger ?: return
    withNewTrace {
        withPageScope(PlayerPageScope) {
            val operation = getString(Res.string.player_log_danmaku_toggle_op)
            val stateLabel = if (enabled) {
                getString(Res.string.player_log_danmaku_state_on)
            } else {
                getString(Res.string.player_log_danmaku_state_off)
            }
            appLogger.log(
                level = if (error == null) LogLevel.Info else LogLevel.Warning,
                tag = PlayerDanmakuLogTag,
                message = if (error == null) {
                    if (enabled) {
                        getString(Res.string.player_log_danmaku_enabled)
                    } else {
                        getString(Res.string.player_log_danmaku_disabled)
                    }
                } else {
                    getString(Res.string.player_log_danmaku_toggle_failed) + ": $stateLabel — ${error.message}"
                },
                cause = error,
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = operation,
                ),
            )
        }
    }
}

internal suspend fun logDanmakuAutoLoadSkipped(logger: AppLogger?) {
    val appLogger = logger ?: return
    withNewTrace {
        withPageScope(PlayerPageScope) {
            appLogger.log(
                level = LogLevel.Info,
                tag = PlayerDanmakuLogTag,
                message = getString(Res.string.player_log_danmaku_autoload_skipped),
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = getString(Res.string.player_log_danmaku_autoload_op),
                ),
            )
        }
    }
}
