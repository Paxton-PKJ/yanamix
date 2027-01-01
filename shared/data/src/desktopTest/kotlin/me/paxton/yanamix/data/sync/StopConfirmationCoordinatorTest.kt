package me.paxton.yanamix.data.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class StopConfirmationCoordinatorTest {
    private val serverId = "server-1"
    private val userId = "user-1"

    private suspend fun newFixture(
        online: Boolean = true,
        blockedScopes: MutableStateFlow<Set<BlockedScope>> = MutableStateFlow(emptySet()),
        sessionGenerations: MutableMap<String, Long> = mutableMapOf(),
        logger: AppLogger? = null,
    ): Fixture {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val store = PendingOperationStore(YanamixCache(driver), clock = { 1_000L })
        val settings = InMemorySettingsStore()
        val tokens = InMemoryTokenStore()
        seedSession(settings, tokens, serverId, userId)
        val network = MutableNetworkMonitor(online)
        val coordinator = StopConfirmationCoordinator(
            store = store,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = network,
            clock = { 1_000L },
            bucketDrainSignals = MutableSharedFlow(extraBufferCapacity = 1),
            blockedScopes = blockedScopes.asStateFlow(),
            isScopeBlocked = { s, u -> BlockedScope(s, u) in blockedScopes.value },
            sessionGenerationFor = { s -> sessionGenerations[s] ?: 0L },
            logger = logger,
        )
        return Fixture(store, settings, tokens, network, blockedScopes, sessionGenerations, coordinator)
    }

    private suspend fun enqueueStop(
        store: PendingOperationStore,
        serverId: String = this.serverId,
        userId: String = this.userId,
        entityId: String = "media-1",
        clientPlaybackSessionId: String? = "playback-1",
    ): PendingOperationRecord {
        val payload = Json.encodeToString(
            PendingStopPayload(
                positionMs = 5_000L,
                durationMs = 10_000L,
                lastPlayedEpochMs = 1_000L,
                clientPlaybackSessionId = clientPlaybackSessionId,
            ),
        )
        return store.enqueue(
            PendingOperationInput(
                serverId = serverId,
                userId = userId,
                entityId = entityId,
                kind = PendingOperationKind.ReportStop,
                payload = payload,
            ),
        )
    }

    @Test
    fun earlyArrivalConfirmedOutcomeIsRetainedForAwaitedStopAndConsumedOnce() = runTest {
        val fixture = newFixture()
        val op = enqueueStop(fixture.store, clientPlaybackSessionId = "session-a")
        val key = StopConfirmationKey(op.id, serverId, userId, "session-a")

        fixture.coordinator.registerExpectedStopConfirmation(op.id, serverId, userId)
        assertEquals(1, fixture.coordinator.awaitedStopIntentCountForTest())

        val disposition = fixture.coordinator.publishStopCommitOutcome(
            operation = op,
            expectedSessionGeneration = 0L,
            storedSessionStillMatches = true,
        )
        assertTrue(disposition.confirmedForNavigation)
        assertTrue(disposition.eligibleForReconciliation)
        assertEquals(1, fixture.coordinator.completedStopOutcomeCountForTest())

        val result = fixture.coordinator.awaitStopConfirmation(key)
        assertIs<DomainResult.Success<Unit>>(result)
        assertEquals(0, fixture.coordinator.completedStopOutcomeCountForTest())
        assertEquals(0, fixture.coordinator.awaitedStopIntentCountForTest())
        assertEquals(0, fixture.coordinator.activeStopWaiterCountForTest())
    }

    @Test
    fun cancelExpectedStopConfirmationReleasesIntentAndUnconsumedOutcome() = runTest {
        val fixture = newFixture()
        val op = enqueueStop(fixture.store, clientPlaybackSessionId = "session-b")

        fixture.coordinator.registerExpectedStopConfirmation(op.id, serverId, userId)
        fixture.coordinator.publishStopCommitOutcome(
            operation = op,
            expectedSessionGeneration = 0L,
            storedSessionStillMatches = true,
        )
        assertEquals(1, fixture.coordinator.completedStopOutcomeCountForTest())

        fixture.coordinator.cancelExpectedStopConfirmation(op.id)
        assertEquals(0, fixture.coordinator.completedStopOutcomeCountForTest())
        assertEquals(0, fixture.coordinator.awaitedStopIntentCountForTest())
    }

    @Test
    fun activeWaiterReceivesConfirmedOutcomeAndCleansUpWaiterState() = runTest {
        val fixture = newFixture()
        val op = enqueueStop(fixture.store, clientPlaybackSessionId = "session-c")
        val key = StopConfirmationKey(op.id, serverId, userId, "session-c")
        fixture.coordinator.registerExpectedStopConfirmation(op.id, serverId, userId)

        val awaited = async { fixture.coordinator.awaitStopConfirmation(key) }
        runCurrent()
        assertEquals(1, fixture.coordinator.activeStopWaiterCountForTest())

        fixture.coordinator.publishStopCommitOutcome(
            operation = op,
            expectedSessionGeneration = 0L,
            storedSessionStillMatches = true,
        )
        assertIs<DomainResult.Success<Unit>>(awaited.await())
        assertEquals(0, fixture.coordinator.activeStopWaiterCountForTest())
        assertEquals(0, fixture.coordinator.completedStopOutcomeCountForTest())
        assertEquals(0, fixture.coordinator.awaitedStopIntentCountForTest())
    }

    @Test
    fun revokeStopConfirmationsForAuthChangeFailsOldUserWaiterAndBlocksLateAwait() = runTest {
        val fixture = newFixture()
        val op = enqueueStop(fixture.store, clientPlaybackSessionId = "session-d")
        val key = StopConfirmationKey(op.id, serverId, userId, "session-d")
        fixture.coordinator.registerExpectedStopConfirmation(op.id, serverId, userId)

        val awaited = async { fixture.coordinator.awaitStopConfirmation(key) }
        runCurrent()

        fixture.coordinator.revokeStopConfirmationsForAuthChange(
            serverId = serverId,
            newIdentity = ServerAuthIdentity.Authenticated("user-2"),
            error = DomainError.Unauthorized("Switched user"),
        )
        val failure = assertIs<DomainResult.Failure>(awaited.await())
        assertIs<DomainError.Unauthorized>(failure.error)

        // Subsequent commit for the revoked old-user stop is not confirmed for navigation.
        val disposition = fixture.coordinator.publishStopCommitOutcome(
            operation = op,
            expectedSessionGeneration = 0L,
            storedSessionStillMatches = false,
        )
        assertFalse(disposition.confirmedForNavigation)
        assertFalse(disposition.eligibleForReconciliation)

        // Late await also fails immediately with Unauthorized.
        val lateAwait = assertIs<DomainResult.Failure>(fixture.coordinator.awaitStopConfirmation(key))
        assertIs<DomainError.Unauthorized>(lateAwait.error)
    }

    @Test
    fun awaitFailsImmediatelyWhenOfflineOrClosed() = runTest {
        val fixture = newFixture(online = false)
        val op = enqueueStop(fixture.store, clientPlaybackSessionId = "session-e")
        val key = StopConfirmationKey(op.id, serverId, userId, "session-e")

        val offlineResult = assertIs<DomainResult.Failure>(fixture.coordinator.awaitStopConfirmation(key))
        assertIs<DomainError.NetworkFailure>(offlineResult.error)

        fixture.network.setOnline(true)
        fixture.coordinator.failAllStopWaiters(
            error = DomainError.ExternalFailure("closed"),
            markClosed = true,
        )
        val closedResult = assertIs<DomainResult.Failure>(fixture.coordinator.awaitStopConfirmation(key))
        assertIs<DomainError.ExternalFailure>(closedResult.error)
    }

    @Test
    fun corruptStopPayloadLogsWarningInPublishStopOutcomeAndCommitOutcomeWithoutCrashing() = runTest {
        val logger = RecordingStopLogger()
        val fixture = newFixture(logger = logger)
        val rawCorruptPayload = "{corrupt-stop-payload-secret-token"
        val corruptOp = fixture.store.enqueue(
            PendingOperationInput(
                serverId = serverId,
                userId = userId,
                entityId = "media-corrupt",
                kind = PendingOperationKind.ReportStop,
                payload = rawCorruptPayload,
            ),
        )

        fixture.coordinator.publishStopOutcome(
            operation = corruptOp,
            outcome = StopConfirmationOutcome.Confirmed,
        )
        val disposition = fixture.coordinator.publishStopCommitOutcome(
            operation = corruptOp,
            expectedSessionGeneration = 0L,
            storedSessionStillMatches = true,
        )

        assertTrue(disposition.confirmedForNavigation)
        assertTrue(disposition.eligibleForReconciliation)
        assertEquals(2, logger.entries.size)
        val publishEntry = logger.entries[0]
        assertEquals(LogLevel.Warning, publishEntry.level)
        assertEquals(SYNC_LOG_TAG, publishEntry.tag)
        assertEquals(LogDomain.Playback, publishEntry.context?.domain)
        assertTrue(publishEntry.message.contains("publishStopOutcome"))
        assertTrue(publishEntry.message.contains("operationId=${corruptOp.id}"))
        assertTrue(publishEntry.message.contains("exceptionType="))
        assertFalse(publishEntry.message.contains("secret-token"))
        assertFalse(publishEntry.message.contains(rawCorruptPayload))

        val commitEntry = logger.entries[1]
        assertEquals(LogLevel.Warning, commitEntry.level)
        assertEquals(SYNC_LOG_TAG, commitEntry.tag)
        assertEquals(LogDomain.Playback, commitEntry.context?.domain)
        assertTrue(commitEntry.message.contains("publishStopCommitOutcome"))
        assertTrue(commitEntry.message.contains("operationId=${corruptOp.id}"))
        assertTrue(commitEntry.message.contains("exceptionType="))
        assertFalse(commitEntry.message.contains("secret-token"))
        assertFalse(commitEntry.message.contains(rawCorruptPayload))
    }

    private data class Fixture(
        val store: PendingOperationStore,
        val settings: InMemorySettingsStore,
        val tokens: InMemoryTokenStore,
        val network: MutableNetworkMonitor,
        val blockedScopes: MutableStateFlow<Set<BlockedScope>>,
        val sessionGenerations: MutableMap<String, Long>,
        val coordinator: StopConfirmationCoordinator,
    )
}

