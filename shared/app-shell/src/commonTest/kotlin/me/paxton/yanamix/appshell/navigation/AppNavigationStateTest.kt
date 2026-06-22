package me.paxton.yanamix.appshell.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId

class AppNavigationStateTest {

    @Test
    fun backAvailabilityTracksPushAndPopRoutes() {
        val nav = AppNavigationState()
        val details = AppRoute.Details(MediaRef(ServerId("server-1"), MediaId("media-1")))

        nav.navigateTo(AppRoute.Library)
        assertFalse(nav.canGoBack.value)

        nav.navigateTo(details)
        assertTrue(nav.canGoBack.value)

        assertTrue(nav.goBack())
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertFalse(nav.canGoBack.value)
    }

    @Test
    fun topLevelNavigationClearsBackStackForSystemBack() {
        val nav = AppNavigationState()
        val details = AppRoute.Details(MediaRef(ServerId("server-1"), MediaId("media-1")))

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(details)
        nav.navigateTo(AppRoute.Settings)

        assertFalse(nav.canGoBack.value)
        assertFalse(nav.goBack())
        assertEquals(AppRoute.Settings, nav.currentRoute.value)
    }
}
