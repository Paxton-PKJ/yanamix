package me.paxton.yanamix.appshell.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile

class AppNavigationStateTest {

    // 每个测试用独立作用域承载条目 Holder；纯内存断言，不 launch 协程，普通 SupervisorScope 即可。
    private fun newNav() = AppNavigationState(holderScope = CoroutineScope(SupervisorJob()))

    private fun details(server: String = "server-1", media: String = "media-1") =
        AppRoute.Details(MediaRef(ServerId(server), MediaId(media)))

    private fun server(id: String) =
        ServerProfile(id = ServerId(id), name = id, baseUrl = "http://$id")

    @Test
    fun backAvailabilityTracksPushAndPopRoutes() {
        val nav = newNav()

        nav.navigateTo(AppRoute.Library)
        assertFalse(nav.canGoBack.value)

        nav.navigateTo(details())
        assertTrue(nav.canGoBack.value)

        assertTrue(nav.goBack())
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertFalse(nav.canGoBack.value)
    }

    @Test
    fun tabSwitchPreservesEachTabBackStack() {
        val nav = newNav()

        // Library 栈：Library -> Details
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        assertEquals(details(), nav.currentRoute.value)

        // 切到 Settings：不清 Library 栈，Settings 在自己的 root。
        nav.navigateTo(AppRoute.Settings)
        assertEquals(AppRoute.Settings, nav.currentRoute.value)
        assertFalse(nav.canGoBack.value)

        // 切回 Library：应回到离开时的栈顶（Details），无需从 root 重建。
        nav.navigateTo(AppRoute.Library)
        assertEquals(details(), nav.currentRoute.value)
        assertTrue(nav.canGoBack.value)
    }

    @Test
    fun backStackForExposesPerTabStackContents() {
        val nav = newNav()

        // 每个标签栈底恒为其 root：初始 4 条栈各含一个 root。
        assertEquals(listOf<AppRoute>(AppRoute.Library), nav.backStackFor(NavTab.Library).toList())
        assertEquals(listOf<AppRoute>(AppRoute.Settings), nav.backStackFor(NavTab.Settings).toList())

        // push 子页只作用于当前活动标签栈；其它标签栈原样保留。
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).toList())
        assertEquals(listOf<AppRoute>(AppRoute.Settings), nav.backStackFor(NavTab.Settings).toList())

        // 切标签不改任何栈；返回同一 SnapshotStateList 实例（壳层 NavDisplay 捕获的引用须保持有效）。
        val libStackBefore = nav.backStackFor(NavTab.Library)
        nav.navigateTo(AppRoute.Settings)
        assertSame(libStackBefore, nav.backStackFor(NavTab.Library))
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).toList())
    }

    @Test
    fun activeTabTracksTopLevelNavigation() {
        val nav = newNav()
        assertNull(nav.activeTab.value)

        nav.navigateTo(AppRoute.Library)
        assertEquals(NavTab.Library, nav.activeTab.value)

        nav.navigateTo(details())
        assertEquals(NavTab.Library, nav.activeTab.value)

        nav.navigateTo(AppRoute.Settings)
        assertEquals(NavTab.Settings, nav.activeTab.value)
    }

    @Test
    fun goBackStopsAtTabRootWithoutCrossingTabs() {
        val nav = newNav()

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        nav.navigateTo(AppRoute.Settings)

        // 在 Settings root：不跨标签回 Library，交还系统。
        assertFalse(nav.canGoBack.value)
        assertFalse(nav.goBack())
        assertEquals(AppRoute.Settings, nav.currentRoute.value)
    }

    @Test
    fun transitionKindReflectsNavigationSemantics() {
        val nav = newNav()

        // Splash -> 首个标签：一次性替换。
        nav.navigateTo(AppRoute.Library)
        assertEquals(NavTransition.Replace, nav.lastTransition.value)

        // 压入子页：Push。
        nav.navigateTo(details())
        assertEquals(NavTransition.Push, nav.lastTransition.value)

        // 栈内出栈：Pop。
        assertTrue(nav.goBack())
        assertEquals(NavTransition.Pop, nav.lastTransition.value)

        // 切换到另一标签：TabSwitch。
        nav.navigateTo(AppRoute.Settings)
        assertEquals(NavTransition.TabSwitch, nav.lastTransition.value)
    }

    @Test
    fun reselectingActiveTabKeepsItsStack() {
        val nav = newNav()

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())

        // 重选当前活动标签：保留栈现状，不 pop-to-root。
        nav.navigateTo(AppRoute.Library)
        assertEquals(details(), nav.currentRoute.value)
        assertEquals(NavTransition.None, nav.lastTransition.value)
    }

    @Test
    fun playerActsAsOverlayAboveTabStacks() {
        val nav = newNav()

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())

        val player = AppRoute.Player(MediaRef(ServerId("server-1"), MediaId("media-1")), resume = false)
        nav.navigateTo(player)
        assertEquals(player, nav.currentRoute.value)
        assertTrue(nav.canGoBack.value)

        // 退出播放：回到覆盖前的标签栈顶，标签栈未受影响。
        assertTrue(nav.goBack())
        assertEquals(details(), nav.currentRoute.value)
    }

    @Test
    fun switchingServerClearsServerDependentStacks() {
        val nav = newNav()
        nav.setActiveServer(server("server-1"))

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details(server = "server-1"))
        assertEquals(details(server = "server-1"), nav.currentRoute.value)

        // 换服务器：Library 栈回根（旧服务器详情对新服务器无效）。
        nav.setActiveServer(server("server-2"))
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertFalse(nav.canGoBack.value)
    }

    @Test
    fun sameServerReselectionKeepsStacks() {
        val nav = newNav()
        nav.setActiveServer(server("server-1"))

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details(server = "server-1"))

        // 重选同一服务器：不清栈。
        nav.setActiveServer(server("server-1"))
        assertEquals(details(server = "server-1"), nav.currentRoute.value)
        assertTrue(nav.canGoBack.value)
    }

    @Test
    fun entryHolderCachesInstanceForSameEntryKey() {
        val nav = newNav()
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())

        // 同一条目键重复取用返回同一实例：返回父页 / 重组不重跑 factory = 不重新加载（ADR-0033 D2-A）。
        var factoryCalls = 0
        val first = nav.entryHolder(details()) { factoryCalls++; Any() }
        val second = nav.entryHolder(details()) { factoryCalls++; Any() }
        assertSame(first, second)
        assertEquals(1, factoryCalls)
    }

    @Test
    fun entryHolderScopeCancelledOnPopAndRecreatedFresh() {
        val nav = newNav()
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())

        // Holder 分配独立子作用域；出栈时应取消该作用域 = 释放 Holder。
        val capturedScope = nav.entryHolder(details()) { scope -> scope }
        assertTrue(capturedScope.isActive)

        assertTrue(nav.goBack())
        assertFalse(capturedScope.isActive)

        // 再次进入同一子页：得到全新实例与全新活动作用域（旧 Holder 已随出栈释放）。
        nav.navigateTo(details())
        val recreatedScope = nav.entryHolder(details()) { scope -> scope }
        assertNotSame(capturedScope, recreatedScope)
        assertTrue(recreatedScope.isActive)
    }
}
