package me.paxton.yanamix.appshell.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.GenreId
import me.paxton.yanamix.domain.media.GenreRef
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.server.ServerProfile

class AppNavigationStateTest {

    // 每个测试用独立作用域承载条目 Holder。注意 goBack() 会 launch 一个延迟释放协程（delay(400) 等 pop
    // 动画走完再 disposeEntry，见 db313377），故「出栈即释放」的断言必须推进虚拟时间才能观察；
    // 不观察该延迟的用例仍然用普通 SupervisorScope 即可（作用域在此不被取消也不影响纯内存断言）。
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
    fun aggregationSettingsPushesWithinSettingsTabAndReturnsToSettings() {
        val nav = newNav()

        nav.navigateTo(AppRoute.Settings)
        nav.navigateTo(AppRoute.AggregationSettings)

        assertEquals(NavTab.Settings, nav.activeTab.value)
        assertEquals(AppRoute.AggregationSettings, nav.currentRoute.value)
        assertEquals(listOf(AppRoute.Settings, AppRoute.AggregationSettings), nav.backStackFor(NavTab.Settings).toList())
        assertTrue(nav.goBack())
        assertEquals(AppRoute.Settings, nav.currentRoute.value)
    }

    @Test
    fun navigateToInTabSwitchesActiveTabAndPushesOntoTargetStack() {
        val nav = newNav()

        // 从搜索标签出发（活动标签 = Search）。
        nav.navigateTo(AppRoute.Search)
        assertEquals(NavTab.Search, nav.activeTab.value)

        // 搜索结果进入详情：切到媒体库标签，详情压入 Library 栈。
        nav.navigateToInTab(NavTab.Library, details())
        assertEquals(NavTab.Library, nav.activeTab.value)
        assertEquals(details(), nav.currentRoute.value)
        assertEquals(NavTransition.TabSwitch, nav.lastTransition.value)

        // 详情落在 Library 栈，不在 Search 栈；Search 栈原样保留在其 root。
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).toList())
        assertEquals(listOf<AppRoute>(AppRoute.Search), nav.backStackFor(NavTab.Search).toList())
    }

    @Test
    fun navigateToInTabAppendsOntoExistingTargetStack() {
        val nav = newNav()

        // 预先在媒体库栈里建立浏览栈：Library -> LibraryBrowse -> MediaList。
        nav.navigateTo(AppRoute.Library)
        val browse = AppRoute.LibraryBrowse(LibraryId("lib-1"), "库一")
        val list = AppRoute.MediaList(
            serverId = ServerId("server-1"),
            libraryId = LibraryId("lib-1"),
            title = "动作",
            filter = MediaListFilter.Genre(GenreRef(ServerId("server-1"), GenreId("g-1"), "动作")),
        )
        nav.navigateTo(browse)
        nav.navigateTo(list)

        // 切到搜索标签后，搜索结果进入详情：追加到既有媒体库栈顶，不清其浏览栈。
        nav.navigateTo(AppRoute.Search)
        nav.navigateToInTab(NavTab.Library, details())
        assertEquals(
            listOf(AppRoute.Library, browse, list, details()),
            nav.backStackFor(NavTab.Library).toList(),
        )

        // 返回回到用户之前的浏览页（MediaList），而非媒体库 root。
        assertTrue(nav.goBack())
        assertEquals(list, nav.currentRoute.value)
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
    fun clearingActiveServerClearsDependentStacksAndPlayerWithoutSelectingAnother() {
        val nav = newNav()
        nav.setActiveServer(server("server-1"))
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details(server = "server-1"))
        nav.navigateTo(AppRoute.Player(MediaRef(ServerId("server-1"), MediaId("media-1")), resume = false))

        nav.clearActiveServer()

        assertEquals(null, nav.activeServer.value)
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertEquals(listOf(AppRoute.Library), nav.backStackFor(NavTab.Library).toList())
        assertEquals(listOf(AppRoute.Favorites), nav.backStackFor(NavTab.Favorites).toList())
        assertEquals(listOf(AppRoute.Search), nav.backStackFor(NavTab.Search).toList())
        assertFalse(nav.canGoBack.value)
    }

    @Test
    fun updatingSameActiveServerLoginStateKeepsNavigationStack() {
        val nav = newNav()
        nav.setActiveServer(server("server-1").copy(loggedIn = true))
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details(server = "server-1"))

        nav.setActiveServer(server("server-1").copy(loggedIn = false))

        assertFalse(requireNotNull(nav.activeServer.value).loggedIn)
        assertEquals(details(server = "server-1"), nav.currentRoute.value)
        assertTrue(nav.canGoBack.value)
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
    @OptIn(ExperimentalCoroutinesApi::class)
    fun entryHolderScopeSurvivesPopTransitionThenIsCancelledAndRecreated() = runTest {
        // 出栈不是立即释放：goBack() 排出 delay(400) 后才 disposeEntry，等 pop 动画走完再销毁 Holder，
        // 否则正在滑出的页面状态会退回 Loading（db313377）。本用例用虚拟时间验证这个延迟窗口的
        // 两端——窗口内作用域仍活动、窗口到点后被取消，不真实 sleep、不改 400ms 契约。
        // Holder 作用域用 runTest 的 backgroundScope：测试结束自动清理，且不阻塞测试体收尾。
        val nav = AppNavigationState(holderScope = backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())

        val capturedScope = nav.entryHolder(details()) { scope -> scope }
        assertTrue(capturedScope.isActive)

        // 出栈后立刻：路由已回 Library，但 Holder 作用域仍活动（动画期间该条目继续渲染）。
        assertTrue(nav.goBack())
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertTrue(capturedScope.isActive)

        // 让延迟释放协程真正开始计时，并停在窗口最后一毫秒：作用域仍活动。
        runCurrent()
        advanceTimeBy(399)
        runCurrent()
        assertTrue(capturedScope.isActive)

        // 越过 400ms：该条目子作用域被取消，但不波及承载它的 app 级作用域。
        advanceTimeBy(1)
        runCurrent()
        assertFalse(capturedScope.isActive)
        assertTrue(backgroundScope.isActive)

        // 再次进入同一子页：旧 Holder 已随延迟释放移除，factory 重跑，得到全新实例与全新活动作用域。
        nav.navigateTo(details())
        val recreatedScope = nav.entryHolder(details()) { scope -> scope }
        assertNotSame(capturedScope, recreatedScope)
        assertTrue(recreatedScope.isActive)
    }
}
