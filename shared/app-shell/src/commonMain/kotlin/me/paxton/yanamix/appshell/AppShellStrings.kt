package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.app_shell_back_label_2
import me.paxton.yanamix.ui.strings.app_shell_back_label_3
import me.paxton.yanamix.ui.strings.app_shell_back_to_about
import me.paxton.yanamix.ui.strings.app_shell_field_aggregate_favorites
import me.paxton.yanamix.ui.strings.app_shell_field_aggregate_history
import me.paxton.yanamix.ui.strings.app_shell_field_aggregate_search
import me.paxton.yanamix.ui.strings.app_shell_field_aggregation_disabled
import me.paxton.yanamix.ui.strings.app_shell_field_back
import me.paxton.yanamix.ui.strings.app_shell_field_back_to_library
import me.paxton.yanamix.ui.strings.app_shell_field_back_to_settings
import me.paxton.yanamix.ui.strings.app_shell_field_favorites
import me.paxton.yanamix.ui.strings.app_shell_field_missing_server_for_favorites
import me.paxton.yanamix.ui.strings.app_shell_field_missing_server_for_library
import me.paxton.yanamix.ui.strings.app_shell_field_missing_server_for_search
import me.paxton.yanamix.ui.strings.app_shell_field_page_failed
import me.paxton.yanamix.ui.strings.app_shell_field_relogin
import me.paxton.yanamix.ui.strings.app_shell_field_server_requires_login_template
import me.paxton.yanamix.ui.strings.app_shell_field_settings_save_failed
import me.paxton.yanamix.ui.strings.app_shell_field_sidebar_remove_failed_prefix
import me.paxton.yanamix.ui.strings.app_shell_field_sidebar_reorder_failed_prefix
import me.paxton.yanamix.ui.strings.app_shell_field_sync
import me.paxton.yanamix.ui.strings.app_shell_field_sync_blocked_server_template
import me.paxton.yanamix.ui.strings.app_shell_field_sync_failed_summary_template
import me.paxton.yanamix.ui.strings.app_shell_field_sync_failed_template
import me.paxton.yanamix.ui.strings.app_shell_field_sync_sheet_close
import me.paxton.yanamix.ui.strings.app_shell_field_view
import me.paxton.yanamix.ui.strings.app_shell_nav_library
import me.paxton.yanamix.ui.strings.app_shell_nav_search
import me.paxton.yanamix.ui.strings.app_shell_nav_servers
import me.paxton.yanamix.ui.strings.app_shell_nav_settings
import me.paxton.yanamix.ui.strings.app_shell_subpage_about
import me.paxton.yanamix.ui.strings.app_shell_subpage_aggregation
import me.paxton.yanamix.ui.strings.app_shell_subpage_appearance
import me.paxton.yanamix.ui.strings.app_shell_subpage_danmaku
import me.paxton.yanamix.ui.strings.app_shell_subpage_diagnostics
import me.paxton.yanamix.ui.strings.app_shell_subpage_media_library
import me.paxton.yanamix.ui.strings.app_shell_subpage_open_source_licenses
import me.paxton.yanamix.ui.strings.app_shell_subpage_player
import me.paxton.yanamix.ui.strings.app_shell_subpage_player_interaction
import me.paxton.yanamix.ui.strings.icon_management_pick_title
import me.paxton.yanamix.ui.strings.icon_management_title
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** 设置/子页 chrome 标题（与返回同行）；文案与各 Screen 原 headline 对齐。 */
@Composable
internal fun subPageTitleAppearance(): String = stringResource(Res.string.app_shell_subpage_appearance)

@Composable
internal fun subPageTitleAggregation(): String = stringResource(Res.string.app_shell_subpage_aggregation)

@Composable
internal fun subPageTitleMediaLibrary(): String = stringResource(Res.string.app_shell_subpage_media_library)

@Composable
internal fun subPageTitleDiagnostics(): String = stringResource(Res.string.app_shell_subpage_diagnostics)

@Composable
internal fun subPageTitlePlayerInteraction(): String = stringResource(Res.string.app_shell_subpage_player_interaction)

@Composable
internal fun subPageTitlePlayer(): String = stringResource(Res.string.app_shell_subpage_player)

@Composable
internal fun subPageTitleDanmaku(): String = stringResource(Res.string.app_shell_subpage_danmaku)

@Composable
internal fun subPageTitleAbout(): String = stringResource(Res.string.app_shell_subpage_about)

@Composable
internal fun subPageTitleOpenSourceLicenses(): String = stringResource(Res.string.app_shell_subpage_open_source_licenses)

