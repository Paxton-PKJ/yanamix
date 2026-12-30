package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

class AppShellMessagesResourceTest {

    @Test
    fun syncFailurePluralsFormatZeroOneAndTwoAcrossLocales() = runTest {
        assertEquals("0 sync failures", formatSyncFailedSummary(0, AppDisplayLanguage.English))
        assertEquals("1 sync failure", formatSyncFailedSummary(1, AppDisplayLanguage.English))
        assertEquals("2 sync failures", formatSyncFailedSummary(2, AppDisplayLanguage.English))

        assertEquals("有 0 条同步失败记录", formatSyncFailedSummary(0, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("有 1 条同步失败记录", formatSyncFailedSummary(1, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("有 2 条同步失败记录", formatSyncFailedSummary(2, AppDisplayLanguage.SimplifiedChinese))

        assertEquals("0 changes failed to sync", formatSyncFailed(0, AppDisplayLanguage.English))
        assertEquals("1 change failed to sync", formatSyncFailed(1, AppDisplayLanguage.English))
        assertEquals("2 changes failed to sync", formatSyncFailed(2, AppDisplayLanguage.English))

        assertEquals("0 项更改同步失败", formatSyncFailed(0, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("1 项更改同步失败", formatSyncFailed(1, AppDisplayLanguage.SimplifiedChinese))
        assertEquals("2 项更改同步失败", formatSyncFailed(2, AppDisplayLanguage.SimplifiedChinese))
    }

    @Test
    fun positionalTemplatesFormatCorrectlyAcrossLocales() = runTest {
        assertEquals(
            "Could not remove the server from the sidebar: disk full",
            formatSidebarRemoveFailed("disk full", AppDisplayLanguage.English),
        )
        assertEquals(
            "无法从侧边栏移除服务器：disk full",
            formatSidebarRemoveFailed("disk full", AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Could not save the sidebar server order: disk full",
            formatSidebarReorderFailed("disk full", AppDisplayLanguage.English),
        )
        assertEquals(
            "无法保存侧边栏服务器顺序：disk full",
            formatSidebarReorderFailed("disk full", AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Failed to save settings: timeout",
            formatSettingsSaveFailed("timeout", AppDisplayLanguage.English),
        )
        assertEquals(
            "设置保存失败: timeout",
            formatSettingsSaveFailed("timeout", AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "A page failed: crash",
            formatPageFailed("crash", AppDisplayLanguage.English),
        )
        assertEquals(
            "页面发生错误: crash",
            formatPageFailed("crash", AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Server “Home” is signed out. Sign in again to continue.",
            formatServerRequiresLogin("Home", AppDisplayLanguage.English),
        )
        assertEquals(
            "服务器“Home”已退出登录，请重新登录后继续。",
            formatServerRequiresLogin("Home", AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Server “Home” is paused because its login expired",
            formatSyncBlockedServer("Home", AppDisplayLanguage.English),
        )
        assertEquals(
            "服务器“Home”因登录失效已暂停同步",
            formatSyncBlockedServer("Home", AppDisplayLanguage.SimplifiedChinese),
        )
    }
}
