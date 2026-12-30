package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.player.DanmakuBindingSaveOperation
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.i18n.presentDomainErrorCode

/**
 * 将播放器弹幕设置写入失败的「诊断日志」与「Snackbar 展示」分开：
 * - 手动选集绑定保存失败（[DanmakuBindingSaveOperation]）：保留原始 [Throwable] 记入 [appLogger]，
 *   Snackbar 仅展示安全本地化的 [DomainErrorCode.DanmakuBindingSaveFailed] 文案，不泄漏路径、查询串或异常原文。
 * - 其余弹幕设置写入失败：沿用既有 [SettingsWriteErrors.report]，不改变其他设置的行为。
 */
internal fun reportPlayerDanmakuSettingsWriteFailure(
    operation: String,
    error: Throwable,
    settingsWriteErrors: SettingsWriteErrors,
    appLogger: AppLogger?,
    onShowSafeSnackbar: (String) -> Unit,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    if (operation == DanmakuBindingSaveOperation) {
        appLogger?.log(LogLevel.Error, "PlayerDanmakuEffect", "设置写入失败: $operation", cause = error)
        onShowSafeSnackbar(presentDomainErrorCode(DomainErrorCode.DanmakuBindingSaveFailed, language))
    } else {
        settingsWriteErrors.report("PlayerDanmakuEffect", operation, error)
    }
}
