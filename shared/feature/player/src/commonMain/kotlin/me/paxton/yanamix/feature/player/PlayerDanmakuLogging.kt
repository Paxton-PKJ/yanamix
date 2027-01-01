package me.paxton.yanamix.feature.player

import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

internal const val PlayerDanmakuLogTag = "PlayerDanmakuEffect"

internal suspend fun logDanmakuToggle(
    logger: AppLogger?,
    enabled: Boolean,
    error: Throwable? = null,
) {
    val appLogger = logger ?: return
    val language = AppLanguageSettings.lockedDisplayLanguage
    withNewTrace {
        withPageScope(PlayerPageScope) {
            val operation = resolveAppString(language, AppStrings.player_log_danmaku_toggle_op)
            val stateLabel = if (enabled) {
                resolveAppString(language, AppStrings.player_log_danmaku_state_on)
            } else {
                resolveAppString(language, AppStrings.player_log_danmaku_state_off)
            }
            appLogger.log(
                level = if (error == null) LogLevel.Info else LogLevel.Warning,
                tag = PlayerDanmakuLogTag,
                message = if (error == null) {
                    if (enabled) {
                        resolveAppString(language, AppStrings.player_log_danmaku_enabled)
                    } else {
                        resolveAppString(language, AppStrings.player_log_danmaku_disabled)
                    }
                } else {
                    resolveAppString(language, AppStrings.player_log_danmaku_toggle_failed) + ": $stateLabel — ${error.message}"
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
    val language = AppLanguageSettings.lockedDisplayLanguage
    withNewTrace {
        withPageScope(PlayerPageScope) {
            appLogger.log(
                level = LogLevel.Info,
                tag = PlayerDanmakuLogTag,
                message = resolveAppString(language, AppStrings.player_log_danmaku_autoload_skipped),
                context = LogContext(
                    domain = LogDomain.Danmaku,
                    operation = resolveAppString(language, AppStrings.player_log_danmaku_autoload_op),
                ),
            )
        }
    }
}

internal fun compileBlocklistRegexes(
    entries: List<BlocklistEntry>,
    logger: AppLogger?,
): List<Regex> {
    val compiled = mutableListOf<Regex>()
    entries.forEachIndexed { index, entry ->
        if (!entry.enabled || !entry.isRegex) return@forEachIndexed
        try {
            compiled += Regex(entry.pattern)
        } catch (error: IllegalArgumentException) {
            logger?.log(
                level = LogLevel.Warning,
                tag = PlayerDanmakuLogTag,
                message = "Skipped invalid danmaku blocklist regex at index=$index (type=${error::class.simpleName ?: "IllegalArgumentException"})",
                cause = null,
                context = LogContext(domain = LogDomain.Danmaku),
            )
        }
    }
    return compiled
}
