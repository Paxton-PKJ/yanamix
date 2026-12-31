package me.paxton.yanamix.data.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class AuthBlockCoordinatorTest {
    private val serverId = ServerId("server-1")

    private suspend fun newFixture(): Fixture {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val store = PendingOperationStore(YanamixCache(driver), clock = { 1_000L })
        val settings = TestSettingsStore()
        val tokens = TestTokenStore()
        seedStoredSession(settings, tokens, serverId.value, "user-1")
        val revokedEvents = mutableListOf<Pair<String, ServerAuthIdentity>>()
        val discardedServers = mutableListOf<String>()
        val loggedBlocks = mutableListOf<Pair<Long, String>>()
        val activeIdentities = mutableMapOf<String, ServerAuthIdentity>()

        val coordinator = AuthBlockCoordinator(
            store = store,
            settingsStore = settings,
            tokenStore = tokens,
            clock = { 1_000L },
            onBlockedLogged = { op, status, _, _ -> loggedBlocks += op.id to status },
            onRevokeStopConfirmations = { s, identity, _ ->
                activeIdentities[s] = identity
                revokedEvents += s to identity
            },
            onFailStopWaitersForServer = { s, _ ->
                activeIdentities.remove(s)
                discardedServers += s
            },
            activeAuthIdentity = { s -> activeIdentities[s] },
        )
        return Fixture(store, settings, tokens, coordinator, revokedEvents, discardedServers, loggedBlocks)
    }

    private suspend fun enqueueFavorite(
        store: PendingOperationStore,
        userId: String = "user-1",
        entityId: String = "media-1",
    ): PendingOperationRecord {
        return store.enqueue(
            PendingOperationInput(
                serverId = serverId.value,
                userId = userId,
                entityId = entityId,
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
    }

    @Test
    fun blockForCurrentUserProjectsBlockedServerAndInvalidatesToken() = runTest {
        val fixture = newFixture()
        val op = enqueueFavorite(fixture.store, userId = "user-1")
        val gen = fixture.coordinator.currentSessionGeneration(serverId.value)

        val disposition = fixture.coordinator.block(
            operation = op,
            detail = "401 Unauthorized",
            storedSessionUserId = "user-1",
            expectedSessionGeneration = gen,
        )
        assertIs<PendingOperationDisposition.Blocked>(disposition)
        assertTrue(fixture.coordinator.isScopeBlocked(serverId.value, "user-1"))
        assertTrue(fixture.coordinator.isBlocked(serverId))
        assertTrue(serverId.value in fixture.coordinator.blockedServers.value)
        assertTrue(RealServerRepository.tokenKey(serverId) in fixture.tokens.invalidatedKeys)
        assertEquals(1, fixture.loggedBlocks.size)
    }

    @Test
    fun blockForResidualDifferentUserBlocksOnlyThatScopeWithoutBlockingCurrentServer() = runTest {
        val fixture = newFixture()
        val oldUserOp = enqueueFavorite(fixture.store, userId = "user-old")
        val gen = fixture.coordinator.currentSessionGeneration(serverId.value)

        val disposition = fixture.coordinator.block(
            operation = oldUserOp,
            detail = "User mismatch",
            storedSessionUserId = "user-1",
            expectedSessionGeneration = gen,
        )
        assertIs<PendingOperationDisposition.Blocked>(disposition)
        assertTrue(fixture.coordinator.isScopeBlocked(serverId.value, "user-old"))
        assertFalse(fixture.coordinator.isScopeBlocked(serverId.value, "user-1"))
        assertFalse(fixture.coordinator.isBlocked(serverId))
    }

    @Test
    fun staleSessionGenerationInBlockReturnsSupersededRetryInsteadOfReblocking() = runTest {
        val fixture = newFixture()
        val op = enqueueFavorite(fixture.store, userId = "user-1")
        val staleGeneration = fixture.coordinator.currentSessionGeneration(serverId.value)

        // Session updates and advances generation before the late 401 reaches block().
        val shouldWake = fixture.coordinator.onSessionUpdated(serverId)
        assertTrue(shouldWake)
        assertEquals(staleGeneration + 1L, fixture.coordinator.currentSessionGeneration(serverId.value))

        val disposition = fixture.coordinator.block(
            operation = op,
            detail = "Late 401",
            storedSessionUserId = "user-1",
            expectedSessionGeneration = staleGeneration,
        )
        val retry = assertIs<PendingOperationDisposition.Retry>(disposition)
        assertEquals(SyncErrorKind.SupersededAuthenticationFailure.wireName, retry.errorKind)
        assertTrue(retry.continueImmediately)
        assertFalse(fixture.coordinator.isScopeBlocked(serverId.value, "user-1"))
        assertFalse(fixture.coordinator.isBlocked(serverId))
    }

    @Test
    fun onSessionClearedPreservesQueuedRowsAndRevokesStopConfirmations() = runTest {
        val fixture = newFixture()
        val op = enqueueFavorite(fixture.store, userId = "user-1")
        fixture.tokens.write(RealServerRepository.tokenKey(serverId), null)

        fixture.coordinator.onSessionCleared(serverId)

        assertEquals(1L, fixture.coordinator.currentSessionGeneration(serverId.value))
        assertEquals(listOf<Pair<String, ServerAuthIdentity>>(serverId.value to ServerAuthIdentity.LoggedOut), fixture.revokedEvents)
        // Row is preserved in SQLite on ordinary logout.
        assertEquals(op.id, fixture.store.operationById(op.id)?.id)
    }

    @Test
    fun discardServerDeletesRowsClearsBlocksAdvancesGenerationAndNotifiesWaiters() = runTest {
        val fixture = newFixture()
        val op = enqueueFavorite(fixture.store, userId = "user-1")
        fixture.coordinator.block(
            operation = op,
            detail = "401",
            storedSessionUserId = "user-1",
            expectedSessionGeneration = 0L,
        )
        assertTrue(fixture.coordinator.isBlocked(serverId))

        fixture.coordinator.discardServer(serverId)

        assertFalse(fixture.coordinator.isBlocked(serverId))
        assertFalse(fixture.coordinator.hasBlockedScopes())
        assertEquals(1L, fixture.coordinator.currentSessionGeneration(serverId.value))
        assertNull(fixture.store.operationById(op.id))
        assertEquals(listOf(serverId.value), fixture.discardedServers)
    }

    private data class Fixture(
        val store: PendingOperationStore,
        val settings: TestSettingsStore,
        val tokens: TestTokenStore,
        val coordinator: AuthBlockCoordinator,
        val revokedEvents: MutableList<Pair<String, ServerAuthIdentity>>,
        val discardedServers: MutableList<String>,
        val loggedBlocks: MutableList<Pair<Long, String>>,
    )
}

private suspend fun seedStoredSession(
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

private class TestSettingsStore : SettingsStore {
    private val values = mutableMapOf<String, String>()
    override suspend fun readString(key: String): String? = values[key]
    override suspend fun writeString(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
    override suspend fun readBoolean(key: String): Boolean? = null
    override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
}

private class TestTokenStore : TokenStore {
    private val values = mutableMapOf<String, String>()
    val invalidatedKeys = mutableListOf<String>()
    override suspend fun read(key: String): String? = values[key]
    override suspend fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
    override suspend fun invalidate(key: String) {
        invalidatedKeys += key
    }
}
