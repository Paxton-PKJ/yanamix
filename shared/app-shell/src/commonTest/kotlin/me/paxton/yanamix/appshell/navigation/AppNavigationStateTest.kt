package me.paxton.yanamix.appshell.navigation

import androidx.navigation3.runtime.NavEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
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
        assertEquals(listOf<AppRoute>(AppRoute.Library), nav.backStackFor(NavTab.Library).map { it.route })
        assertEquals(listOf<AppRoute>(AppRoute.Settings), nav.backStackFor(NavTab.Settings).map { it.route })

        // push 子页只作用于当前活动标签栈；其它标签栈原样保留。
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).map { it.route })
        assertEquals(listOf<AppRoute>(AppRoute.Settings), nav.backStackFor(NavTab.Settings).map { it.route })

        // 切标签不改任何栈；返回同一 SnapshotStateList 实例（壳层 NavDisplay 捕获的引用须保持有效）。
        val libStackBefore = nav.backStackFor(NavTab.Library)
        nav.navigateTo(AppRoute.Settings)
        assertSame(libStackBefore, nav.backStackFor(NavTab.Library))
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).map { it.route })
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
        assertEquals(listOf(AppRoute.Settings, AppRoute.AggregationSettings), nav.backStackFor(NavTab.Settings).map { it.route })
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
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).map { it.route })
        assertEquals(listOf<AppRoute>(AppRoute.Search), nav.backStackFor(NavTab.Search).map { it.route })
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
            nav.backStackFor(NavTab.Library).map { it.route },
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
        assertEquals(listOf(AppRoute.Library), nav.backStackFor(NavTab.Library).map { it.route })
        assertEquals(listOf(AppRoute.Favorites), nav.backStackFor(NavTab.Favorites).map { it.route })
        assertEquals(listOf(AppRoute.Search), nav.backStackFor(NavTab.Search).map { it.route })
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
        val entry = nav.backStackFor(NavTab.Library).last()
        val first = nav.entryHolder(entry) { factoryCalls++; Any() }
        val second = nav.entryHolder(entry) { factoryCalls++; Any() }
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

        val entry = nav.backStackFor(NavTab.Library).last()
        val capturedScope = nav.entryHolder(entry) { scope -> scope }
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
        val recreatedScope = nav.entryHolder(nav.backStackFor(NavTab.Library).last()) { scope -> scope }
        assertNotSame(capturedScope, recreatedScope)
        assertTrue(recreatedScope.isActive)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun repeatedDetailsVisitsHaveIndependentHoldersAndPopKeepsLowerVisitAlive() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val lower = nav.backStackFor(NavTab.Library).last()
        val lowerScope = nav.entryHolder(lower) { it }
        nav.navigateTo(AppRoute.PersonDetails(PersonRef(ServerId("server-1"), PersonId("person-1"), "Person One")))
        nav.navigateTo(details())
        val upper = nav.backStackFor(NavTab.Library).last()
        val upperScope = nav.entryHolder(upper) { it }

        assertEquals(lower.route, upper.route)
        assertNotSame(lower, upper)
        assertTrue(lower.contentKey != upper.contentKey)
        assertNotSame(lowerScope, upperScope)
        nav.goBack()
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        assertFalse(upperScope.isActive)
        assertTrue(lowerScope.isActive)
        nav.goBack()
        assertSame(lower, nav.currentEntry.value)
        assertSame(lowerScope, nav.entryHolder<CoroutineScope>(lower) { error("Lower visit must survive") })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reenteringEqualRouteDuringExitDoesNotReuseOrCancelNewVisit() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val departing = nav.backStackFor(NavTab.Library).last()
        val departingScope = nav.entryHolder(departing) { it }
        nav.goBack()
        nav.navigateTo(details())
        val incoming = nav.backStackFor(NavTab.Library).last()
        val incomingScope = nav.entryHolder(incoming) { it }
        assertNotSame(departingScope, incomingScope)
        // NavDisplay can still compose the departing visit while the new visit is entering.
        assertSame(departingScope, nav.entryHolder<CoroutineScope>(departing) { error("Exit holder must be retained") })
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        assertFalse(departingScope.isActive)
        assertTrue(incomingScope.isActive)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun replacingEqualRouteCreatesNewVisitAndRetainsDepartingHolderForExit() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val before = nav.backStackFor(NavTab.Library).last()
        val beforeScope = nav.entryHolder(before) { it }
        nav.replaceCurrent(details())
        val after = nav.backStackFor(NavTab.Library).last()
        val afterScope = nav.entryHolder(after) { it }
        assertNotSame(before, after)
        assertNotSame(beforeScope, afterScope)
        assertEquals(listOf(AppRoute.Library, details()), nav.backStackFor(NavTab.Library).map { it.route })
        assertTrue(beforeScope.isActive)
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        assertFalse(beforeScope.isActive)
        assertTrue(afterScope.isActive)
        assertTrue(nav.goBack())
        assertEquals(AppRoute.Library, nav.currentRoute.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun clearingBackgroundTabsRetiresOnlyTheirVisitsAndKeepsRootIdentities() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.setActiveServer(server("server-1"))
        val roots = NavTab.entries.associateWith { nav.backStackFor(it).first() }
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val libraryVisit = nav.backStackFor(NavTab.Library).last()
        val libraryScope = nav.entryHolder(libraryVisit) { it }
        nav.navigateTo(AppRoute.Settings)
        nav.navigateTo(details())
        val settingsVisit = nav.backStackFor(NavTab.Settings).last()
        val settingsScope = nav.entryHolder(settingsVisit) { it }
        nav.setActiveServer(server("server-2"))
        assertSame(settingsVisit, nav.currentEntry.value)
        assertEquals(listOf(AppRoute.Library), nav.backStackFor(NavTab.Library).map { it.route })
        NavTab.entries.forEach { assertSame(roots.getValue(it), nav.backStackFor(it).first()) }
        assertTrue(libraryScope.isActive)
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        assertFalse(libraryScope.isActive)
        assertTrue(settingsScope.isActive)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun clearingAggregateHistoryDoesNotDisposeEqualVisitInAnotherTab() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val libraryScope = nav.entryHolder(nav.backStackFor(NavTab.Library).last()) { it }
        nav.navigateToInTab(NavTab.AggregateHistory, details())
        val aggregateScope = nav.entryHolder(nav.backStackFor(NavTab.AggregateHistory).last()) { it }
        nav.clearAggregateHistory()
        assertEquals(NavTab.Library, nav.activeTab.value)
        assertEquals(details(), nav.currentRoute.value)
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        assertFalse(aggregateScope.isActive)
        assertTrue(libraryScope.isActive)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun deletingActiveServerRetiresEveryDependentVisitIncludingBackgroundTabs() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.setActiveServer(server("server-1"))
        val dependentTabs = listOf(NavTab.Library, NavTab.Favorites, NavTab.Search)
        val scopes = dependentTabs.map { tab ->
            nav.navigateToInTab(tab, details())
            nav.entryHolder(nav.backStackFor(tab).last()) { it }
        }
        nav.navigateTo(AppRoute.Settings)
        nav.clearActiveServer()
        dependentTabs.forEach { tab ->
            assertEquals(listOf(tab.rootRoute), nav.backStackFor(tab).map { it.route })
        }
        assertEquals(NavTab.Settings, nav.activeTab.value)
        assertTrue(scopes.all { it.isActive })
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        assertTrue(scopes.none { it.isActive })
        assertTrue(backgroundScope.isActive)
    }

    @Test
    fun entryAdapterKeepsDefaultRootSaveKeyAndMetadataButSeparatesEqualChildKeys() {
        val nav = newNav()
        val metadata = mapOf("entry-metadata" to Any())
        val provider: (AppRoute) -> NavEntry<AppRoute> = { route ->
            NavEntry(route, metadata = metadata) { }
        }
        val root = nav.backStackFor(NavTab.Library).first()
        val adaptedRoot = appNavigationEntry(root, provider)
        assertEquals(provider(AppRoute.Library).contentKey, adaptedRoot.contentKey)
        assertSame(metadata, adaptedRoot.metadata)

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val first = nav.backStackFor(NavTab.Library).last()
        nav.navigateTo(details())
        val second = nav.backStackFor(NavTab.Library).last()
        val adaptedFirst = appNavigationEntry(first, provider)
        val adaptedSecond = appNavigationEntry(second, provider)
        assertEquals(first.contentKey, adaptedFirst.contentKey)
        assertEquals(second.contentKey, adaptedSecond.contentKey)
        assertTrue(adaptedFirst.contentKey is String)
        assertTrue(adaptedFirst.contentKey != adaptedSecond.contentKey)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun entryHolderCancelsScopeAndLeavesTableCleanWhenFactoryThrows() = runTest {
        val nav = AppNavigationState(holderScope = backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val existingEntry = nav.backStackFor(NavTab.Library).last()
        val existingScope = nav.entryHolder(existingEntry) { it }

        nav.navigateTo(AppRoute.LogViewer)
        val failingEntry = nav.backStackFor(NavTab.Library).last()
        var failedScope: CoroutineScope? = null
        var launchedChild: Job? = null
        val expectedError = IllegalStateException("LogStorage not available")

        val thrown = assertFailsWith<IllegalStateException> {
            nav.entryHolder(failingEntry) { scope ->
                failedScope = scope
                launchedChild = scope.launch { awaitCancellation() }
                throw expectedError
            }
        }
        runCurrent()

        assertSame(expectedError, thrown)
        assertFalse(assertNotNull(failedScope).isActive)
        assertTrue(assertNotNull(launchedChild).isCancelled)
        assertTrue(backgroundScope.isActive)
        assertTrue(existingScope.isActive)

        var retryCalls = 0
        val recoveredScope = nav.entryHolder(failingEntry) { scope ->
            retryCalls++
            scope
        }
        assertEquals(1, retryCalls)
        assertNotSame(failedScope, recoveredScope)
        assertTrue(recoveredScope.isActive)
        assertSame(recoveredScope, nav.entryHolder<CoroutineScope>(failingEntry) { error("Recovered holder must be cached") })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun entryHolderCancelsScopeAndLeavesTableCleanWhenFactoryThrowsCancellationException() = runTest {
        val nav = AppNavigationState(holderScope = backgroundScope)
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details())
        val existingEntry = nav.backStackFor(NavTab.Library).last()
        val existingScope = nav.entryHolder(existingEntry) { it }

        nav.navigateTo(AppRoute.LogViewer)
        val failingEntry = nav.backStackFor(NavTab.Library).last()
        var failedScope: CoroutineScope? = null
        var launchedChild: Job? = null
        val expectedError = CancellationException("factory aborted")

        val thrown = assertFailsWith<CancellationException> {
            nav.entryHolder(failingEntry) { scope ->
                failedScope = scope
                launchedChild = scope.launch { awaitCancellation() }
                throw expectedError
            }
        }
        runCurrent()

        assertSame(expectedError, thrown)
        assertFalse(assertNotNull(failedScope).isActive)
        assertTrue(assertNotNull(launchedChild).isCancelled)
        assertTrue(backgroundScope.isActive)
        assertTrue(existingScope.isActive)

        val recoveredScope = nav.entryHolder(failingEntry) { scope -> scope }
        assertNotSame(failedScope, recoveredScope)
        assertTrue(recoveredScope.isActive)
    }
}
