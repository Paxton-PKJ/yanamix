package me.paxton.yanamix.data.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.image.ServerImageRequestResolution
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.data.image.urlOwnershipPrefix
import me.paxton.yanamix.data.media.readStoredSession
import me.paxton.yanamix.data.playback.RealTrackSelectionRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * 分支 2 第 9 项：`emby.servers` 的所有读取方必须对同一份记录给出一致结论。
 *
 * 修复前四处读取各有一套 DTO，必填项不同：缺 `session.userName` 的记录让服务器仓储与会话读取解码失败，
 * 图片 token 解析与选轨却照常解析——同一份损坏数据一处报错、另一处继续把 token 交出去。
 */
class ServerRecordConsistencyTest {
    @Test
    fun recordMissingWriterRequiredFieldIsRejectedByEveryReader() = runTest {
        val settings = MemorySettingsStore().apply {
            values["emby.servers"] =
                """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u"}}]}"""
        }
        val tokens = MemoryTokenStore().apply { values[RealServerRepository.tokenKey(ServerId("s1"))] = "token-s1" }

        assertIs<DomainResult.Failure>(
            RealServerRepository(FakeAuthDatasourceForRecords(), settings, tokens, invalidateServerCache = {}).servers(),
        )
        assertFailsWith<SerializationException> { readStoredSession(ServerId("s1"), settings, tokens) }
        assertFailsWith<SerializationException> {
            ServerTokenResolver(settings, tokens).resolveRequest("https://one.test/Items/1/Images/Primary")
        }
        assertIs<DomainResult.Failure>(
            RealTrackSelectionRepository(settings).get(MediaRef(ServerId("s1"), MediaId("m1"))),
        )
    }