private suspend fun seedSession(
    settings: SettingsStore,
    tokens: TokenStore,
    serverId: String,
    userId: String,
) {
    val serverJson =
        "{\"id\":\"$serverId\",\"name\":\"$serverId\",\"type\":\"Emby\",\"baseUrl\":\"https://example.test\"," +
            "\"session\":{\"sessionId\":\"session-$serverId\",\"userId\":\"$userId\",\"userName\":\"Demo\"}}"
    settings.writeString("emby.servers", "{\"servers\":[$serverJson]}")
    tokens.write(RealServerRepository.tokenKey(ServerId(serverId)), "token-$serverId")
}

private class MutableNetworkMonitor(initialOnline: Boolean) : NetworkMonitor {
    private val _state = MutableStateFlow(NetworkState(isOnline = initialOnline))
    override val state: StateFlow<NetworkState> = _state.asStateFlow()
    override val currentState: NetworkState get() = _state.value

    fun setOnline(online: Boolean) {
        _state.value = NetworkState(isOnline = online)
    }
}

private class InMemorySettingsStore : SettingsStore {
    private val values = mutableMapOf<String, String>()
    override suspend fun readString(key: String): String? = values[key]
    override suspend fun writeString(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
    override suspend fun readBoolean(key: String): Boolean? = null
    override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
}

private class InMemoryTokenStore : TokenStore {
    private val values = mutableMapOf<String, String>()
    override suspend fun read(key: String): String? = values[key]
    override suspend fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

private class RecordingStopLogger : AppLogger {
    data class Entry(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    val entries = mutableListOf<Entry>()

    override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
        entries += Entry(level, tag, message, cause, context)
    }
}
