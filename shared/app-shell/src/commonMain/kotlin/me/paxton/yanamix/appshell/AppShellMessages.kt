package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.appPluralStringResource
import me.paxton.yanamix.ui.foundation.i18n.appStringResource
import me.paxton.yanamix.ui.foundation.i18n.getAppPluralString
import me.paxton.yanamix.ui.foundation.i18n.getAppString
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.app_shell_page_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_server_requires_login
import yanamix.shared.ui.foundation.generated.resources.app_shell_settings_save_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_sidebar_remove_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_sidebar_reorder_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_sync_blocked_server
import yanamix.shared.ui.foundation.generated.resources.sync_failed_changes_count
import yanamix.shared.ui.foundation.generated.resources.sync_failed_summary_count

internal fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure ->
        cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

internal data class AppShellStrings(
    val back: String,
    val backToLibrary: String,
    val missingServerForLibrary: String,
    val missingServerForSearch: String,
    val favorites: String,
    val missingServerForFavorites: String,
    val backToSettings: String,
    val aggregateHistory: String,
    val aggregateFavorites: String,
    val aggregateSearch: String,
    val aggregationDisabled: String,
    val relogin: String,
    /** 同步中心导航项标签（ADR-0072 决策 G）。 */
    val sync: String,
    /** Snackbar 动作标签「查看」：把用户带到同步中心（决策 F）。 */
    val view: String,
    /** side sheet 遮罩的无障碍描述（决策 E：foundation 的 scrimContentDescription 无默认值）。 */
    val syncSheetClose: String,
)

internal suspend fun formatSidebarRemoveFailed(
    detail: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppString(Res.string.app_shell_sidebar_remove_failed, detail, language = language)

internal suspend fun formatSidebarReorderFailed(
    detail: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppString(Res.string.app_shell_sidebar_reorder_failed, detail, language = language)

/** 与 AggregationSettingsScreen 的「$saveFailed: $error」同一格式。 */
internal suspend fun formatSettingsSaveFailed(
    detail: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppString(Res.string.app_shell_settings_save_failed, detail, language = language)

internal suspend fun formatPageFailed(
    detail: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppString(Res.string.app_shell_page_failed, detail, language = language)

@Composable
internal fun serverRequiresLoginText(serverName: String): String =
    appStringResource(Res.string.app_shell_server_requires_login, serverName)

internal suspend fun formatServerRequiresLogin(
    serverName: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppString(Res.string.app_shell_server_requires_login, serverName, language = language)

@Composable
internal fun syncFailedSummaryText(count: Int): String =
    appPluralStringResource(Res.plurals.sync_failed_summary_count, count, count)

internal suspend fun formatSyncFailedSummary(
    count: Int,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppPluralString(Res.plurals.sync_failed_summary_count, count, count, language = language)

internal suspend fun formatSyncBlockedServer(
    serverName: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppString(Res.string.app_shell_sync_blocked_server, serverName, language = language)

/** 新出现的失败行一次性提示（ADR-0072 决策 F）。 */
@Composable
internal fun syncFailedText(count: Int): String =
    appPluralStringResource(Res.plurals.sync_failed_changes_count, count, count)

internal suspend fun formatSyncFailed(
    count: Int,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = getAppPluralString(Res.plurals.sync_failed_changes_count, count, count, language = language)
