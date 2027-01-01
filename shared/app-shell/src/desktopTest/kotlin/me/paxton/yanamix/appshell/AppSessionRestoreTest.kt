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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.image.AppImageRuntime
import me.paxton.yanamix.appshell.image.AppImageRuntimeOwner
import me.paxton.yanamix.appshell.navigation.AppNavigationState
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.data.settings.RealSettingsRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope

@OptIn(ExperimentalTestApi::class)
class AppSessionRestoreTest {
    private data class CurrentUserCall(
        val serverId: ServerId,
        val pageScope: String?,
    )

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private fun recordingLogger(logs: MutableList<RecordedLog>): AppLogger = object : AppLogger {
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            logs += RecordedLog(level, tag, message, cause, context)
        }
    }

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
            val settingsRepository = remember(scope) { RealSettingsRepository(settingsStore, scope) }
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
        val recordedLogs = Collections.synchronizedList(mutableListOf<RecordedLog>())
        val logger = recordingLogger(recordedLogs)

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
                logger = logger,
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
        assertEquals(1, recordedLogs.size, "isolated throwing server should emit one diagnostic warning log")
        val failureLog = recordedLogs.single()
        assertEquals(LogLevel.Warning, failureLog.level)
        assertEquals("AppSessionRestore", failureLog.tag)
        assertTrue(throwingServerId.value in failureLog.message, "log should identify failed serverId")
        assertTrue("IllegalStateException" in failureLog.message, "log should record exception type")
        assertNull(failureLog.cause, "diagnostic log should not forward raw exception message via cause")
        assertEquals(LogDomain.Server, failureLog.context?.domain)
        assertEquals(servers[0].name, failureLog.context?.extras?.get(LogContext.EXTRA_SERVER_NAME))
    }

    @Test
    fun aggregatedRestorePropagatesCancellationWithoutLoggingFailure() = runDesktopComposeUiTest {
        val serverA = ServerProfile(
            id = ServerId("srv-cancel"),
            name = "Cancel Server",
            baseUrl = "https://cancel.example.com",
            loggedIn = true,
            participatesInAggregation = true,
        )
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val cancellationObserved = CompletableDeferred<Unit>()
        val recordedLogs = Collections.synchronizedList(mutableListOf<RecordedLog>())
        val logger = recordingLogger(recordedLogs)
        val serverRepo = object : ServerRepository by FakeServerRepository() {
            override suspend fun servers(): DomainResult<List<ServerProfile>> =
                DomainResult.Success(listOf(serverA))

            override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                started.complete(Unit)
                try {
                    gate.await()
                } catch (cancelled: CancellationException) {
                    cancellationObserved.complete(Unit)
                    throw cancelled
                }
                return DomainResult.Success(null)
            }
        }
        var aggregationEnabled by mutableStateOf(true)

        setContent {
            ObserveAppSessionRestore(
                serverRepo = serverRepo,
                activeServer = null,
                aggregationEnabled = aggregationEnabled,
                logger = logger,
            )
        }

        waitUntil(timeoutMillis = 5_000L) { started.isCompleted }
        aggregationEnabled = false
        waitUntil(timeoutMillis = 5_000L) { cancellationObserved.isCompleted }
        waitForIdle()

        assertTrue(cancellationObserved.isCompleted, "disabling aggregation should propagate cancellation")
        assertTrue(recordedLogs.isEmpty(), "cancellation must not be logged as a restore failure")
    }

    @Test
    fun coldStartAggregationReturnsBeforeActiveServerSetDeduplicatesActiveServerAndPreservesSubsequentRestores() =
        runDesktopComposeUiTest {
            val serverA = ServerProfile(
                id = ServerId("srv-a"),
                name = "Server A",
                baseUrl = "https://a.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val serverB = ServerProfile(
                id = ServerId("srv-b"),
                name = "Server B",
                baseUrl = "https://b.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val serverC = ServerProfile(
                id = ServerId("srv-c"),
                name = "Server C",
                baseUrl = "https://c.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val currentUserCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
            val serversCalls = Collections.synchronizedList(mutableListOf<String?>())
            val serverRepo = object : ServerRepository by FakeServerRepository() {
                override suspend fun servers(): DomainResult<List<ServerProfile>> {
                    serversCalls += currentPageScope()
                    return DomainResult.Success(listOf(serverA, serverB, serverC))
                }

                override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                    currentUserCalls += CurrentUserCall(serverId, currentPageScope())
                    return DomainResult.Success(null)
                }
            }
            var activeServer by mutableStateOf<ServerProfile?>(null)

            setContent {
                ObserveAppSessionRestore(
                    serverRepo = serverRepo,
                    activeServer = activeServer,
                    aggregationEnabled = true,
                )
            }
            waitForIdle()

            // Aggregation list returned while activeServer was still null (cold start before splash completes).
            assertEquals(listOf<String?>(LogEntry.PAGE_SCOPE_SESSION_RESTORE), serversCalls)
            assertEquals(3, currentUserCalls.size)

            // Startup navigation now sets activeServer from null -> serverA.
            activeServer = serverA
            waitForIdle()

            assertEquals(
                1,
                currentUserCalls.count { it.serverId == serverA.id },
                "serverA should not be restored a second time when activeServer transitions from null to A",
            )
            assertEquals(3, currentUserCalls.size)
            assertEquals(
                setOf(
                    CurrentUserCall(serverA.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                    CurrentUserCall(serverB.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                    CurrentUserCall(serverC.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                ),
                currentUserCalls.toSet(),
            )

            // Subsequent server switch A -> B must still restore B normally.
            activeServer = serverB
            waitForIdle()

            assertEquals(4, currentUserCalls.size)
            assertEquals(
                CurrentUserCall(serverB.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                currentUserCalls.last(),
            )

            // Subsequent re-login on B (loggedIn: false -> true) must still restore B normally.
            activeServer = serverB.copy(loggedIn = false)
            waitForIdle()
            assertEquals(4, currentUserCalls.size)

            activeServer = serverB.copy(loggedIn = true)
            waitForIdle()

            assertEquals(5, currentUserCalls.size)
            assertEquals(
                CurrentUserCall(serverB.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE),
                currentUserCalls.last(),
            )
        }

    @Test
    fun coldStartActiveServerTakeoverBypassesSaturatedAggregationQueueAndSurvivesAggregationDisable() =
        runDesktopComposeUiTest {
            val limit = DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY
            val blockingServers = List(limit) { index ->
                ServerProfile(
                    id = ServerId("srv-block-$index"),
                    name = "Blocking $index",
                    baseUrl = "https://block$index.example.com",
                    loggedIn = true,
                    participatesInAggregation = true,
                )
            }
            val serverA = ServerProfile(
                id = ServerId("srv-active-queued"),
                name = "Queued Active A",
                baseUrl = "https://a.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val blockingGates = blockingServers.associate { it.id to CompletableDeferred<Unit>() }
            val startedIds = Collections.synchronizedList(mutableListOf<ServerId>())
            val completedCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
            val cancelledCount = AtomicInteger(0)
            val recordedLogs = Collections.synchronizedList(mutableListOf<RecordedLog>())
            val logger = recordingLogger(recordedLogs)

            val serverRepo = object : ServerRepository by FakeServerRepository() {
                override suspend fun servers(): DomainResult<List<ServerProfile>> =
                    DomainResult.Success(blockingServers + serverA)

                override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                    val pageScope = currentPageScope()
                    startedIds += serverId
                    blockingGates[serverId]?.let { gate ->
                        try {
                            gate.await()
                        } catch (cancelled: CancellationException) {
                            cancelledCount.incrementAndGet()
                            throw cancelled
                        }
                    }
                    completedCalls += CurrentUserCall(serverId, pageScope)
                    return DomainResult.Success(null)
                }
            }
            var activeServer by mutableStateOf<ServerProfile?>(null)
            var aggregationEnabled by mutableStateOf(true)

            setContent {
                ObserveAppSessionRestore(
                    serverRepo = serverRepo,
                    activeServer = activeServer,
                    aggregationEnabled = aggregationEnabled,
                    logger = logger,
                )
            }

            waitUntil(timeoutMillis = 5_000L) {
                startedIds.size == limit
            }
            assertTrue(
                serverA.id !in synchronized(startedIds) { startedIds.toSet() },
                "serverA should still be queued behind saturated concurrency permits",
            )

            // Startup navigation sets activeServer = A while all 4 aggregation permits are still held.
            activeServer = serverA

            waitUntil(timeoutMillis = 5_000L) {
                synchronized(completedCalls) { completedCalls.any { it.serverId == serverA.id } }
            }
            assertEquals(
                listOf(CurrentUserCall(serverA.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE)),
                synchronized(completedCalls) { completedCalls.toList() },
                "active path must restore queued serverA immediately without waiting for blocked permits",
            )

            // Disabling aggregation cancels the blocked/queued tasks without losing serverA's restore.
            aggregationEnabled = false
            waitUntil(timeoutMillis = 5_000L) {
                cancelledCount.get() == limit
            }
            waitForIdle()

            assertEquals(
                1,
                synchronized(completedCalls) { completedCalls.count { it.serverId == serverA.id } },
                "serverA should remain restored once after aggregation is disabled",
            )
            assertEquals(
                listOf(CurrentUserCall(serverA.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE)),
                synchronized(completedCalls) { completedCalls.toList() },
            )
            assertTrue(recordedLogs.isEmpty(), "cancelling blocked aggregation tasks must not log restore failures")
        }

    @Test
    fun coldStartActiveServerTakeoverPreventsDuplicateRestoreWhenQueuedAggregationTaskGetsPermit() =
        runDesktopComposeUiTest {
            val limit = DEFAULT_AGGREGATED_SESSION_RESTORE_CONCURRENCY
            val blockingServers = List(limit) { index ->
                ServerProfile(
                    id = ServerId("srv-block-$index"),
                    name = "Blocking $index",
                    baseUrl = "https://block$index.example.com",
                    loggedIn = true,
                    participatesInAggregation = true,
                )
            }
            val serverA = ServerProfile(
                id = ServerId("srv-active-queued"),
                name = "Queued Active A",
                baseUrl = "https://a.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val blockingGates = blockingServers.associate { it.id to CompletableDeferred<Unit>() }
            val startedIds = Collections.synchronizedList(mutableListOf<ServerId>())
            val completedCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())

            val serverRepo = object : ServerRepository by FakeServerRepository() {
                override suspend fun servers(): DomainResult<List<ServerProfile>> =
                    DomainResult.Success(blockingServers + serverA)

                override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                    val pageScope = currentPageScope()
                    startedIds += serverId
                    blockingGates[serverId]?.await()
                    completedCalls += CurrentUserCall(serverId, pageScope)
                    return DomainResult.Success(null)
                }
            }
            var activeServer by mutableStateOf<ServerProfile?>(null)

            setContent {
                ObserveAppSessionRestore(
                    serverRepo = serverRepo,
                    activeServer = activeServer,
                    aggregationEnabled = true,
                )
            }

            waitUntil(timeoutMillis = 5_000L) {
                startedIds.size == limit
            }
            assertTrue(
                serverA.id !in synchronized(startedIds) { startedIds.toSet() },
                "serverA should still be queued behind saturated concurrency permits",
            )

            // Active path takes over serverA immediately without releasing the 4 blocked permits.
            activeServer = serverA
            waitUntil(timeoutMillis = 5_000L) {
                synchronized(completedCalls) { completedCalls.any { it.serverId == serverA.id } }
            }

            // Now release the 4 blocked permits so the queued aggregation task for serverA acquires a permit.
            blockingGates.values.forEach { it.complete(Unit) }
            waitForIdle()

            assertEquals(
                1,
                synchronized(completedCalls) { completedCalls.count { it.serverId == serverA.id } },
                "queued aggregation task must skip serverA after active path already took over",
            )
            assertEquals(limit + 1, completedCalls.size)
            assertEquals(
                (blockingServers + serverA).map {
                    CurrentUserCall(it.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE)
                }.toSet(),
                synchronized(completedCalls) { completedCalls.toSet() },
            )
        }

    @Test
    fun coldStartInFlightActiveServerAggregatedRestoreTakenOverWhenAggregationDisabled() =
        runDesktopComposeUiTest {
            val serverA = ServerProfile(
                id = ServerId("srv-active-inflight"),
                name = "InFlight Active A",
                baseUrl = "https://a.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val serverB = ServerProfile(
                id = ServerId("srv-peer-inflight"),
                name = "InFlight Peer B",
                baseUrl = "https://b.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val gateA = CompletableDeferred<Unit>()
            val gateB = CompletableDeferred<Unit>()
            val aStarted = CompletableDeferred<Unit>()
            val bStarted = CompletableDeferred<Unit>()
            val aCancelled = CompletableDeferred<Unit>()
            val bCancelled = CompletableDeferred<Unit>()
            val completedCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
            val recordedLogs = Collections.synchronizedList(mutableListOf<RecordedLog>())
            val logger = recordingLogger(recordedLogs)

            val serverRepo = object : ServerRepository by FakeServerRepository() {
                override suspend fun servers(): DomainResult<List<ServerProfile>> =
                    DomainResult.Success(listOf(serverA, serverB))

                override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                    val pageScope = currentPageScope()
                    when (serverId) {
                        serverA.id -> {
                            aStarted.complete(Unit)
                            try {
                                gateA.await()
                            } catch (cancelled: CancellationException) {
                                aCancelled.complete(Unit)
                                throw cancelled
                            }
                        }
                        serverB.id -> {
                            bStarted.complete(Unit)
                            try {
                                gateB.await()
                            } catch (cancelled: CancellationException) {
                                bCancelled.complete(Unit)
                                throw cancelled
                            }
                        }
                    }
                    completedCalls += CurrentUserCall(serverId, pageScope)
                    return DomainResult.Success(null)
                }
            }
            var activeServer by mutableStateOf<ServerProfile?>(null)
            var aggregationEnabled by mutableStateOf(true)

            setContent {
                ObserveAppSessionRestore(
                    serverRepo = serverRepo,
                    activeServer = activeServer,
                    aggregationEnabled = aggregationEnabled,
                    logger = logger,
                )
            }

            // Both A and B have started in startup aggregation while activeServer == null and are suspended.
            waitUntil(timeoutMillis = 5_000L) {
                aStarted.isCompleted && bStarted.isCompleted
            }
            assertTrue(completedCalls.isEmpty(), "neither server should have completed while gates are held")

            // Startup navigation promotes in-flight A to activeServer, then aggregation is disabled.
            activeServer = serverA
            waitForIdle()
            aggregationEnabled = false

            waitUntil(timeoutMillis = 5_000L) {
                aCancelled.isCompleted && bCancelled.isCompleted
            }

            // Release A's gate; active-server path must take over after cancellation and complete A once.
            gateA.complete(Unit)
            waitUntil(timeoutMillis = 5_000L) {
                synchronized(completedCalls) { completedCalls.any { it.serverId == serverA.id } }
            }
            waitForIdle()

            assertEquals(
                1,
                synchronized(completedCalls) { completedCalls.count { it.serverId == serverA.id } },
                "active server A must complete exactly once after its in-flight aggregated restore is cancelled",
            )
            assertEquals(
                listOf(CurrentUserCall(serverA.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE)),
                synchronized(completedCalls) { completedCalls.toList() },
            )
            assertTrue(bCancelled.isCompleted, "other aggregated server B must remain cancellable")
            assertTrue(recordedLogs.isEmpty(), "cancelling aggregated requests must not log restore failures")
        }

    @Test
    fun coldStartInFlightActiveServerAggregatedRestoreCompletingNormallyDoesNotDuplicateOnAggregationDisable() =
        runDesktopComposeUiTest {
            val serverA = ServerProfile(
                id = ServerId("srv-active-completes"),
                name = "Completing Active A",
                baseUrl = "https://a.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val serverB = ServerProfile(
                id = ServerId("srv-peer-cancelled"),
                name = "Peer B",
                baseUrl = "https://b.example.com",
                loggedIn = true,
                participatesInAggregation = true,
            )
            val gateA = CompletableDeferred<Unit>()
            val gateB = CompletableDeferred<Unit>()
            val aStarted = CompletableDeferred<Unit>()
            val bStarted = CompletableDeferred<Unit>()
            val bCancelled = CompletableDeferred<Unit>()
            val completedCalls = Collections.synchronizedList(mutableListOf<CurrentUserCall>())
            val recordedLogs = Collections.synchronizedList(mutableListOf<RecordedLog>())
            val logger = recordingLogger(recordedLogs)

            val serverRepo = object : ServerRepository by FakeServerRepository() {
                override suspend fun servers(): DomainResult<List<ServerProfile>> =
                    DomainResult.Success(listOf(serverA, serverB))

                override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
                    val pageScope = currentPageScope()
                    when (serverId) {
                        serverA.id -> {
                            aStarted.complete(Unit)
                            gateA.await()
                        }
                        serverB.id -> {
                            bStarted.complete(Unit)
                            try {
                                gateB.await()
                            } catch (cancelled: CancellationException) {
                                bCancelled.complete(Unit)
                                throw cancelled
                            }
                        }
                    }
                    completedCalls += CurrentUserCall(serverId, pageScope)
                    return DomainResult.Success(null)
                }
            }
            var activeServer by mutableStateOf<ServerProfile?>(null)
            var aggregationEnabled by mutableStateOf(true)

            setContent {
                ObserveAppSessionRestore(
                    serverRepo = serverRepo,
                    activeServer = activeServer,
                    aggregationEnabled = aggregationEnabled,
                    logger = logger,
                )
            }

            waitUntil(timeoutMillis = 5_000L) {
                aStarted.isCompleted && bStarted.isCompleted
            }

            activeServer = serverA
            waitForIdle()

            // A finishes normally while aggregation is still enabled.
            gateA.complete(Unit)
            waitUntil(timeoutMillis = 5_000L) {
                synchronized(completedCalls) { completedCalls.any { it.serverId == serverA.id } }
            }

            // Disabling aggregation cancels B and must not trigger a duplicate restore for already-completed A.
            aggregationEnabled = false
            waitUntil(timeoutMillis = 5_000L) {
                bCancelled.isCompleted
            }
            waitForIdle()

            assertEquals(
                listOf(CurrentUserCall(serverA.id, LogEntry.PAGE_SCOPE_SESSION_RESTORE)),
                synchronized(completedCalls) { completedCalls.toList() },
                "already-completed active server A must not be restored a second time",
            )
            assertTrue(recordedLogs.isEmpty(), "cancelling peer server B must not log restore failures")
        }
}
