package me.paxton.yanamix.ui.foundation.i18n

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.app_shell_page_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_server_requires_login
import yanamix.shared.ui.foundation.generated.resources.app_shell_settings_save_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_sidebar_remove_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_sidebar_reorder_failed
import yanamix.shared.ui.foundation.generated.resources.app_shell_sync_blocked_server
import yanamix.shared.ui.foundation.generated.resources.danmaku_sources_summary
import yanamix.shared.ui.foundation.generated.resources.episode_count
import yanamix.shared.ui.foundation.generated.resources.icon_pack_occupied_by_servers
import yanamix.shared.ui.foundation.generated.resources.item_count
import yanamix.shared.ui.foundation.generated.resources.list_separator
import yanamix.shared.ui.foundation.generated.resources.log_entry_count
import yanamix.shared.ui.foundation.generated.resources.mpv_module_count
import yanamix.shared.ui.foundation.generated.resources.mpv_session_summary
import yanamix.shared.ui.foundation.generated.resources.pager_go_to_page
import yanamix.shared.ui.foundation.generated.resources.search_result_count
import yanamix.shared.ui.foundation.generated.resources.season_unplayed_episodes_count
import yanamix.shared.ui.foundation.generated.resources.server_alternate_lines_count
import yanamix.shared.ui.foundation.generated.resources.settings_cache_clear_failed
import yanamix.shared.ui.foundation.generated.resources.sync_center_retained_in_flight
import yanamix.shared.ui.foundation.generated.resources.sync_failed_changes_count
import yanamix.shared.ui.foundation.generated.resources.sync_failed_summary_count

@OptIn(ExperimentalTestApi::class)
class AppResourceStringsDesktopTest {

