package me.paxton.yanamix.appshell

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 播放页锁定对 app-shell 外层 chrome 的可见性策略与客户区几何：锁定后导航骨架、窗口标题栏、snackbar、
 * 返回浮层、应用弹窗**一律**不呈现，且顶部内嵌归零（不留标题栏让位）。这是 App.kt 实际读取的那份策略
 * （不是测试里另写的等价判断）。
 */
class PlayerPageShellChromeTest {

    private val titleBarInset = 48.dp

    @Test
    fun lockedPlayerHidesEveryShellChromeAndZeroesTheTopInset() {
        val chrome = playerPageShellChrome(
            locked = true,
            fullscreenActive = false,
            hasActiveTab = true,
            windowContentTopPadding = titleBarInset,
        )

        assertFalse(chrome.navigation, "锁定时导航骨架必须隐藏")
        assertFalse(chrome.windowTitleBar, "锁定时窗口标题栏（含让位空白）必须隐藏")
        assertFalse(chrome.snackbar, "锁定时 snackbar 必须隐藏")
        assertFalse(chrome.pageBackButton, "锁定时窗口态返回浮层必须隐藏")
        assertFalse(chrome.appDialog, "锁定时 login / sync 等应用弹窗必须隐藏")
        assertEquals(0.dp, chrome.contentTopInset, "锁定时顶部内嵌必须归零，画面铺满客户区")
    }

    @Test
    fun unlockedWindowedPlayerShowsEveryShellChromeAndKeepsTheTopInset() {
        val chrome = playerPageShellChrome(
            locked = false,
            fullscreenActive = false,
            hasActiveTab = true,
            windowContentTopPadding = titleBarInset,
        )

        assertTrue(chrome.navigation)
        assertTrue(chrome.windowTitleBar)
        assertTrue(chrome.snackbar)
        assertTrue(chrome.pageBackButton)
        assertTrue(chrome.appDialog)
        assertEquals(titleBarInset, chrome.contentTopInset, "解锁时必须还原标题栏让位")
    }

    @Test
    fun fullscreenKeepsHidingTheFullscreenSensitiveChromeButKeepsSnackbar() {
        // 全屏既有行为不变：导航 / 标题栏 / 返回浮层隐藏；snackbar 与弹窗不受全屏影响（仅锁定影响）。
        val chrome = playerPageShellChrome(
            locked = false,
            fullscreenActive = true,
            hasActiveTab = true,
            windowContentTopPadding = titleBarInset,
        )

        assertFalse(chrome.navigation)
        assertFalse(chrome.windowTitleBar)
        assertFalse(chrome.pageBackButton)
        assertTrue(chrome.snackbar)
        assertTrue(chrome.appDialog)
    }

    @Test
    fun splashWithoutAnActiveTabHidesNavigationRegardlessOfLock() {
        val chrome = playerPageShellChrome(
            locked = false,
            fullscreenActive = false,
            hasActiveTab = false,
            windowContentTopPadding = titleBarInset,
        )

        assertFalse(chrome.navigation)
        assertTrue(chrome.snackbar)
    }
}
