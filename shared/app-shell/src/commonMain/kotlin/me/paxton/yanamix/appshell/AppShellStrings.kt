package me.paxton.yanamix.appshell

import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode

/** 设置/子页 chrome 标题（与返回同行）；文案与各 Screen 原 headline 对齐。 */
internal fun subPageTitleAppearance(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "外观"
    else -> "Appearance"
}

internal fun subPageTitleAggregation(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "聚合与优选"
    else -> "Aggregation & preference"
}

internal fun subPageTitleMediaLibrary(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "媒体库"
    else -> "Media library"
}

internal fun subPageTitleDiagnostics(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "诊断信息"
    else -> "Diagnostics"
}

internal fun subPageTitlePlayerInteraction(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "交互与界面选项"
    else -> "Interaction & interface"
}

internal fun subPageTitlePlayer(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "播放器"
    else -> "Player"
}

internal fun subPageTitleDanmaku(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "弹幕"
    else -> "Danmaku"
}

internal fun subPageTitleAbout(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "关于"
    else -> "About"
}

internal fun subPageTitleOpenSourceLicenses(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "开源许可"
    else -> "Open source licenses"
}

private fun backLabelToAbout(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> "返回关于"
    else -> "Back to About"
}

internal fun subPageTitleIconManagement(
    mode: IconManagementMode,
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> when (mode) {
        IconManagementMode.ManageOnly -> "图标管理"
        is IconManagementMode.PickForServer -> "选择服务器图标"
    }
    else -> when (mode) {
        IconManagementMode.ManageOnly -> "Icon Management"
        is IconManagementMode.PickForServer -> "Choose Server Icon"
    }
}

internal fun AppRoute.backLabel(strings: AppShellStrings): String? = when (this) {
    is AppRoute.Details -> "返回详情来源"
    is AppRoute.PersonDetails -> "返回"
    is AppRoute.LibraryBrowse -> strings.backToLibrary
    is AppRoute.MediaList -> strings.back
    is AppRoute.IconManagement -> strings.back
    is AppRoute.Player -> "退出播放"
    is AppRoute.Diagnostics -> "返回设置"
    is AppRoute.AppearanceSettings -> "返回设置"
    is AppRoute.AggregationSettings -> strings.backToSettings
    is AppRoute.MediaLibrarySettings -> strings.backToSettings
    is AppRoute.PlayerInteractionSettings -> strings.backToSettings
    is AppRoute.PlayerSettings -> strings.backToSettings
    is AppRoute.MpvOptionsSettings -> strings.backToSettings
    is AppRoute.DanmakuSettings -> strings.backToSettings
    is AppRoute.LogViewer -> strings.backToSettings
    is AppRoute.About -> strings.backToSettings
    // 开源许可页从关于页进入,返回语义为「返回关于」。
    is AppRoute.OpenSourceLicenses -> backLabelToAbout()
    AppRoute.Splash,
    AppRoute.ServerManagement,
    AppRoute.Library,
    AppRoute.Favorites,
    AppRoute.AggregateHistory,
    AppRoute.Search,
    AppRoute.Settings,
    -> null
}

internal fun appShellStrings(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): AppShellStrings = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> AppShellStrings(
        back = "返回",
        backToLibrary = "返回媒体库",
        missingServerForLibrary = "请先添加并选择服务器后再浏览媒体库。",
        missingServerForSearch = "请先添加并选择服务器后再搜索媒体。",
        favorites = "收藏",
        aggregateFavorites = "聚合收藏",
        aggregateSearch = "聚合搜索",
        missingServerForFavorites = "请先添加并选择服务器后再查看收藏。",
        backToSettings = "返回设置",
        aggregateHistory = "聚合历史",
        aggregationDisabled = "聚合模式未开启。请在设置中开启聚合模式后再查看聚合历史。",
        sidebarRemoveFailedPrefix = "无法从侧边栏移除服务器：",
        sidebarReorderFailedPrefix = "无法保存侧边栏服务器顺序：",
        settingsSaveFailed = "设置保存失败",
        pageFailed = "页面发生错误",
        serverRequiresLoginTemplate = "服务器“%s”已退出登录，请重新登录后继续。",
        relogin = "重新登录",
        syncFailedSummaryTemplate = "有 %d 条同步失败记录",
        syncBlockedServerTemplate = "服务器“%s”因登录失效已暂停同步",
        sync = "同步",
        view = "查看",
        syncSheetClose = "关闭同步",
        syncFailedTemplate = "%d 项更改同步失败",
    )
    else -> AppShellStrings(
        back = "Back",
        backToLibrary = "Back to library",
        missingServerForLibrary = "Add and select a server before browsing libraries.",
        missingServerForSearch = "Add and select a server before searching media.",
        favorites = "Favorites",
        aggregateFavorites = "Aggregate favorites",
        aggregateSearch = "Aggregate search",
        missingServerForFavorites = "Add and select a server before viewing favorites.",
        backToSettings = "Back to settings",
        aggregateHistory = "Aggregate history",
        aggregationDisabled = "Aggregation mode is off. Enable it in Settings to view aggregate history.",
        sidebarRemoveFailedPrefix = "Could not remove the server from the sidebar: ",
        sidebarReorderFailedPrefix = "Could not save the sidebar server order: ",
        settingsSaveFailed = "Failed to save settings",
        pageFailed = "A page failed",
        serverRequiresLoginTemplate = "Server “%s” is signed out. Sign in again to continue.",
        relogin = "Sign in again",
        syncFailedSummaryTemplate = "%d sync failures",
        syncBlockedServerTemplate = "Server “%s” is paused because its login expired",
        sync = "Sync",
        view = "View",
        syncSheetClose = "Close sync",
        syncFailedTemplate = "%d changes failed to sync",
    )
}