    @Test
    fun allPluralsResolveZeroOneAndTwoInEnglishAndSimplifiedChinese() = runTest {
        val cases = listOf(
            Triple(Res.plurals.sync_failed_summary_count, listOf("0 sync failures", "1 sync failure", "2 sync failures"), listOf("有 0 条同步失败记录", "有 1 条同步失败记录", "有 2 条同步失败记录")),
            Triple(Res.plurals.sync_failed_changes_count, listOf("0 changes failed to sync", "1 change failed to sync", "2 changes failed to sync"), listOf("0 项更改同步失败", "1 项更改同步失败", "2 项更改同步失败")),
            Triple(Res.plurals.item_count, listOf("0 items", "1 item", "2 items"), listOf("0 项", "1 项", "2 项")),
            Triple(Res.plurals.episode_count, listOf("0 episodes", "1 episode", "2 episodes"), listOf("0 集", "1 集", "2 集")),
            Triple(Res.plurals.search_result_count, listOf("0 results", "1 result", "2 results"), listOf("0 个结果", "1 个结果", "2 个结果")),
            Triple(Res.plurals.season_unplayed_episodes_count, listOf("0 episodes unwatched", "1 episode unwatched", "2 episodes unwatched"), listOf("剩余 0 集未观看", "剩余 1 集未观看", "剩余 2 集未观看")),
            Triple(Res.plurals.log_entry_count, listOf("0 logs", "1 log", "2 logs"), listOf("0 条", "1 条", "2 条")),
            Triple(Res.plurals.mpv_module_count, listOf("0 modules", "1 module", "2 modules"), listOf("0 模块", "1 模块", "2 模块")),
            Triple(Res.plurals.icon_pack_occupied_by_servers, listOf("This icon pack is used by 0 servers.", "This icon pack is used by 1 server.", "This icon pack is used by 2 servers."), listOf("该图标包正在被 0 个服务器使用。", "该图标包正在被 1 个服务器使用。", "该图标包正在被 2 个服务器使用。")),
            Triple(Res.plurals.server_alternate_lines_count, listOf("0 alternate lines", "1 alternate line", "2 alternate lines"), listOf("另有 0 条备选线路", "另有 1 条备选线路", "另有 2 条备选线路")),
        )

        for ((res, expectedEn, expectedZh) in cases) {
            listOf(0, 1, 2).forEachIndexed { index, count ->
                assertEquals(expectedEn[index], getAppPluralString(res, count, count, language = AppDisplayLanguage.English))
                assertEquals(expectedZh[index], getAppPluralString(res, count, count, language = AppDisplayLanguage.SimplifiedChinese))
            }
        }

        // Two-argument plurals
        assertEquals("0 sources · 0 enabled", getAppPluralString(Res.plurals.danmaku_sources_summary, 0, 0, 0, language = AppDisplayLanguage.English))
        assertEquals("1 source · 1 enabled", getAppPluralString(Res.plurals.danmaku_sources_summary, 1, 1, 1, language = AppDisplayLanguage.English))
        assertEquals("2 sources · 1 enabled", getAppPluralString(Res.plurals.danmaku_sources_summary, 2, 2, 1, language = AppDisplayLanguage.English))
        assertEquals("0 个源 · 0 个启用", getAppPluralString(Res.plurals.danmaku_sources_summary, 0, 0, 0, language = AppDisplayLanguage.SimplifiedChinese))
        assertEquals("1 个源 · 1 个启用", getAppPluralString(Res.plurals.danmaku_sources_summary, 1, 1, 1, language = AppDisplayLanguage.SimplifiedChinese))
        assertEquals("2 个源 · 1 个启用", getAppPluralString(Res.plurals.danmaku_sources_summary, 2, 2, 1, language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("0 items Sending, will not be cleared", getAppPluralString(Res.plurals.sync_center_retained_in_flight, 0, 0, "Sending", language = AppDisplayLanguage.English))
        assertEquals("1 item Sending, will not be cleared", getAppPluralString(Res.plurals.sync_center_retained_in_flight, 1, 1, "Sending", language = AppDisplayLanguage.English))
        assertEquals("2 items Sending, will not be cleared", getAppPluralString(Res.plurals.sync_center_retained_in_flight, 2, 2, "Sending", language = AppDisplayLanguage.English))
        assertEquals("0 项正在发送，不会被清除", getAppPluralString(Res.plurals.sync_center_retained_in_flight, 0, 0, "正在发送", language = AppDisplayLanguage.SimplifiedChinese))
        assertEquals("1 项正在发送，不会被清除", getAppPluralString(Res.plurals.sync_center_retained_in_flight, 1, 1, "正在发送", language = AppDisplayLanguage.SimplifiedChinese))
        assertEquals("2 项正在发送，不会被清除", getAppPluralString(Res.plurals.sync_center_retained_in_flight, 2, 2, "正在发送", language = AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun positionalTemplatesAndListSeparatorResolveInBothLocales() = runTest {
        assertEquals(", ", getAppString(Res.string.list_separator, language = AppDisplayLanguage.English))
        assertEquals("、", getAppString(Res.string.list_separator, language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Go to page 3", getAppString(Res.string.pager_go_to_page, 3, language = AppDisplayLanguage.English))
        assertEquals("跳到第3页", getAppString(Res.string.pager_go_to_page, 3, language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Failed to clear cache: IO error", getAppString(Res.string.settings_cache_clear_failed, "IO error", language = AppDisplayLanguage.English))
        assertEquals("缓存清理失败：IO error", getAppString(Res.string.settings_cache_clear_failed, "IO error", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Could not remove the server from the sidebar: err", getAppString(Res.string.app_shell_sidebar_remove_failed, "err", language = AppDisplayLanguage.English))
        assertEquals("无法从侧边栏移除服务器：err", getAppString(Res.string.app_shell_sidebar_remove_failed, "err", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Could not save the sidebar server order: err", getAppString(Res.string.app_shell_sidebar_reorder_failed, "err", language = AppDisplayLanguage.English))
        assertEquals("无法保存侧边栏服务器顺序：err", getAppString(Res.string.app_shell_sidebar_reorder_failed, "err", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Failed to save settings: err", getAppString(Res.string.app_shell_settings_save_failed, "err", language = AppDisplayLanguage.English))
        assertEquals("设置保存失败: err", getAppString(Res.string.app_shell_settings_save_failed, "err", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("A page failed: boom", getAppString(Res.string.app_shell_page_failed, "boom", language = AppDisplayLanguage.English))
        assertEquals("页面发生错误: boom", getAppString(Res.string.app_shell_page_failed, "boom", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Server “Home” is signed out. Sign in again to continue.", getAppString(Res.string.app_shell_server_requires_login, "Home", language = AppDisplayLanguage.English))
        assertEquals("服务器“Home”已退出登录，请重新登录后继续。", getAppString(Res.string.app_shell_server_requires_login, "Home", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("Server “Home” is paused because its login expired", getAppString(Res.string.app_shell_sync_blocked_server, "Home", language = AppDisplayLanguage.English))
        assertEquals("服务器“Home”因登录失效已暂停同步", getAppString(Res.string.app_shell_sync_blocked_server, "Home", language = AppDisplayLanguage.SimplifiedChinese))

        assertEquals("1 module · 1 log", getAppString(Res.string.mpv_session_summary, "1 module", "1 log", language = AppDisplayLanguage.English))
        assertEquals("1 模块 · 1 条", getAppString(Res.string.mpv_session_summary, "1 模块", "1 条", language = AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun composableHelpersRespectProvidedDisplayLanguage() = runComposeUiTest {
        var enItemOne = ""
        var enItemTwo = ""
        var zhItemOne = ""
        var enSep = ""
        var zhSep = ""

        setContent {
            ProvideAppDisplayLanguage(AppDisplayLanguage.English) {
                enItemOne = appPluralStringResource(Res.plurals.item_count, 1, 1)
                enItemTwo = appPluralStringResource(Res.plurals.item_count, 2, 2)
                enSep = appStringResource(Res.string.list_separator)
            }
            ProvideAppDisplayLanguage(AppDisplayLanguage.SimplifiedChinese) {
                zhItemOne = appPluralStringResource(Res.plurals.item_count, 1, 1)
                zhSep = appStringResource(Res.string.list_separator)
            }
        }

        waitForIdle()
        assertEquals("1 item", enItemOne)
        assertEquals("2 items", enItemTwo)
        assertEquals("1 项", zhItemOne)
        assertEquals(", ", enSep)
        assertEquals("、", zhSep)
    }
}
