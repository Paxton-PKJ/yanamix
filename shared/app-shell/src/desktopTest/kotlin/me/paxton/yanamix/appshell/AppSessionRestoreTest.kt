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
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.image.AppImageRuntime
import me.paxton.yanamix.appshell.image.AppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.domain.error.DomainError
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
            rememberAppStartupNavigation(
                nav = nav,
                settingsStore = FakeSettingsStore(),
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
        val currentUserCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
        val serversCalls = Collections.synchronizedList(mutableListOf<String?>())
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
        assertEquals(2, currentUserCalls.size)
        assertEquals(
            setOf(
                CurrentUserCall(aggLoggedIn1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(aggLoggedIn2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            currentUserCalls.toSet(),
        )

        activeServer = activeServer?.copy(loggedIn = true)
        waitForIdle()

        assertEquals(3, currentUserCalls.size)
        assertEquals(
            CurrentUserCall(ServerId("srv-logged-out"), LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            currentUserCalls.last(),
        )
        assertEquals(
            setOf(
                CurrentUserCall(aggLoggedIn1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(aggLoggedIn2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(ServerId("srv-logged-out"), LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            currentUserCalls.toSet(),
        )
    }

    @Test
    fun coldStartInAggregationModeDeduplicatesLoggedInActiveServer() = runDesktopComposeUiTest {
        val activeServer = ServerProfile(
            id = ServerId("srv-active"),
            name = "Active Agg",
            baseUrl = "https://active.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val aggPeer1 = ServerProfile(
            id = ServerId("srv-agg-1"),
            name = "Agg 1",
            baseUrl = "https://agg1.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val aggPeer2 = ServerProfile(
            id = ServerId("srv-agg-2"),
            name = "Agg 2",
            baseUrl = "https://agg2.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val currentUserCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
        val serversCalls = Collections.synchronizedList(mutableListOf<String?>())
        val serverRepo = object : ServerRepository by FakeServerRepository() {
            override suspend fun servers(): DomainResult<List<ServerProfile>> {
                serversCalls += currentPageScope()
                return DomainResult.Success(listOf(activeServer, aggPeer1, aggPeer2))
            }

            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                currentUserCalls += CurrentUserCall(serverId, currentPageScope())
                return DomainResult.Success(null)
            }
        }

        setContent {
            ObserveAppSessionRestore(
                serverRepo = serverRepo,
                activeServer = activeServer,
                aggregationEnabled = true,
            )
        }
        waitForIdle()

        assertEquals(listOf<String?>(LogEntry.PAGE_SCOPE_SESSION_RESTORE), serversCalls)
        assertEquals(
            1,
            currentUserCalls.count { it.serverId == activeServer.id },
            "logged-in active server participating in aggregation should be restored exactly once",
        )
        assertEquals(3, currentUserCalls.size)
        assertEquals(
            setOf(
                CurrentUserCall(activeServer.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(aggPeer1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(aggPeer2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            currentUserCalls.toSet(),
        )
    }

    @Test
    fun slowFirstAggregatedServerDoesNotBlockSubsequentServers() = runDesktopComposeUiTest {
        val slowServer = ServerProfile(
            id = ServerId("srv-slow"),
            name = "Slow Server",
            baseUrl = "https://slow.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val fastServer1 = ServerProfile(
            id = ServerId("srv-fast-1"),
            name = "Fast 1",
            baseUrl = "https://fast1.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val fastServer2 = ServerProfile(
            id = ServerId("srv-fast-2"),
            name = "Fast 2",
            baseUrl = "https://fast2.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val slowStarted = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        val completedCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
        val serverRepo = object : ServerRepository by FakeServerRepository() {
            override suspend fun servers(): DomainResult<List<ServerProfile>> =
                DomainResult.Success(listOf(slowServer, fastServer1, fastServer2))

            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                val pageScope = currentPageScope()
                if (serverId == slowServer.id) {
                    slowStarted.complete(Unit)
                    releaseSlow.await()
                }
                completedCalls += CurrentUserCall(serverId, pageScope)
                return DomainResult.Success(null)
            }
        }

        setContent {
            ObserveAppSessionRestore(
                serverRepo = serverRepo,
                activeServer = null,
                aggregationEnabled = true,
            )
        }

        waitUntil(timeoutMillis = 5_000L) {
            slowStarted.isCompleted && completedCalls.size == 2
        }
        assertEquals(
            setOf(
                CurrentUserCall(fastServer1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(fastServer2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            completedCalls.toSet(),
        )

        releaseSlow.complete(Unit)
        waitForIdle()

        assertEquals(3, completedCalls.size)
        assertEquals(
            setOf(
                CurrentUserCall(slowServer.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(fastServer1.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                CurrentUserCall(fastServer2.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
            ),
            completedCalls.toSet(),
        )
    }

    @Test
    fun aggregatedRestoreRespectsConcurrencyLimitAndIsolatesPerServerFailures() = runDesktopComposeUiTest {
        val limit = DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY
        val totalServers = limit + 3
        val servers = List(totalServers) { index ->
            ServerProfile(
                id = ServerId("srv-$index"),
                name = "Agg $index",
                baseUrl = "https://agg$index.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
        }
        val throwingServerId = servers[0].id
        val failingResultServerId = servers[1].id
        val gatesByServerId = servers.associate { it.id to CompletableDeferred<Unit>() }
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val startedIds = Collections.synchronizedList(mutableListOf<ServerId>())
        val recordedCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())

        val serverRepo = object : ServerRepository by FakeServerRepository() {
            override suspend fun servers(): DomainResult<List<ServerProfile>> =
                DomainResult.Success(servers)

            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                val activeCount = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(activeCount, ::maxOf)
                startedIds += serverId
                val pageScope = currentPageScope()
                return try {
                    gatesByServerId.getValue(serverId).await()
                    recordedCalls += CurrentUserCall(serverId, pageScope)
                    when (serverId) {
                        throwingServerId -> throw IllegalStateException("simulated restore failure")
                        failingResultServerId -> DomainResult.Failure(
                            DomainError.NetworkFailure(message = "simulated offline"),
                        )
                        else -> DomainResult.Success(null)
                    }
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }

        setContent {
            ObserveAppSessionRestore(
                serverRepo = serverRepo,
                activeServer = null,
                aggregationEnabled = true,
            )
        }

        waitUntil(timeoutMillis = 5_000L) {
            startedIds.size == limit
        }
        assertEquals(limit, inFlight.get(), "in-flight restores should saturate but not exceed Semaphore limit")
        assertEquals(limit, maxInFlight.get(), "peak concurrency should not exceed Semaphore limit")

        val firstWave = synchronized(startedIds) { startedIds.toList() }
        firstWave.forEach { gatesByServerId.getValue(it).complete(Unit) }

        waitUntil(timeoutMillis = 5_000L) {
            startedIds.size == totalServers
        }
        gatesByServerId.values.forEach { it.complete(Unit) }
        waitForIdle()

        assertEquals(0, inFlight.get(), "all restores should finish cleanly")
        assertTrue(
            maxInFlight.get() <= limit,
            "max concurrent restores (${maxInFlight.get()}) must not exceed limit ($limit)",
        )
        assertEquals(limit, maxInFlight.get(), "concurrent restores should utilize the configured Semaphore permits")
        assertEquals(totalServers, recordedCalls.size, "per-server failures must not cancel sibling server restores")
        assertEquals(
            servers.map { CurrentUserCall(it.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE) }.toSet(),
            recordedCalls.toSet(),
        )
    }
}
