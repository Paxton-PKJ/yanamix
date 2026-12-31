package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppPluralString
import me.paxton.yanamix.ui.strings.resolveAppString

internal fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure ->
        cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

internal data class AppShellStrings(
    val language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    val back: String = "",
    val backToDetailsSource: String = "",
    val exitPlayer: String = "",
    val backToAbout: String = "",
    val backToLibrary: String = "",
    val missingServerForLibrary: String = "",
    val missingServerForSearch: String = "",
    val search: String = "",
    val servers: String = "",
    val library: String = "",
    val settings: String = "",
    val favorites: String = "",
    val missingServerForFavorites: String = "",
    val backToSettings: String = "",
    val aggregateHistory: String = "",
    val aggregateFavorites: String = "",
    val aggregateSearch: String = "",
    val aggregationDisabled: String = "",
    val relogin: String = "",
    /** 同步中心导航项标签（ADR-0072 决策 G）。 */
    val sync: String = "",
    /** Snackbar 动作标签「查看」：把用户带到同步中心（决策 F）。 */
    val view: String = "",
    /** side sheet 遮罩的无障碍描述（决策 E：foundation 的 scrimContentDescription 无默认值）。 */
    val syncSheetClose: String = "",
) {
    fun sidebarRemoveFailed(detail: String): String =
        resolveAppString(language, AppStrings.app_shell_sidebar_remove_failed, detail)

    fun sidebarReorderFailed(detail: String): String =
        resolveAppString(language, AppStrings.app_shell_sidebar_reorder_failed, detail)

    /** 与 AggregationSettingsScreen 的「$saveFailed: $error」同一格式。 */
    fun settingsSaveFailed(detail: String): String =
        resolveAppString(language, AppStrings.app_shell_settings_save_failed, detail)

    fun pageFailed(detail: String): String =
        resolveAppString(language, AppStrings.app_shell_page_failed, detail)

    fun serverRequiresLogin(serverName: String): String =
        resolveAppString(language, AppStrings.app_shell_server_requires_login, serverName)

    fun syncFailedSummary(count: Int): String =
        resolveAppPluralString(language, AppPlurals.shell_sync_failed_summary, count, count)

    fun syncBlockedServer(serverName: String): String =
        resolveAppString(language, AppStrings.app_shell_sync_blocked_server, serverName)

    /** 新出现的失败行一次性提示（ADR-0072 决策 F）。 */
    fun syncFailed(count: Int): String =
        resolveAppPluralString(language, AppPlurals.sync_failed_changes_count, count, count)
}
