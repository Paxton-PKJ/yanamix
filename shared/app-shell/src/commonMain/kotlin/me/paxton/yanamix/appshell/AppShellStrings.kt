package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppString

/** 设置/子页 chrome 标题（与返回同行）；文案与各 Screen 原 headline 对齐。 */
@Composable
internal fun subPageTitleAppearance(): String = appStringResource(AppStrings.app_shell_subpage_appearance)

@Composable
internal fun subPageTitleAggregation(): String = appStringResource(AppStrings.app_shell_subpage_aggregation)

@Composable
internal fun subPageTitleMediaLibrary(): String = appStringResource(AppStrings.app_shell_subpage_media_library)

@Composable
internal fun subPageTitleDiagnostics(): String = appStringResource(AppStrings.app_shell_subpage_diagnostics)

@Composable
internal fun subPageTitlePlayerInteraction(): String = appStringResource(AppStrings.app_shell_subpage_player_interaction)

@Composable
internal fun subPageTitlePlayer(): String = appStringResource(AppStrings.app_shell_subpage_player)

@Composable
internal fun subPageTitleDanmaku(): String = appStringResource(AppStrings.app_shell_subpage_danmaku)

@Composable
internal fun subPageTitleAbout(): String = appStringResource(AppStrings.app_shell_subpage_about)

@Composable
internal fun subPageTitleOpenSourceLicenses(): String = appStringResource(AppStrings.app_shell_subpage_open_source_licenses)

@Composable
internal fun subPageTitleIconManagement(mode: IconManagementMode): String = when (mode) {
    IconManagementMode.ManageOnly -> appStringResource(AppStrings.icon_management_title)
    is IconManagementMode.PickForServer -> appStringResource(AppStrings.icon_management_pick_title)
}

internal fun AppRoute.backLabel(strings: AppShellStrings): String? = when (this) {
    is AppRoute.Details -> strings.backToDetailsSource
    is AppRoute.PersonDetails -> strings.back
    is AppRoute.LibraryBrowse -> strings.backToLibrary
    is AppRoute.MediaList -> strings.back
    is AppRoute.IconManagement -> strings.back
    is AppRoute.Player -> strings.exitPlayer
    is AppRoute.Diagnostics -> strings.backToSettings
    is AppRoute.AppearanceSettings -> strings.backToSettings
    is AppRoute.AggregationSettings -> strings.backToSettings
    is AppRoute.MediaLibrarySettings -> strings.backToSettings
    is AppRoute.PlayerInteractionSettings -> strings.backToSettings
    is AppRoute.PlayerSettings -> strings.backToSettings
    is AppRoute.MpvOptionsSettings -> strings.backToSettings
    is AppRoute.DanmakuSettings -> strings.backToSettings
    is AppRoute.LogViewer -> strings.backToSettings
    is AppRoute.About -> strings.backToSettings
    // 开源许可页从关于页进入,返回语义为「返回关于」。
    is AppRoute.OpenSourceLicenses -> strings.backToAbout
    AppRoute.Splash,
    AppRoute.ServerManagement,
    AppRoute.Library,
    AppRoute.Favorites,
    AppRoute.AggregateHistory,
    AppRoute.Search,
    AppRoute.Settings,
    -> null
}

@Composable
internal fun appShellStrings(): AppShellStrings = AppShellStrings(
    language = LocalAppDisplayLanguage.current,
    back = appStringResource(AppStrings.app_shell_field_back),
    backToDetailsSource = appStringResource(AppStrings.app_shell_back_label_2),
    exitPlayer = appStringResource(AppStrings.app_shell_back_label_3),
    backToAbout = appStringResource(AppStrings.app_shell_back_to_about),
    backToLibrary = appStringResource(AppStrings.app_shell_field_back_to_library),
    missingServerForLibrary = appStringResource(AppStrings.app_shell_field_missing_server_for_library),
    missingServerForSearch = appStringResource(AppStrings.app_shell_field_missing_server_for_search),
    search = appStringResource(AppStrings.app_shell_nav_search),
    servers = appStringResource(AppStrings.app_shell_nav_servers),
    library = appStringResource(AppStrings.app_shell_nav_library),
    settings = appStringResource(AppStrings.app_shell_nav_settings),
    favorites = appStringResource(AppStrings.app_shell_field_favorites),
    aggregateFavorites = appStringResource(AppStrings.app_shell_field_aggregate_favorites),
    aggregateSearch = appStringResource(AppStrings.app_shell_field_aggregate_search),
    missingServerForFavorites = appStringResource(AppStrings.app_shell_field_missing_server_for_favorites),
    backToSettings = appStringResource(AppStrings.app_shell_field_back_to_settings),
    aggregateHistory = appStringResource(AppStrings.app_shell_field_aggregate_history),
    aggregationDisabled = appStringResource(AppStrings.app_shell_field_aggregation_disabled),
    relogin = appStringResource(AppStrings.app_shell_field_relogin),
    sync = appStringResource(AppStrings.app_shell_field_sync),
    view = appStringResource(AppStrings.app_shell_field_view),
    syncSheetClose = appStringResource(AppStrings.app_shell_field_sync_sheet_close),
)

internal fun resolveAppShellStrings(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): AppShellStrings = AppShellStrings(
    language = language,
    back = resolveAppString(language, AppStrings.app_shell_field_back),
    backToDetailsSource = resolveAppString(language, AppStrings.app_shell_back_label_2),
    exitPlayer = resolveAppString(language, AppStrings.app_shell_back_label_3),
    backToAbout = resolveAppString(language, AppStrings.app_shell_back_to_about),
    backToLibrary = resolveAppString(language, AppStrings.app_shell_field_back_to_library),
    missingServerForLibrary = resolveAppString(language, AppStrings.app_shell_field_missing_server_for_library),
    missingServerForSearch = resolveAppString(language, AppStrings.app_shell_field_missing_server_for_search),
    search = resolveAppString(language, AppStrings.app_shell_nav_search),
    servers = resolveAppString(language, AppStrings.app_shell_nav_servers),
    library = resolveAppString(language, AppStrings.app_shell_nav_library),
    settings = resolveAppString(language, AppStrings.app_shell_nav_settings),
    favorites = resolveAppString(language, AppStrings.app_shell_field_favorites),
    aggregateFavorites = resolveAppString(language, AppStrings.app_shell_field_aggregate_favorites),
    aggregateSearch = resolveAppString(language, AppStrings.app_shell_field_aggregate_search),
    missingServerForFavorites = resolveAppString(language, AppStrings.app_shell_field_missing_server_for_favorites),
    backToSettings = resolveAppString(language, AppStrings.app_shell_field_back_to_settings),
    aggregateHistory = resolveAppString(language, AppStrings.app_shell_field_aggregate_history),
    aggregationDisabled = resolveAppString(language, AppStrings.app_shell_field_aggregation_disabled),
    relogin = resolveAppString(language, AppStrings.app_shell_field_relogin),
    sync = resolveAppString(language, AppStrings.app_shell_field_sync),
    view = resolveAppString(language, AppStrings.app_shell_field_view),
    syncSheetClose = resolveAppString(language, AppStrings.app_shell_field_sync_sheet_close),
)