@Composable
internal fun subPageTitleIconManagement(mode: IconManagementMode): String = when (mode) {
    IconManagementMode.ManageOnly -> stringResource(Res.string.icon_management_title)
    is IconManagementMode.PickForServer -> stringResource(Res.string.icon_management_pick_title)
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
    back = stringResource(Res.string.app_shell_field_back),
    backToDetailsSource = stringResource(Res.string.app_shell_back_label_2),
    exitPlayer = stringResource(Res.string.app_shell_back_label_3),
    backToAbout = stringResource(Res.string.app_shell_back_to_about),
    backToLibrary = stringResource(Res.string.app_shell_field_back_to_library),
    missingServerForLibrary = stringResource(Res.string.app_shell_field_missing_server_for_library),
    missingServerForSearch = stringResource(Res.string.app_shell_field_missing_server_for_search),
    search = stringResource(Res.string.app_shell_nav_search),
    servers = stringResource(Res.string.app_shell_nav_servers),
    library = stringResource(Res.string.app_shell_nav_library),
    settings = stringResource(Res.string.app_shell_nav_settings),
    favorites = stringResource(Res.string.app_shell_field_favorites),
    aggregateFavorites = stringResource(Res.string.app_shell_field_aggregate_favorites),
    aggregateSearch = stringResource(Res.string.app_shell_field_aggregate_search),
    missingServerForFavorites = stringResource(Res.string.app_shell_field_missing_server_for_favorites),
    backToSettings = stringResource(Res.string.app_shell_field_back_to_settings),
    aggregateHistory = stringResource(Res.string.app_shell_field_aggregate_history),
    aggregationDisabled = stringResource(Res.string.app_shell_field_aggregation_disabled),
    sidebarRemoveFailedPrefix = stringResource(Res.string.app_shell_field_sidebar_remove_failed_prefix),
    sidebarReorderFailedPrefix = stringResource(Res.string.app_shell_field_sidebar_reorder_failed_prefix),
    settingsSaveFailed = stringResource(Res.string.app_shell_field_settings_save_failed),
    pageFailed = stringResource(Res.string.app_shell_field_page_failed),
    serverRequiresLoginTemplate = stringResource(Res.string.app_shell_field_server_requires_login_template),
    relogin = stringResource(Res.string.app_shell_field_relogin),
    syncFailedSummaryTemplate = stringResource(Res.string.app_shell_field_sync_failed_summary_template),
    syncBlockedServerTemplate = stringResource(Res.string.app_shell_field_sync_blocked_server_template),
    sync = stringResource(Res.string.app_shell_field_sync),
    view = stringResource(Res.string.app_shell_field_view),
    syncSheetClose = stringResource(Res.string.app_shell_field_sync_sheet_close),
    syncFailedTemplate = stringResource(Res.string.app_shell_field_sync_failed_template),
)

internal suspend fun resolveAppShellStrings(): AppShellStrings = AppShellStrings(
    back = getString(Res.string.app_shell_field_back),
    backToDetailsSource = getString(Res.string.app_shell_back_label_2),
    exitPlayer = getString(Res.string.app_shell_back_label_3),
    backToAbout = getString(Res.string.app_shell_back_to_about),
    backToLibrary = getString(Res.string.app_shell_field_back_to_library),
    missingServerForLibrary = getString(Res.string.app_shell_field_missing_server_for_library),
    missingServerForSearch = getString(Res.string.app_shell_field_missing_server_for_search),
    search = getString(Res.string.app_shell_nav_search),
    servers = getString(Res.string.app_shell_nav_servers),
    library = getString(Res.string.app_shell_nav_library),
    settings = getString(Res.string.app_shell_nav_settings),
    favorites = getString(Res.string.app_shell_field_favorites),
    aggregateFavorites = getString(Res.string.app_shell_field_aggregate_favorites),
    aggregateSearch = getString(Res.string.app_shell_field_aggregate_search),
    missingServerForFavorites = getString(Res.string.app_shell_field_missing_server_for_favorites),
    backToSettings = getString(Res.string.app_shell_field_back_to_settings),
    aggregateHistory = getString(Res.string.app_shell_field_aggregate_history),
    aggregationDisabled = getString(Res.string.app_shell_field_aggregation_disabled),
    sidebarRemoveFailedPrefix = getString(Res.string.app_shell_field_sidebar_remove_failed_prefix),
    sidebarReorderFailedPrefix = getString(Res.string.app_shell_field_sidebar_reorder_failed_prefix),
    settingsSaveFailed = getString(Res.string.app_shell_field_settings_save_failed),
    pageFailed = getString(Res.string.app_shell_field_page_failed),
    serverRequiresLoginTemplate = getString(Res.string.app_shell_field_server_requires_login_template),
    relogin = getString(Res.string.app_shell_field_relogin),
    syncFailedSummaryTemplate = getString(Res.string.app_shell_field_sync_failed_summary_template),
    syncBlockedServerTemplate = getString(Res.string.app_shell_field_sync_blocked_server_template),
    sync = getString(Res.string.app_shell_field_sync),
    view = getString(Res.string.app_shell_field_view),
    syncSheetClose = getString(Res.string.app_shell_field_sync_sheet_close),
    syncFailedTemplate = getString(Res.string.app_shell_field_sync_failed_template),
)
