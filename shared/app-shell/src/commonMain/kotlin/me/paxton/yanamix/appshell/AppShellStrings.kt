package me.paxton.yanamix.appshell

import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode

/** 设置/子页 chrome 标题（与返回同行）；文案与各 Screen 原 headline 对齐。 */
internal fun subPageTitleAppearance(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "外观"
    else -> "Appearance"
}

internal fun subPageTitleAggregation(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "聚合与优选"
    else -> "Aggregation & preference"
}

internal fun subPageTitleMediaLibrary(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "媒体库"
    else -> "Media library"
}

internal fun subPageTitleDiagnostics(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "诊断信息"
    else -> "Diagnostics"
}

internal fun subPageTitlePlayerInteraction(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "交互与界面选项"
    else -> "Interaction & interface"
}

internal fun subPageTitlePlayer(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "播放器"
    else -> "Player"
}

internal fun subPageTitleDanmaku(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "弹幕"
    else -> "Danmaku"
}

internal fun subPageTitleAbout(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "关于"
    else -> "About"
}

internal fun subPageTitleOpenSourceLicenses(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "开源许可"
    else -> "Open source licenses"
}

private fun backLabelToAbout(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "返回关于"
    else -> "Back to About"
}

internal fun subPageTitleIconManagement(mode: IconManagementMode): String = when (AppLanguageSettings.lockedDisplayLanguage) {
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

internal fun appShellStrings(): AppShellStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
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
        relogin = "重新登录",
        sync = "同步",
        view = "查看",
        syncSheetClose = "关闭同步",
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
        relogin = "Sign in again",
        sync = "Sync",
        view = "View",
        syncSheetClose = "Close sync",
    )
}
