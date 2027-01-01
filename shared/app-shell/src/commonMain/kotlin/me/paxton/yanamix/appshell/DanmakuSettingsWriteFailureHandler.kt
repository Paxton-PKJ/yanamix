package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.player.DanmakuBindingSaveOperation
import me.paxton.yanamix.feature.player.logSanitizedDanmakuBindingWriteFailure
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.i18n.presentDomainErrorCode

/**
 * 将播放器弹幕设置写入失败的「诊断日志」与「播放器内局部反馈横幅」分开，不再投递到壳层全局 Snackbar：
 * - 手动选集绑定保存失败（[DanmakuBindingSaveOperation]）：进入控制台/持久化 [appLogger] 前仅保留安全的操作名与
 *   异常类型等诊断信息（不透传原始 `Throwable` 及 `message`，避免路径/签名进入日志查看器），
 *   播放器反馈横幅仅展示安全本地化的 [DomainErrorCode.DanmakuBindingSaveFailed] 文案。
 * - 其余弹幕设置写入失败：写入 [appLogger] 错误日志，并通过 [onShowPlayerFeedback] 在播放器局部横幅中展示
 *   安全本地化提示（不排队进入在锁屏期间隐藏的全局 `AppSnackbarHost`）。
 * - [isPlayerLocked] 为 true 时仅记录日志、不触发横幅展示。
 */
internal fun reportPlayerDanmakuSettingsWriteFailure(
    operation: String,
    error: Throwable,
    appLogger: AppLogger?,
    isPlayerLocked: Boolean = false,
    onShowPlayerFeedback: (String) -> Unit,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    val feedbackText = if (operation == DanmakuBindingSaveOperation) {
        logSanitizedDanmakuBindingWriteFailure(appLogger, operation, error)
        presentDomainErrorCode(DomainErrorCode.DanmakuBindingSaveFailed, language)
    } else {
        appLogger?.log(LogLevel.Error, "PlayerDanmakuEffect", "设置写入失败: $operation", cause = error)
        presentDanmakuSettingsSaveFailed(language)
    }
    if (!isPlayerLocked) {
        onShowPlayerFeedback(feedbackText)
    }
}

internal fun presentDanmakuSettingsSaveFailed(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = if (language == AppDisplayLanguage.SimplifiedChinese) {
    "弹幕设置保存失败，请稍后重试。"
} else {
    "Failed to save danmaku settings. Please try again."
}
