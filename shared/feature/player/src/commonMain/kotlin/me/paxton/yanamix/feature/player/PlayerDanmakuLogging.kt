package me.paxton.yanamix.feature.player

import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

internal const val PlayerDanmakuLogTag = "PlayerDanmakuEffect"

internal suspend fun logDanmakuToggle(
    logger: AppLogger?,
    enabled: Boolean,
    error: Throwable? = null,
) {
    val appLogger = logger ?: return
    withNewTrace {
        withPageScope(PlayerPageScope) {
            val language = AppLanguageSettings.currentDisplayLanguage
            val operation = localizedAppText(language, "切换弹幕总开关", "Toggle danmaku")
            val stateLabel = if (enabled) {
                localizedAppText(language, "开启", "on")
            } else {
                localizedAppText(language, "关闭", "off")
            }
            appLogger.log(
                level = if (error == null) LogLevel.Info else LogLevel.Warning,
                tag = PlayerDanmakuLogTag,
                message = if (error == null) {
                    if (enabled) {
                        localizedAppText(language, "开启弹幕", "Danmaku enabled")
                    } else {
                        localizedAppText(language, "关闭弹幕", "Danmaku disabled")
                    }
                } else {
                    localizedAppText(language, "保存弹幕总开关状态失败", "Failed to save danmaku toggle") + ": $stateLabel — ${error.message}"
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
            val language = AppLanguageSettings.currentDisplayLanguage
            appLogger.log(
                level = LogLevel.Info,
                tag = PlayerDanmakuLogTag,
                message = localizedAppText(
                    language,
                    "弹幕总开关已关闭，不加载弹幕。",
                    "Danmaku is disabled; automatic loading was skipped.",
                ),
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = localizedAppText(language, "自动加载弹幕", "Load danmaku automatically"),
                ),
            )
        }
    }
}
