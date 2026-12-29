package me.paxton.yanamix.appshell.navigation

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

class RepeatedVisitLifetimeTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun overlappingReturnsDisposeOnlyTheDepartingVisits() = runTest {
        val nav = AppNavigationState(backgroundScope)
        nav.navigateTo(AppRoute.Library)
        val details = AppRoute.Details(MediaRef(ServerId("server"), MediaId("episode")))
        fun open() = run {
            nav.navigateTo(details)
            nav.entryHolder(nav.backStackFor(NavTab.Library).last()) { it }
        }
        val first = open()
        assertTrue(nav.goBack())
        advanceTimeBy(200)
        val second = open()
        assertNotSame(first, second)
        assertTrue(nav.goBack())
        val third = open()
        advanceTimeBy(200)
        runCurrent()
        assertFalse(first.isActive)
        assertTrue(second.isActive)
        assertTrue(third.isActive)
        advanceTimeBy(200)
        runCurrent()
        assertFalse(second.isActive)
        assertTrue(third.isActive)
    }
}
