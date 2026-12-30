package me.paxton.yanamix.appshell

import me.paxton.yanamix.domain.error.DomainError

internal fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure ->
        cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

internal data class AppShellStrings(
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
    val sidebarRemoveFailedPrefix: String = "",
    val sidebarReorderFailedPrefix: String = "",
    /** 与设置页（聚合 / 媒体库设置）既有的保存失败文案相同。 */
    val settingsSaveFailed: String = "",
    val pageFailed: String = "",
    val serverRequiresLoginTemplate: String = "",
    val relogin: String = "",
    val syncFailedSummaryTemplate: String = "",
    val syncBlockedServerTemplate: String = "",
    /** 同步中心导航项标签（ADR-0072 决策 G）。 */
    val sync: String = "",
    /** Snackbar 动作标签「查看」：把用户带到同步中心（决策 F）。 */
    val view: String = "",
    /** side sheet 遮罩的无障碍描述（决策 E：foundation 的 scrimContentDescription 无默认值）。 */
    val syncSheetClose: String = "",
    val syncFailedTemplate: String = "",
) {
    fun sidebarRemoveFailed(detail: String): String = sidebarRemoveFailedPrefix + detail

    fun sidebarReorderFailed(detail: String): String = sidebarReorderFailedPrefix + detail

    /** 与 AggregationSettingsScreen 的「$saveFailed: $error」同一格式。 */
    fun settingsSaveFailed(detail: String): String = "$settingsSaveFailed: $detail"

    fun pageFailed(detail: String): String = "$pageFailed: $detail"

    fun serverRequiresLogin(serverName: String): String = serverRequiresLoginTemplate.replace("%s", serverName)

    fun syncFailedSummary(count: Int): String = syncFailedSummaryTemplate.replace("%d", count.toString())

    fun syncBlockedServer(serverName: String): String = syncBlockedServerTemplate.replace("%s", serverName)

    /** 新出现的失败行一次性提示（ADR-0072 决策 F）。 */
    fun syncFailed(count: Int): String = syncFailedTemplate.replace("%d", count.toString())
}
