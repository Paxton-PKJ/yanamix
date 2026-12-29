package me.paxton.yanamix.appshell.navigation

import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId

/** Exercise the App's adapter with real NavDisplay, entryProvider and default state decorators. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class AppNavigationEntryDesktopTest {
    private val details = AppRoute.Details(MediaRef(serverId, MediaId("media-a")))
    private val person = AppRoute.PersonDetails(PersonRef(serverId, PersonId("person-a"), "Person A"))

    @Test
    fun repeatedDetailsVisitsRestoreTheirOwnUiAndKeepLowerHolderAliveAfterPop() = runComposeUiTest {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val nav = AppNavigationState(scope)
        val probes = mutableMapOf<AppNavigationEntry, Probe>()
        val composed = mutableSetOf<AppNavigationEntry>()
        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details)
        val lower = nav.backStackFor(NavTab.Library).last()
        mainClock.autoAdvance = false
        try {
            setContent { NavigationHost(nav, probes, composed) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            val lowerHolder = probes.getValue(lower).holder
            runOnIdle { probes.getValue(lower).saved.value = 17 }
            runOnIdle { nav.navigateTo(person) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            runOnIdle { nav.navigateTo(details) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            val upper = nav.backStackFor(NavTab.Library).last()
            val upperHolder = probes.getValue(upper).holder
            assertNotSame(lowerHolder, upperHolder)
            assertEquals(0, probes.getValue(upper).saved.value)
            runOnIdle { probes.getValue(upper).saved.value = 29 }

            runOnIdle { nav.goBack() }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            // The actual outgoing NavDisplay composition keeps the same holder during exit.
            assertTrue(upper in composed)
            assertSame(upperHolder, probes.getValue(upper).holder)
            assertTrue(upperHolder.scope.isActive)
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            scheduler.runCurrent()
            scheduler.advanceTimeBy(400)
            scheduler.runCurrent()
            assertFalse(upperHolder.scope.isActive)
            assertTrue(lowerHolder.scope.isActive)

            runOnIdle { nav.goBack() }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            assertSame(lowerHolder, probes.getValue(lower).holder)
            assertEquals(17, probes.getValue(lower).saved.value)
            onNodeWithText("${lower.contentKey}:17").assertExists()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun quickReentryAndTabRestorationKeepVisitKeysAndRememberSaveableStateIndependent() = runComposeUiTest {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val nav = AppNavigationState(scope)
        val probes = mutableMapOf<AppNavigationEntry, Probe>()
        val composed = mutableSetOf<AppNavigationEntry>()
        nav.navigateTo(AppRoute.Library)
        val root = nav.backStackFor(NavTab.Library).first()
        mainClock.autoAdvance = false
        try {
            setContent { NavigationHost(nav, probes, composed) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            runOnIdle { probes.getValue(root).saved.value = 11 }
            runOnIdle { nav.navigateTo(details) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            val old = nav.backStackFor(NavTab.Library).last()
            val oldHolder = probes.getValue(old).holder
            runOnIdle { probes.getValue(old).saved.value = 23 }
            runOnIdle { nav.goBack() }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()
            runOnIdle { nav.navigateTo(details) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            val fresh = nav.backStackFor(NavTab.Library).last()
            val freshHolder = probes.getValue(fresh).holder
            assertNotSame(oldHolder, freshHolder)
            assertEquals(0, probes.getValue(fresh).saved.value)
            runOnIdle { probes.getValue(fresh).saved.value = 37 }
            scheduler.runCurrent()
            scheduler.advanceTimeBy(400)
            scheduler.runCurrent()
            assertFalse(oldHolder.scope.isActive)
            assertTrue(freshHolder.scope.isActive)

            // Like App.kt, dispose the whole tab NavDisplay, retaining it in a tab state slot.
            runOnIdle { nav.navigateTo(AppRoute.Settings) }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertFalse(fresh in composed)
            runOnIdle { nav.navigateTo(AppRoute.Library) }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            assertSame(fresh, nav.backStackFor(NavTab.Library).last())
            assertSame(freshHolder, probes.getValue(fresh).holder)
            onNodeWithText("${fresh.contentKey}:37").assertExists()
            runOnIdle { nav.goBack() }
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            assertSame(root, nav.currentEntry.value)
            onNodeWithText("${root.contentKey}:11").assertExists()
        } finally {
            scope.cancel()
        }
    }

    @Composable
    private fun NavigationHost(
        nav: AppNavigationState,
        probes: MutableMap<AppNavigationEntry, Probe>,
        composed: MutableSet<AppNavigationEntry>,
    ) {
        val tab by nav.activeTab.collectAsState()
        val tabs = rememberSaveableStateHolder()
        val routes = entryProvider<AppRoute> {
            entry<AppRoute.Library> { EntryContent(nav, probes, composed) }
            entry<AppRoute.Settings> { EntryContent(nav, probes, composed) }
            entry<AppRoute.Details> { EntryContent(nav, probes, composed) }
            entry<AppRoute.PersonDetails> { EntryContent(nav, probes, composed) }
        }
        tab?.let { active ->
            tabs.SaveableStateProvider(active) {
                NavDisplay(
                    backStack = nav.backStackFor(active),
                    onBack = { nav.goBack() },
                    entryProvider = { appNavigationEntry(it, routes) },
                    transitionSpec = {
                        slideInHorizontally { it } togetherWith slideOutHorizontally { -it }
                    },
                    popTransitionSpec = {
                        slideInHorizontally { -it } togetherWith slideOutHorizontally { it }
                    },
                )
            }
        }
    }

    @Composable
    private fun EntryContent(
        nav: AppNavigationState,
        probes: MutableMap<AppNavigationEntry, Probe>,
        composed: MutableSet<AppNavigationEntry>,
    ) {
        val entry = LocalAppNavigationEntry.current
        val holder = nav.entryHolder(entry) { Holder(it) }
        val saved = rememberSaveable { mutableStateOf(0) }
        SideEffect { probes[entry] = Probe(holder, saved) }
        DisposableEffect(entry) {
            composed += entry
            onDispose { composed -= entry }
        }
        Text("${entry.contentKey}:${saved.value}")
    }

    private class Holder(val scope: CoroutineScope)
    private class Probe(val holder: Holder, val saved: MutableState<Int>)

    private companion object {
        val serverId = ServerId("server-1")
    }
}
