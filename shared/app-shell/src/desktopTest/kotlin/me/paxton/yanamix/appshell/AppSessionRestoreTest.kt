package me.paxton.yanamix.appshell

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.disk.DiskCache
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.image.AppImageRuntime
import me.paxton.yanamix.appshell.image.AppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.currentPageScope

@OptIn(ExperimentalTestApi::class)
class AppSessionRestoreTest {
    private data class CurrentUserCall(
        val serverId: ServerId,
        val pageScope: String?,
    )

    @Test
    fun coldStartIntoLibraryRestoresActiveServerSessionWithSessionRestorePageScope() = runDesktopComposeUiTest {
        val activeServer = ServerProfile(
            id = ServerId("srv-active"),
            name = "Active Emby",
            baseUrl = "https://active.example.com",
            loggedIn = true,
        )
        val currentUserCalls = mutableListOf<CurrentUserCall>()
        val serversCalls = mutableListOf<String?>()
        val serverRepo = object : ServerRepository by FakeServerRepository() {
            override suspend fun activeServer(): DomainResult<ServerProfile?> =
                DomainResult.Success(activeServer)

            override suspend fun servers(): DomainResult<List<ServerProfile>> {
                serversCalls += currentPageScope()
                return DomainResult.Success(listOf(activeServer))
            }

            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                currentUserCalls += CurrentUserCall(serverId, currentPageScope())
                return DomainResult.Success(null)
            }
        }
        val navRef = AtomicReference<AppNavigationState>()

        setContent {
            val scope = rememberCoroutineScope()
            val nav = remember(scope) { AppNavigationState(scope).also(navRef::set) }
            val activeServerState by nav.activeServer.collectAsState()
            val runtimeOwner = remember(scope) {
                AppImageRuntimeOwner(scope, Dispatchers.Unconfined) {
                    object : AppImageRuntime {
                        override val imageLoader: ImageLoader get() = error("Unused")
                        override val diskCache: DiskCache get() = error("Unused")
                        override fun close() = Unit
                    }
                }.also { it.start() }
            }
            ObserveAppSessionRestore(
                serverRepo = serverRepo,
                activeServer = activeServerState,
                aggregationEnabled = false,
            )
            val settingsStore = remember { FakeSettingsStore() }
            val settingsRepository = remember(scope) { SettingsRepository(settingsStore, scope) }
            rememberAppStartupNavigation(
                nav = nav,
                settingsStore = settingsStore,
                settingsRepository = settingsRepository,
                serverRepo = serverRepo,
                imageRuntimeOwner = runtimeOwner,
                diagnosticScenario = null,
                startupProbe = null,
            )
        }

        mainClock.advanceTimeBy(1_200)
        waitForIdle()

        val nav = navRef.get()
        assertEquals(AppRoute.Library, nav.currentRoute.value)
        assertEquals(activeServer, nav.activeServer.value)
        assertEquals(
            listOf(CurrentUserCall(activeServer.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE)),
            currentUserCalls,
        )
        assertTrue(serversCalls.isEmpty(), "servers() should not be queried when aggregation is disabled")
    }

    @Test
    fun aggregationEntryRestoresOnlyParticipatingLoggedInServersWithSessionRestorePageScope() = runDesktopComposeUiTest {
        val aggLoggedIn1 = ServerProfile(
            id = ServerId("srv-agg-1"),
            name = "Agg 1",
            baseUrl = "https://agg1.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val aggLoggedOut = ServerProfile(
            id = ServerId("srv-agg-logged-out"),
            name = "Agg Logged Out",
            baseUrl = "https://agg-out.example.com",
            loggedIn = false,
            participatesInAggregation = true,
        )
        val nonAggLoggedIn = ServerProfile(
            id = ServerId("srv-non-agg"),
            name = "Non Agg",
            baseUrl = "https://non-agg.example.com",
            loggedIn = true,
            participatesInAggregation = false,
        )
        val aggLoggedIn2 = ServerProfile(
            id = ServerId("srv-agg-2"),
            name = "Agg 2",
            baseUrl = "https://agg2.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val currentUserCalls = mutableListOf<CurrentUserCall>()
        val serversCalls = mutableListOf<String?>()
        val serverRepo = object : ServerRepository by FakeServerRepository() {
            override suspend fun servers(): DomainResult<List<ServerProfile>> {
                serversCalls += currentPageScope()
                return DomainResult.Success(listOf(aggLoggedIn1, aggLoggedOut, nonAggLoggedIn, aggLoggedIn2))
            }

            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                currentUserCalls += CurrentUserCall(serverId, currentPageScope())
                return DomainResult.Success(null)
            }
        }
        var aggregationEnabled by mutableStateOf(false)
        var activeServer by mutableStateOf<ServerProfile?>(
            ServerProfile(
                id = ServerId("srv-logged-out"),
                name = "Logged Out Active",
                baseUrl = "https://out.example.com",
                loggedIn = false,
            ),
        )

        setContent {
            ObserveAppSessionRestore(
                serverRepo = serverRepo,
                activeServer = activeServer,
                aggregationEnabled = aggregationEnabled,
            )
        }
        waitForIdle()

        assertTrue(serversCalls.isEmpty(), "aggregation disabled should not list servers")
        assertTrue(currentUserCalls.isEmpty(), "logged-out active server should not restore session")

        aggregationEnabled = true
        waitForIdle()

        assertEquals(listOf<String?>(LogEntry.PAGE_SCOPE_SESSION_RESTORE), serversCalls)
        assertEquals(
            listOf(
                CurrentUserCall(aggLoggedIn1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(aggLoggedIn2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            currentUserCalls,
        )

        activeServer = activeServer?.copy(loggedIn = true)
        waitForIdle()

        assertEquals(
            listOf(
                CurrentUserCall(aggLoggedIn1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(aggLoggedIn2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(ServerId("srv-logged-out"), LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            currentUserCalls,
        )
    }
}
