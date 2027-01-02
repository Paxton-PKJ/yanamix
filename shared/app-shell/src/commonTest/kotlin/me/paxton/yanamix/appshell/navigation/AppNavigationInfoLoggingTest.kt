package me.paxton.yanamix.appshell.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

class AppNavigationInfoLoggingTest {

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<RecordedLog>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += RecordedLog(level, tag, message, context)
        }
    }

    @Test
    fun navigationTransitionsEmitInfoLogsAndSuppressNoOps() {
        val logger = RecordingLogger()
        val nav = AppNavigationState(holderScope = CoroutineScope(SupervisorJob()), logger = logger)

        nav.navigateTo(AppRoute.Library)
        nav.navigateTo(AppRoute.Library) // no-op re-selection: should not log
        nav.navigateTo(AppRoute.Details(MediaRef(ServerId("srv-1"), MediaId("secret-media-id"))))
        nav.navigateTo(AppRoute.Settings)
        nav.navigateTo(AppRoute.Player(MediaRef(ServerId("srv-1"), MediaId("secret-media-id"))))
        assertTrue(nav.goBack()) // close player overlay
        nav.navigateTo(AppRoute.Library)
        assertTrue(nav.goBack()) // pop Details -> Library
        assertFalse(nav.goBack()) // at root: should not log

        val server = ServerProfile(id = ServerId("srv-1"), name = "Home", baseUrl = "https://home.example")
        nav.setActiveServer(server)
        nav.setActiveServer(server) // same server: should not log
        nav.clearActiveServer()
        nav.clearActiveServer() // already null: should not log

        val infos = logger.entries.filter { it.level == LogLevel.Info }
        val ops = infos.mapNotNull { it.context?.operation }
        assertEquals(
            listOf(
                "nav_replace",
                "nav_push",
                "nav_tab_switch",
                "nav_player_open",
                "nav_player_close",
                "nav_tab_switch",
                "nav_pop",
                "nav_active_server_changed",
                "nav_active_server_cleared",
            ),
            ops,
        )

        val pushEntry = infos[1]
        assertEquals("Library", pushEntry.context?.extras?.get(LogContext.EXTRA_NAV_FROM))
        assertEquals("Details", pushEntry.context?.extras?.get(LogContext.EXTRA_NAV_TO))
        assertEquals("Push", pushEntry.context?.extras?.get(LogContext.EXTRA_NAV_TRANSITION))
        assertEquals("Library", pushEntry.context?.extras?.get(LogContext.EXTRA_NAV_TAB))

        val allLoggedText = infos.joinToString("\n") { it.message + " " + it.context?.extras.orEmpty() }
        assertFalse(allLoggedText.contains("secret-media-id"), "Navigation logs must use route names only")
    }
}
