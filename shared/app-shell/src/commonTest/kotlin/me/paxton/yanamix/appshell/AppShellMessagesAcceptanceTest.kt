package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * Business-level acceptance assertions for [AppShellStrings] message templates on `dev`.
 *
 * Exercises the existing module-internal [resolveAppShellStrings] entry point under the current
 * [AppLanguageSettings.lockedDisplayLanguage], covering 0/1/2 counts, positional argument
 * placement, and arguments containing `%` / format specifiers.
 */
class AppShellMessagesAcceptanceTest {

    @Test
    fun syncFailedSummaryAndSyncFailedCoverZeroOneTwoCounts() {
        val strings = resolveAppShellStrings()
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)

        assertEquals("有 0 条同步失败记录", strings.syncFailedSummary(0))
        assertEquals("有 1 条同步失败记录", strings.syncFailedSummary(1))
        assertEquals("有 2 条同步失败记录", strings.syncFailedSummary(2))

        assertEquals("0 项更改同步失败", strings.syncFailed(0))
        assertEquals("1 项更改同步失败", strings.syncFailed(1))
        assertEquals("2 项更改同步失败", strings.syncFailed(2))
    }

    @Test
    fun parameterizedMessagesPlaceArgumentsAndPreservePercentSigns() {
        val strings = resolveAppShellStrings()
        val detailWithPercent = "100% 超时 (%s / %d / %1\$s)"
        val serverNameWithPercent = "家庭影院 100% %s %1\$s"

        assertEquals(
            "无法从侧边栏移除服务器：$detailWithPercent",
            strings.sidebarRemoveFailed(detailWithPercent),
        )
        assertEquals(
            "无法保存侧边栏服务器顺序：$detailWithPercent",
            strings.sidebarReorderFailed(detailWithPercent),
        )
        assertEquals(
            "设置保存失败: $detailWithPercent",
            strings.settingsSaveFailed(detailWithPercent),
        )
        assertEquals(
            "页面发生错误: $detailWithPercent",
            strings.pageFailed(detailWithPercent),
        )
        assertEquals(
            "服务器“$serverNameWithPercent”已退出登录，请重新登录后继续。",
            strings.serverRequiresLogin(serverNameWithPercent),
        )
        assertEquals(
            "服务器“$serverNameWithPercent”因登录失效已暂停同步",
            strings.syncBlockedServer(serverNameWithPercent),
        )
    }
}