    @Test
    fun recordWrittenByLoginIsReadIdenticallyByEveryReader() = runTest {
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        val repository = RealServerRepository(FakeAuthDatasourceForRecords(), settings, tokens, invalidateServerCache = {})
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "demo", "secret", serverName = "One")),
        ).value
        val serverId = login.server.id

        val session = readStoredSession(serverId, settings, tokens)
        val image = assertIs<ServerImageRequestResolution.Authenticated>(
            ServerTokenResolver(settings, tokens).resolveRequest("https://one.test/Items/1/Images/Primary"),
        ).auth
        assertIs<DomainResult.Success<*>>(
            RealTrackSelectionRepository(settings).set(
                MediaRef(serverId, MediaId("m1")),
                me.paxton.yanamix.domain.playback.UserTrackSelection(audioTrackId = "2"),
            ),
        )

        assertEquals(login.profile.id, session?.user?.id)
        assertEquals("https://one.test", session?.serverUrl)
        assertEquals("One", session?.serverInfo?.serverName)
        assertEquals(serverId, image.serverId)
        assertEquals(login.profile.id, image.userId)
        assertEquals("One", image.serverName)
        // 选轨按 (server, user) 分键：写入的键证明它读到的是同一个 userId。
        assertEquals(setOf("trackSelection.${serverId.value}.${login.profile.id.value}"), settings.values.keys.filter { it.startsWith("trackSelection.") }.toSet())
    }

    @Test
    fun currentUserAuthFailureInvalidatesCachedTokenAndObservesExternalUpdate() = runTest {
        val settings = MemorySettingsStore()
        val backingTokens = MemoryTokenStore()
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        val observedTokens = mutableListOf<String?>()
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
                observedTokens += session.accessToken
                return if (session.accessToken == "token-1") {
                    DatasourceResult.Failure(DatasourceError.AuthenticationFailed("expired token"))
                } else {
                    DatasourceResult.Success(session)
                }
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
        )
        try {
            val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "demo", "pw")),
            ).value
            val serverId = login.server.id
            val tokenKey = RealServerRepository.tokenKey(serverId)

            // First restore uses cached "token-1", receives AuthenticationFailed, and invalidates cache.
            val failedRestore = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                repository.currentUser(serverId),
            ).value
            kotlin.test.assertNull(failedRestore)

            // Simulate external OS keyring update to a fresh token.
            backingTokens.values[tokenKey] = "token-2-external"

            // Next restore must re-read from backingTokens and succeed with the updated token.
            val recovered = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                repository.currentUser(serverId),
            ).value
            kotlin.test.assertNotNull(recovered)
            assertEquals("token-2-external", cachingTokens.read(tokenKey))
            assertEquals(listOf<String?>("token-1", "token-2-external"), observedTokens)
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun staleInFlightTokenReadCannotLeakOldTokenToNewIdentityOrOverwriteNewSessionOnAccountSwitchAndLogout() = runTest {
        val settings = MemorySettingsStore()
        val capturedOld = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseOld = kotlinx.coroutines.CompletableDeferred<Unit>()
        var suspendNextColdRead = false
        val backingTokens = object : TokenStore {
            val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? {
                val captured = values[key]
                if (suspendNextColdRead) {
                    suspendNextColdRead = false
                    capturedOld.complete(Unit)
                    releaseOld.await()
                }
                return captured
            }

            override suspend fun write(key: String, value: String?) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        val restoreStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseRestore = kotlinx.coroutines.CompletableDeferred<Unit>()
        var authCounter = 0
        val restoredTokens = mutableListOf<Pair<String, String?>>()
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val idx = ++authCounter
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$idx",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId("user-$idx"), "User $idx"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = "synthetic-token-$idx",
                    ),
                )
            }

            override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
                restoredTokens += session.user.id.value to session.accessToken
                if (session.user.id.value == "user-1") {
                    restoreStarted.complete(Unit)
                    releaseRestore.await()
                }
                return DatasourceResult.Success(session)
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            // 1. Login as user-1 ("synthetic-token-1").
            val login1 = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "u1", "pw1")),
            ).value
            val serverId = login1.server.id
            val tokenKey = RealServerRepository.tokenKey(serverId)

            // Start an old currentUser restore for user-1 and suspend it during network restore.
            val oldRestore = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repository.currentUser(serverId)
            }
            restoreStarted.await()

            // Force next token read to be a cold miss that captures "synthetic-token-1" and suspends.
            cachingTokens.invalidate(tokenKey)
            suspendNextColdRead = true
            val staleSessionReader = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                readStoredSession(serverId, settings, cachingTokens)
            }
            val staleImageReader = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveRequest("https://example.test/Items/1/Images/Primary")
            }
            capturedOld.await()
            // Advance cpuDispatcher so staleImageReader deterministically finishes selectOwner and
            // coalesces onto the same suspended token flight before account switch begins.
            testScheduler.runCurrent()

            // Detach the suspended old flight (e.g. via explicit invalidation) so account switch can complete
            // while the old delegate read remains suspended holding "synthetic-token-1".
            cachingTokens.invalidate(tokenKey)

            // 2. Complete account switch to user-2 ("synthetic-token-2") while old reads & old restore are suspended.
            val login2 = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "u2", "pw2")),
            ).value
            assertEquals("user-2", login2.profile.id.value)

            // 3. Release old token read and old restoreSession.
            releaseOld.complete(Unit)
            releaseRestore.complete(Unit)

            // Neither reader may pair user-2 with synthetic-token-1 or user-1 with synthetic-token-2.
            val resolvedSession = kotlin.test.assertNotNull(staleSessionReader.await())
            assertEquals("user-2", resolvedSession.user.id.value)
            assertEquals("synthetic-token-2", resolvedSession.accessToken)

            val resolvedImage = assertIs<ServerImageRequestResolution.Authenticated>(staleImageReader.await()).auth
            assertEquals("user-2", resolvedImage.userId.value)
            assertEquals("synthetic-token-2", resolvedImage.token)

            // Old restore must not overwrite user-2's persisted session; currentUser returns user-2 with synthetic-token-2.
            val oldRestoreResult = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                oldRestore.await(),
            ).value
            assertEquals("user-2", oldRestoreResult?.profile?.id?.value)
            assertEquals("synthetic-token-2", cachingTokens.read(tokenKey))

            // Confirm fresh currentUser uses user-2 + synthetic-token-2 (never synthetic-token-1).
            val freshUser = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                repository.currentUser(serverId),
            ).value
            assertEquals("user-2", freshUser?.profile?.id?.value)
            assertEquals(
                listOf<Pair<String, String?>>("user-1" to "synthetic-token-1", "user-2" to "synthetic-token-2"),
                restoredTokens,
            )

            // 4. Logout while a cold read is suspended after capturing "synthetic-token-2".
            val capturedLogoutOld = kotlinx.coroutines.CompletableDeferred<Unit>()
            val releaseLogoutOld = kotlinx.coroutines.CompletableDeferred<Unit>()
            val logoutBacking = object : TokenStore {
                val values = mutableMapOf(tokenKey to "synthetic-token-2")
                var calls = 0
                override suspend fun read(key: String): String? {
                    val captured = values[key]
                    if (++calls == 1) {
                        capturedLogoutOld.complete(Unit)
                        releaseLogoutOld.await()
                    }
                    return captured
                }

                override suspend fun write(key: String, value: String?) {
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
            me.paxton.yanamix.platform.api.storage.CachingTokenStore(logoutBacking).use { logoutCaching ->
                val logoutRepo = RealServerRepository(
                    datasource = datasource,
                    settingsStore = settings,
                    tokenStore = logoutCaching,
                    invalidateServerCache = {},
                )
                val staleLogoutReader = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    readStoredSession(serverId, settings, logoutCaching)
                }
                capturedLogoutOld.await()

                // Detach the suspended old flight so logout completes while the old delegate read still holds token-2.
                logoutCaching.invalidate(tokenKey)

                // Complete logout (clears token + session).
                assertIs<DomainResult.Success<Unit>>(logoutRepo.logout(serverId))
                releaseLogoutOld.complete(Unit)

                kotlin.test.assertNull(staleLogoutReader.await())
                kotlin.test.assertNull(logoutCaching.read(tokenKey))
                val postLogoutUser = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                    logoutRepo.currentUser(serverId),
                ).value
                kotlin.test.assertNull(postLogoutUser)
            }
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun concurrentReadersDuringPausedLoginRecordPublishNeverObserveMismatchedSessionOnCommit() = runTest {
        val publishPaused = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releasePublish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var pauseNextServersWrite = false
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && pauseNextServersWrite) {
                    pauseNextServersWrite = false
                    publishPaused.complete(Unit)
                    releasePublish.await()
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val backingTokens = MemoryTokenStore()
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        var authCounter = 0
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val idx = ++authCounter
                val suffix = if (idx == 1) "a" else "b"
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$suffix",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId("user-$suffix"), "User $suffix"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = "synthetic-token-$suffix",
                    ),
                )
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "ua", "pwa")),
            ).value
            val serverId = loginA.server.id

            // Pause writeRecords during login B after token B has already been written.
            pauseNextServersWrite = true
            val loginBDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "ub", "pwb"))
            }
            publishPaused.await()

            // Concurrently invoke all three read entry points while record B is not yet published.
            val storedSessionDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                readStoredSession(serverId, settings, cachingTokens)
            }
            val resolveRequestDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveRequest("https://example.test/Items/1/Images/Primary")
            }
            val resolveAllDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveAll()
            }
            testScheduler.runCurrent()

            releasePublish.complete(Unit)
            val loginB = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                loginBDeferred.await(),
            ).value
            assertEquals("user-b", loginB.profile.id.value)

            val session = storedSessionDeferred.await()
            if (session != null) {
                assertPairedSyntheticSession(session.user.id.value, session.accessToken)
            }
            when (val resolution = resolveRequestDeferred.await()) {
                is ServerImageRequestResolution.Authenticated ->
                    assertPairedSyntheticSession(resolution.auth.userId.value, resolution.auth.token)
                is ServerImageRequestResolution.Unavailable -> Unit
                ServerImageRequestResolution.Public -> kotlin.test.fail("Expected Authenticated or Unavailable, got Public")
            }
            val allAuth = resolveAllDeferred.await()
            allAuth.forEach { auth ->
                assertPairedSyntheticSession(auth.userId.value, auth.token)
            }
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun concurrentReadersDuringPausedLoginRecordPublishNeverObserveMismatchedSessionOnRollback() = runTest {
        val publishPaused = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releasePublish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var failNextServersWrite = false
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && failNextServersWrite) {
                    failNextServersWrite = false
                    publishPaused.complete(Unit)
                    releasePublish.await()
                    throw IllegalStateException("simulated emby.servers write failure")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val backingTokens = MemoryTokenStore()
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        var authCounter = 0
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val idx = ++authCounter
                val suffix = if (idx == 1) "a" else "b"
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$suffix",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId("user-$suffix"), "User $suffix"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = "synthetic-token-$suffix",
                    ),
                )
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "ua", "pwa")),
            ).value
            val serverId = loginA.server.id

            // Pause writeRecords during login B, then fail it so persistLogin rolls back to A.
            failNextServersWrite = true
            val loginBDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "ub", "pwb"))
            }
            publishPaused.await()

            val storedSessionDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                readStoredSession(serverId, settings, cachingTokens)
            }
            val resolveRequestDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveRequest("https://example.test/Items/1/Images/Primary")
            }
            val resolveAllDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveAll()
            }
            testScheduler.runCurrent()

            releasePublish.complete(Unit)
            assertIs<DomainResult.Failure>(loginBDeferred.await())

            val session = storedSessionDeferred.await()
            if (session != null) {
                assertPairedSyntheticSession(session.user.id.value, session.accessToken)
            }
            when (val resolution = resolveRequestDeferred.await()) {
                is ServerImageRequestResolution.Authenticated ->
                    assertPairedSyntheticSession(resolution.auth.userId.value, resolution.auth.token)
                is ServerImageRequestResolution.Unavailable -> Unit
                ServerImageRequestResolution.Public -> kotlin.test.fail("Expected Authenticated or Unavailable, got Public")
            }
            val allAuth = resolveAllDeferred.await()
            allAuth.forEach { auth ->
                assertPairedSyntheticSession(auth.userId.value, auth.token)
            }

            // After rollback completes, steady-state reads must see user-a + synthetic-token-a.
            val postRollbackSession = kotlin.test.assertNotNull(readStoredSession(serverId, settings, cachingTokens))
            assertEquals("user-a", postRollbackSession.user.id.value)
            assertEquals("synthetic-token-a", postRollbackSession.accessToken)
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun loginRollbackTokenWriteFailureWithSideEffectEvictsUnconfirmedTokenCache() = runTest {
        var failNextServersWrite = false
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && failNextServersWrite) {
                    failNextServersWrite = false
                    throw IllegalStateException("simulated emby.servers write failure")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        var failRollbackTokenWriteAfterDelete = false
        val backingTokens = object : TokenStore {
            val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                if (failRollbackTokenWriteAfterDelete && value == "synthetic-token-a") {
                    failRollbackTokenWriteAfterDelete = false
                    // Simulate OS keyring deleting existing token before throwing an error during rollback.
                    values.remove(key)
                    throw IllegalStateException("simulated keyring rollback failure after delete")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        var authCounter = 0
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val idx = ++authCounter
                val suffix = if (idx == 1) "a" else "b"
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$suffix",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId("user-$suffix"), "User $suffix"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = "synthetic-token-$suffix",
                    ),
                )
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "ua", "pwa")),
            ).value
            val serverId = loginA.server.id
            val tokenKey = RealServerRepository.tokenKey(serverId)

            // Login B writes synthetic-token-b (warming cache), fails writeRecords, then rollback token write
            // deletes the backing token before throwing.
            failNextServersWrite = true
            failRollbackTokenWriteAfterDelete = true
            val loginBResult = repository.login(
                me.paxton.yanamix.domain.repository.ServerLoginRequest("https://example.test", "ub", "pwb"),
            )
            assertIs<DomainResult.Failure>(loginBResult)

            // Unconfirmed cached "synthetic-token-b" must NOT be served as a valid credential!
            kotlin.test.assertNull(cachingTokens.read(tokenKey))
            kotlin.test.assertNull(readStoredSession(serverId, settings, cachingTokens))
            assertIs<ServerImageRequestResolution.Unavailable>(
                resolver.resolveRequest("https://example.test/Items/1/Images/Primary"),
            )
            assertEquals(emptyList(), resolver.resolveAll())
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun firstTokenWriteSideEffectBeforeErrorCompensatesAndQuarantinesIfRollbackFails() = runTest {
        val settings = MemorySettingsStore()
        var failFirstWriteAfterMutation = false
        var failRollbackBeforeMutation = false
        val backingTokens = object : TokenStore {
            val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                if (failFirstWriteAfterMutation && value == "synthetic-token-b") {
                    failFirstWriteAfterMutation = false
                    values[key] = value
                    throw IllegalStateException("simulated first token write failure after mutation")
                }
                if (failRollbackBeforeMutation && value == "synthetic-token-a") {
                    failRollbackBeforeMutation = false
                    throw IllegalStateException("simulated rollback failure before mutation")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val (uid, tok) = when (request.username) {
                    "ua" -> "user-a" to "synthetic-token-a"
                    "ub" -> "user-b" to "synthetic-token-b"
                    "uc" -> "user-c" to "synthetic-token-c"
                    else -> "user-other" to "synthetic-token-other"
                }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$uid",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(uid), "User $uid"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = tok,
                    ),
                )
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ua", "pwa")),
            ).value
            val loginOther = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://two.test", "uother", "pwother")),
            ).value
            val server1 = loginA.server.id
            val server2 = loginOther.server.id
            val tokenKey1 = RealServerRepository.tokenKey(server1)

            // Part 1: First write mutates backing store to B then throws, rollback succeeds -> restored to A.
            failFirstWriteAfterMutation = true
            val compensatedFailure = assertIs<DomainResult.Failure>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb")),
            )
            kotlin.test.assertTrue(
                compensatedFailure.error.toString().contains("simulated first token write failure after mutation"),
            )
            assertEquals("synthetic-token-a", backingTokens.values[tokenKey1])
            val restoredSession = kotlin.test.assertNotNull(readStoredSession(server1, settings, cachingTokens))
            assertEquals("user-a", restoredSession.user.id.value)
            assertEquals("synthetic-token-a", restoredSession.accessToken)

            // Part 2: First write mutates backing store to B then throws, AND rollback fails BEFORE changing backing store.
            failFirstWriteAfterMutation = true
            failRollbackBeforeMutation = true
            val unconfirmedFailure = assertIs<DomainResult.Failure>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb")),
            )
            val failureText = unconfirmedFailure.error.toString()
            kotlin.test.assertTrue(failureText.contains("simulated first token write failure after mutation"))
            kotlin.test.assertTrue(failureText.contains("token rollback failed"))
            // Backing store still holds B (we must NOT mask it by restoring old cache).
            assertEquals("synthetic-token-b", backingTokens.values[tokenKey1])

            // Cold reads after failure must NEVER pair A with B.
            cachingTokens.invalidate(tokenKey1)
            kotlin.test.assertNull(readStoredSession(server1, settings, cachingTokens))
            assertIs<ServerImageRequestResolution.Unavailable>(
                resolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
            )
            assertEquals(listOf(server2), resolver.resolveAll().map { it.serverId })
            kotlin.test.assertNull(
                assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                    repository.currentUser(server1),
                ).value,
            )

            // Recreated repository, resolver, and fresh CachingTokenStore on the same SettingsStore must still quarantine server1.
            me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens).use { freshTokens ->
                val freshRepo = RealServerRepository(
                    datasource = datasource,
                    settingsStore = settings,
                    tokenStore = freshTokens,
                    invalidateServerCache = {},
                    cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                )
                val freshResolver = ServerTokenResolver(
                    settingsStore = settings,
                    tokenStore = freshTokens,
                    cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                    ownershipPrefix = ::urlOwnershipPrefix,
                )
                kotlin.test.assertNull(readStoredSession(server1, settings, freshTokens))
                assertIs<ServerImageRequestResolution.Unavailable>(
                    freshResolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
                )
                assertEquals(listOf(server2), freshResolver.resolveAll().map { it.serverId })
                kotlin.test.assertNull(
                    assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                        freshRepo.currentUser(server1),
                    ).value,
                )

                // Server 2 remains unaffected.
                val otherSession = kotlin.test.assertNotNull(readStoredSession(server2, settings, freshTokens))
                assertEquals("user-other", otherSession.user.id.value)
                assertEquals("synthetic-token-other", otherSession.accessToken)
                val otherImage = assertIs<ServerImageRequestResolution.Authenticated>(
                    freshResolver.resolveRequest("https://two.test/Items/1/Images/Primary"),
                ).auth
                assertEquals("synthetic-token-other", otherImage.token)

                // Normal re-login recovers server1.
                val loginC = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                    freshRepo.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "uc", "pwc")),
                ).value
                assertEquals("user-c", loginC.profile.id.value)
                val recoveredSession = kotlin.test.assertNotNull(readStoredSession(server1, settings, freshTokens))
                assertEquals("user-c", recoveredSession.user.id.value)
                assertEquals("synthetic-token-c", recoveredSession.accessToken)
                val recoveredImage = assertIs<ServerImageRequestResolution.Authenticated>(
                    freshResolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
                ).auth
                assertEquals("user-c", recoveredImage.userId.value)
                assertEquals("synthetic-token-c", recoveredImage.token)
                assertEquals(setOf(server1, server2), freshResolver.resolveAll().map { it.serverId }.toSet())
            }
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun firstTokenWriteSideEffectBeforeCancellationCompensatesPropagatesCancellationAndQuarantinesIfRollbackFails() = runTest {
        val settings = MemorySettingsStore()
        var cancelFirstWriteAfterMutation = false
        var failRollbackBeforeMutation = false
        val backingTokens = object : TokenStore {
            val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                if (cancelFirstWriteAfterMutation && value == "synthetic-token-b") {
                    cancelFirstWriteAfterMutation = false
                    values[key] = value
                    throw kotlinx.coroutines.CancellationException("simulated first token write cancel after mutation")
                }
                if (failRollbackBeforeMutation && value == "synthetic-token-a") {
                    failRollbackBeforeMutation = false
                    throw IllegalStateException("simulated rollback failure after cancel")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val (uid, tok) = when (request.username) {
                    "ua" -> "user-a" to "synthetic-token-a"
                    "ub" -> "user-b" to "synthetic-token-b"
                    "uc" -> "user-c" to "synthetic-token-c"
                    else -> "user-other" to "synthetic-token-other"
                }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$uid",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(uid), "User $uid"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = tok,
                    ),
                )
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ua", "pwa")),
            ).value
            val loginOther = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://two.test", "uother", "pwother")),
            ).value
            val server1 = loginA.server.id
            val server2 = loginOther.server.id
            val tokenKey1 = RealServerRepository.tokenKey(server1)

            // Part 1: First write mutates backing store to B then throws CancellationException, rollback succeeds.
            cancelFirstWriteAfterMutation = true
            val cancel1 = assertFailsWith<kotlinx.coroutines.CancellationException> {
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb"))
            }
            kotlin.test.assertTrue(
                cancel1.message?.contains("simulated first token write cancel after mutation") == true ||
                    cancel1.cause?.message?.contains("simulated first token write cancel after mutation") == true,
            )
            assertEquals("synthetic-token-a", backingTokens.values[tokenKey1])
            val restoredSession = kotlin.test.assertNotNull(readStoredSession(server1, settings, cachingTokens))
            assertEquals("user-a", restoredSession.user.id.value)
            assertEquals("synthetic-token-a", restoredSession.accessToken)

            // Part 2: First write mutates backing store to B then throws CancellationException, AND rollback fails.
            cancelFirstWriteAfterMutation = true
            failRollbackBeforeMutation = true
            val cancel2 = assertFailsWith<kotlinx.coroutines.CancellationException> {
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb"))
            }
            val suppressed = cancel2.suppressedExceptions + (cancel2.cause?.suppressedExceptions ?: emptyList())
            kotlin.test.assertTrue(
                suppressed.any { it.message?.contains("simulated rollback failure after cancel") == true },
                "Expected rollback diagnostic attached to propagated CancellationException",
            )
            assertEquals("synthetic-token-b", backingTokens.values[tokenKey1])

            // Session must be explicitly unavailable across cold reads and recreated repo/resolver.
            cachingTokens.invalidate(tokenKey1)
            kotlin.test.assertNull(readStoredSession(server1, settings, cachingTokens))
            assertIs<ServerImageRequestResolution.Unavailable>(
                resolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
            )
            assertEquals(listOf(server2), resolver.resolveAll().map { it.serverId })

            // Normal re-login recovers server1.
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "uc", "pwc")),
            )
            val recovered = kotlin.test.assertNotNull(readStoredSession(server1, settings, cachingTokens))
            assertEquals("user-c", recovered.user.id.value)
            assertEquals("synthetic-token-c", recovered.accessToken)
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun serversWriteFailureWithRollbackFailingBeforeRestoringTokenQuarantinesSessionAcrossWaitingColdAndRecreatedReaders() = runTest {
        val publishPaused = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releasePublish = kotlinx.coroutines.CompletableDeferred<Unit>()
        var failNextServersWrite = false
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && failNextServersWrite) {
                    failNextServersWrite = false
                    publishPaused.complete(Unit)
                    releasePublish.await()
                    throw IllegalStateException("simulated emby.servers write failure")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        var failRollbackBeforeMutation = false
        val backingTokens = object : TokenStore {
            val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                if (failRollbackBeforeMutation && value == "synthetic-token-a") {
                    failRollbackBeforeMutation = false
                    // Rollback fails BEFORE modifying the backing store, leaving "synthetic-token-b" intact.
                    throw IllegalStateException("simulated keyring rollback failure before mutation")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val (uid, tok) = when (request.username) {
                    "ua" -> "user-a" to "synthetic-token-a"
                    "ub" -> "user-b" to "synthetic-token-b"
                    "uc" -> "user-c" to "synthetic-token-c"
                    else -> "user-other" to "synthetic-token-other"
                }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$uid",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(uid), "User $uid"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = tok,
                    ),
                )
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ua", "pwa")),
            ).value
            val loginOther = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://two.test", "uother", "pwother")),
            ).value
            val server1 = loginA.server.id
            val server2 = loginOther.server.id
            val tokenKey1 = RealServerRepository.tokenKey(server1)

            // Login B writes synthetic-token-b, pauses at emby.servers write, then fails emby.servers AND fails token rollback before mutation.
            failNextServersWrite = true
            failRollbackBeforeMutation = true
            val loginBDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb"))
            }
            publishPaused.await()

            // Launch waiting readers while mutation is in progress.
            val waitingStoredSession = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                readStoredSession(server1, settings, cachingTokens)
            }
            val waitingResolveRequest = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveRequest("https://one.test/Items/1/Images/Primary")
            }
            val waitingResolveAll = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                resolver.resolveAll()
            }
            testScheduler.runCurrent()

            releasePublish.complete(Unit)
            val loginBFailure = assertIs<DomainResult.Failure>(loginBDeferred.await())
            val failureText = loginBFailure.error.toString()
            kotlin.test.assertTrue(failureText.contains("simulated emby.servers write failure"))
            kotlin.test.assertTrue(failureText.contains("token rollback failed"))

            // Backing store still holds B while emby.servers still holds A.
            assertEquals("synthetic-token-b", backingTokens.values[tokenKey1])

            // 1. Waiting readers must NEVER observe (user-a, synthetic-token-b).
            kotlin.test.assertNull(waitingStoredSession.await())
            assertIs<ServerImageRequestResolution.Unavailable>(waitingResolveRequest.await())
            assertEquals(listOf(server2), waitingResolveAll.await().map { it.serverId })

            // 2. Post-failure cold reads must NEVER observe (user-a, synthetic-token-b).
            cachingTokens.invalidate(tokenKey1)
            kotlin.test.assertNull(readStoredSession(server1, settings, cachingTokens))
            assertIs<ServerImageRequestResolution.Unavailable>(
                resolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
            )
            assertEquals(listOf(server2), resolver.resolveAll().map { it.serverId })

            // 3. Recreated repository, resolver, and fresh CachingTokenStore on the same SettingsStore must still quarantine server1.
            me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens).use { freshTokens ->
                val freshRepo = RealServerRepository(
                    datasource = datasource,
                    settingsStore = settings,
                    tokenStore = freshTokens,
                    invalidateServerCache = {},
                    cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                )
                val freshResolver = ServerTokenResolver(
                    settingsStore = settings,
                    tokenStore = freshTokens,
                    cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                    ownershipPrefix = ::urlOwnershipPrefix,
                )
                kotlin.test.assertNull(readStoredSession(server1, settings, freshTokens))
                assertIs<ServerImageRequestResolution.Unavailable>(
                    freshResolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
                )
                assertEquals(listOf(server2), freshResolver.resolveAll().map { it.serverId })
                kotlin.test.assertNull(
                    assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                        freshRepo.currentUser(server1),
                    ).value,
                )

                // Server 2 remains unaffected.
                val otherSession = kotlin.test.assertNotNull(readStoredSession(server2, settings, freshTokens))
                assertEquals("user-other", otherSession.user.id.value)
                assertEquals("synthetic-token-other", otherSession.accessToken)
                val otherImage = assertIs<ServerImageRequestResolution.Authenticated>(
                    freshResolver.resolveRequest("https://two.test/Items/1/Images/Primary"),
                ).auth
                assertEquals("synthetic-token-other", otherImage.token)

                // 4. Normal re-login on server1 recovers it across all readers.
                val loginC = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                    freshRepo.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "uc", "pwc")),
                ).value
                assertEquals("user-c", loginC.profile.id.value)
                val recoveredSession = kotlin.test.assertNotNull(readStoredSession(server1, settings, freshTokens))
                assertEquals("user-c", recoveredSession.user.id.value)
                assertEquals("synthetic-token-c", recoveredSession.accessToken)
                val recoveredImage = assertIs<ServerImageRequestResolution.Authenticated>(
                    freshResolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
                ).auth
                assertEquals("user-c", recoveredImage.userId.value)
                assertEquals("synthetic-token-c", recoveredImage.token)
                assertEquals(setOf(server1, server2), freshResolver.resolveAll().map { it.serverId }.toSet())
            }
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun deleteServerAfterQuarantineSkipsRemoteLogoutAndPreservesQuarantineOnRollbackFailure() = runTest {
        var failNextServersWrite = false
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && failNextServersWrite) {
                    failNextServersWrite = false
                    throw IllegalStateException("simulated emby.servers write failure during delete")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        var failFirstWriteAfterMutation = false
        var failRollbackBeforeMutation = false
        val backingTokens = object : TokenStore {
            val values = mutableMapOf<String, String>()
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                if (failFirstWriteAfterMutation && value == "synthetic-token-b") {
                    failFirstWriteAfterMutation = false
                    values[key] = value
                    throw IllegalStateException("simulated first token write failure after mutation")
                }
                if (failRollbackBeforeMutation && value == "synthetic-token-a") {
                    failRollbackBeforeMutation = false
                    throw IllegalStateException("simulated rollback failure before mutation")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        var logoutCallCount = 0
        var mixedPairObserved = false
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val (uid, tok) = when (request.username) {
                    "ua" -> "user-a" to "synthetic-token-a"
                    "ub" -> "user-b" to "synthetic-token-b"
                    else -> "user-other" to "synthetic-token-other"
                }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$uid",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(uid), "User $uid"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = tok,
                    ),
                )
            }

            override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
                logoutCallCount += 1
                val expectedToken = when (session.user.id.value) {
                    "user-a" -> "synthetic-token-a"
                    "user-b" -> "synthetic-token-b"
                    "user-other" -> "synthetic-token-other"
                    else -> null
                }
                if (expectedToken == null || session.accessToken != expectedToken) {
                    mixedPairObserved = true
                }
                return DatasourceResult.Success(Unit)
            }
        }
        val repository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        val resolver = ServerTokenResolver(
            settingsStore = settings,
            tokenStore = cachingTokens,
            cpuDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            ownershipPrefix = ::urlOwnershipPrefix,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ua", "pwa")),
            ).value
            val loginOther = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://two.test", "uother", "pwother")),
            ).value
            val server1 = loginA.server.id
            val server2 = loginOther.server.id
            val tokenKey1 = RealServerRepository.tokenKey(server1)

            // Trigger first-write B side-effect + throw AND rollback A failing before mutating backing store.
            failFirstWriteAfterMutation = true
            failRollbackBeforeMutation = true
            assertIs<DomainResult.Failure>(
                repository.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb")),
            )
            assertEquals("synthetic-token-b", backingTokens.values[tokenKey1])

            // Confirm standard reads all treat server1 as unavailable.
            cachingTokens.invalidate(tokenKey1)
            kotlin.test.assertNull(readStoredSession(server1, settings, cachingTokens))
            assertIs<ServerImageRequestResolution.Unavailable>(
                resolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
            )
            assertEquals(listOf(server2), resolver.resolveAll().map { it.serverId })
            kotlin.test.assertNull(
                assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                    repository.currentUser(server1),
                ).value,
            )

            // 1. Failed deleteServer + rollback while quarantined must keep quarantine and make 0 remote logouts.
            failNextServersWrite = true
            assertIs<DomainResult.Failure>(repository.deleteServer(server1))
            assertEquals(0, logoutCallCount, "Failed delete of quarantined server must not call remote logout")
            kotlin.test.assertFalse(mixedPairObserved, "Mixed pair must never be passed to remote logout")
            kotlin.test.assertNull(readStoredSession(server1, settings, cachingTokens))
            assertIs<ServerImageRequestResolution.Unavailable>(
                resolver.resolveRequest("https://one.test/Items/1/Images/Primary"),
            )
            assertEquals(listOf(server2), resolver.resolveAll().map { it.serverId })
            kotlin.test.assertNull(
                assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                    repository.currentUser(server1),
                ).value,
            )

            // 2. Local deleteServer while quarantined succeeds locally, but MUST NOT send unconfirmed pair to network.
            assertIs<DomainResult.Success<Unit>>(repository.deleteServer(server1))
            assertEquals(0, logoutCallCount, "Deleting quarantined server must not call remote logout with unconfirmed credentials")
            kotlin.test.assertFalse(mixedPairObserved, "Mixed pair must never be passed to remote logout")
            assertEquals(
                listOf(server2),
                assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                    repository.servers(),
                ).value.map { it.id },
            )
            kotlin.test.assertNull(backingTokens.values[tokenKey1])

            // 3. Normal (confirmed) deleteServer still calls remote logout per existing contract.
            assertIs<DomainResult.Success<Unit>>(repository.deleteServer(server2))
            assertEquals(1, logoutCallCount, "Normal deleteServer must still call remote logout once")
            kotlin.test.assertFalse(mixedPairObserved, "Normal deleteServer must pass paired credentials to remote logout")
        } finally {
            cachingTokens.close()
        }
    }

    @Test
    fun secondRepositoryInstanceSharingSameStoreRespectsInFlightWriteBarrierAndSerializesMutations() = runTest {
        var pauseNextServersWrite = false
        var publishPaused = CompletableDeferred<Unit>()
        var releasePublish = CompletableDeferred<Unit>()
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && pauseNextServersWrite) {
                    pauseNextServersWrite = false
                    publishPaused.complete(Unit)
                    releasePublish.await()
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val backingTokens = MemoryTokenStore()
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        var restoreCallCount = 0
        var logoutCallCount = 0
        var mixedPairObserved = false
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                val (uid, tok) = when (request.username) {
                    "ua" -> "user-a" to "synthetic-token-a"
                    "ub" -> "user-b" to "synthetic-token-b"
                    "uc" -> "user-c" to "synthetic-token-c"
                    else -> "user-d" to "synthetic-token-d"
                }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$uid",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(uid), "User $uid"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = tok,
                    ),
                )
            }

            override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
                restoreCallCount += 1
                val expectedToken = when (session.user.id.value) {
                    "user-a" -> "synthetic-token-a"
                    "user-b" -> "synthetic-token-b"
                    "user-c" -> "synthetic-token-c"
                    else -> null
                }
                if (expectedToken == null || session.accessToken != expectedToken) {
                    mixedPairObserved = true
                }
                return DatasourceResult.Success(session)
            }

            override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
                logoutCallCount += 1
                val expectedToken = when (session.user.id.value) {
                    "user-a" -> "synthetic-token-a"
                    "user-b" -> "synthetic-token-b"
                    "user-c" -> "synthetic-token-c"
                    else -> null
                }
                if (expectedToken == null || session.accessToken != expectedToken) {
                    mixedPairObserved = true
                }
                return DatasourceResult.Success(Unit)
            }
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val repo1 = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = dispatcher,
        )
        val repo2 = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = dispatcher,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repo1.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ua", "pwa")),
            ).value
            val server1 = loginA.server.id

            // 1. repo1 logs in B; token B is written, paused before emby.servers is updated.
            pauseNextServersWrite = true
            val loginBDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo1.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb"))
            }
            publishPaused.await()

            // repo2 calls currentUser(server1) during repo1's in-flight mutation.
            val currentUserDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo2.currentUser(server1)
            }
            testScheduler.runCurrent()
            assertEquals(
                0,
                restoreCallCount,
                "Second repository instance must wait for in-flight write barrier before calling restoreSession",
            )
            kotlin.test.assertFalse(mixedPairObserved, "restoreSession must never receive mixed A record + B token")

            releasePublish.complete(Unit)
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(loginBDeferred.await())
            val currentUserResult = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
                currentUserDeferred.await(),
            ).value
            assertEquals("user-b", currentUserResult?.profile?.id?.value)
            assertEquals(1, restoreCallCount)
            kotlin.test.assertFalse(mixedPairObserved, "restoreSession must only receive paired credentials")

            // 2. repo1 logs in C paused mid-mutation; repo2 calls logout(server1) and deleteServer(server1).
            publishPaused = CompletableDeferred()
            releasePublish = CompletableDeferred()
            pauseNextServersWrite = true
            val loginCDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo1.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "uc", "pwc"))
            }
            publishPaused.await()

            val logoutDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo2.logout(server1)
            }
            val deleteDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo2.deleteServer(server1)
            }
            testScheduler.runCurrent()
            assertEquals(
                0,
                logoutCallCount,
                "Second repository instance logout/deleteServer must wait for in-flight write barrier",
            )
            kotlin.test.assertFalse(mixedPairObserved, "logout must never receive mixed B record + C token")

            releasePublish.complete(Unit)
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(loginCDeferred.await())
            assertIs<DomainResult.Success<Unit>>(logoutDeferred.await())
            assertIs<DomainResult.Success<Unit>>(deleteDeferred.await())
            kotlin.test.assertFalse(mixedPairObserved, "All cross-instance operations must only see paired credentials")
        } finally {
            releasePublish.complete(Unit)
            cachingTokens.close()
        }
    }

    @Test
    fun crossInstanceConcurrentLoginsDoNotInterleaveHalfStatesAndKeepNetworkOutsideLock() = runTest {
        var pauseNextServersWrite = false
        val publishPaused = CompletableDeferred<Unit>()
        val releasePublish = CompletableDeferred<Unit>()
        val authDStarted = CompletableDeferred<Unit>()
        val releaseAuthD = CompletableDeferred<Unit>()
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == ServerRecordStore.serversKey && pauseNextServersWrite) {
                    pauseNextServersWrite = false
                    publishPaused.complete(Unit)
                    releasePublish.await()
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val backingTokens = MemoryTokenStore()
        val cachingTokens = me.paxton.yanamix.platform.api.storage.CachingTokenStore(backingTokens)
        val datasource = object : FakeAuthDatasourceForRecords() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                if (request.username == "ud") {
                    authDStarted.complete(Unit)
                    releaseAuthD.await()
                }
                val (uid, tok) = when (request.username) {
                    "ua" -> "user-a" to "synthetic-token-a"
                    "ub" -> "user-b" to "synthetic-token-b"
                    "uc" -> "user-c" to "synthetic-token-c"
                    else -> "user-d" to "synthetic-token-d"
                }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "synthetic-session-$uid",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(uid), "User $uid"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = tok,
                    ),
                )
            }
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val repo1 = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = dispatcher,
        )
        val repo2 = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = cachingTokens,
            invalidateServerCache = {},
            cpuDispatcher = dispatcher,
        )
        try {
            val loginA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
                repo1.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ua", "pwa")),
            ).value
            val server1 = loginA.server.id
            val tokenKey1 = RealServerRepository.tokenKey(server1)

            // 1. repo1 starts login B and pauses after writing synthetic-token-b, before writing emby.servers.
            pauseNextServersWrite = true
            val loginBDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo1.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ub", "pwb"))
            }
            publishPaused.await()

            // 2. repo2 concurrently starts login C on the same server; it must NOT overwrite synthetic-token-b
            //    while repo1's mutation is in progress.
            val loginCDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo2.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "uc", "pwc"))
            }
            testScheduler.runCurrent()
            assertEquals(
                "synthetic-token-b",
                backingTokens.values[tokenKey1],
                "Cross-instance login C must not interleave token write while repo1 login B is mid-mutation",
            )

            releasePublish.complete(Unit)
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(loginBDeferred.await())
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(loginCDeferred.await())

            val finalSession = kotlin.test.assertNotNull(readStoredSession(server1, settings, cachingTokens))
            assertEquals("user-c", finalSession.user.id.value)
            assertEquals("synthetic-token-c", finalSession.accessToken)

            // 3. Network authenticate wait on repo2 stays outside the storage lock: repo1.servers() succeeds while repo2 is awaiting network.
            val loginDDeferred = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                repo2.login(me.paxton.yanamix.domain.repository.ServerLoginRequest("https://one.test", "ud", "pwd"))
            }
            authDStarted.await()
            val serversWhileAuthenticating = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repo1.servers(),
            ).value
            assertEquals(listOf(server1), serversWhileAuthenticating.map { it.id })
            releaseAuthD.complete(Unit)
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(loginDDeferred.await())
        } finally {
            releasePublish.complete(Unit)
            releaseAuthD.complete(Unit)
            cachingTokens.close()
        }
    }

    private fun assertPairedSyntheticSession(userId: String, token: String?) {
        val expectedToken = when (userId) {
            "user-a" -> "synthetic-token-a"
            "user-b" -> "synthetic-token-b"
            else -> kotlin.test.fail("Unexpected synthetic userId: $userId")
        }
        assertEquals(expectedToken, token, "Mismatched session snapshot: userId=$userId paired with unexpected token")
    }

    /** 只实现登录所需的认证调用；其余接口本测试不触达。 */
    private open class FakeAuthDatasourceForRecords : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()
        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> =
            DatasourceResult.Success(
                DatasourceAuthSession(
                    sessionId = "session-1",
                    serverId = request.serverId,
                    serverUrl = request.serverUrl,
                    user = DatasourceUser(UserId("user-1"), "Demo"),
                    authState = DatasourceAuthState.Authenticated,
                    accessToken = "token-1",
                ),
            )
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null
        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class MemorySettingsStore : SettingsStore {
        val values = mutableMapOf<String, String>()
        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }

    private class MemoryTokenStore : TokenStore {
        val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
