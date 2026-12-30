package me.paxton.yanamix.data.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.selectEffectiveUserStates
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerNameRequest
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.playback.testing.FakePlaybackReporter
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class PendingOperationSynchronizerTest {
    @Test
    fun queueObservabilityExplainsOfflineSkipAndPreservesRequestFailureDetail() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val failureMarker = "queue-request-detail-6b4f1d"
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.NetworkFailure(
                message = "request failed",
                cause = failureMarker,
            )
        }
        val monitor = ControlledNetworkMonitor(online = false)
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = monitor,
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput(
                "server-1",
                "user-1",
                "media-observability",
                PendingOperationKind.SetFavorite,
                "true",
            ),
        )

        synchronizer.drainOnce()

        assertEquals(0, datasource.favoriteCalls["server-1"] ?: 0)
        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.domain?.name == "Favorites" &&
                    entry.context.extras?.get("pending_operation.sync.status") == "skipped_offline" &&
                    entry.context.extras?.get("pending_operation.network_online") == "false" &&
                    (entry.message.contains("offline", ignoreCase = true) || entry.message.contains("离线"))
            },
            "An offline drain must leave a readable synchronizer log with the observed network verdict.",
        )

        monitor.setOnline(true)
        synchronizer.drainOnce()

        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.domain?.name == "Favorites" &&
                    entry.context.extras?.get("pending_operation.kind") == PendingOperationKind.SetFavorite.name &&
                    entry.context.extras?.get("pending_operation.sync.result") == "Retry" &&
                    entry.context.extras?.get("pending_operation.error_kind") == "NetworkFailure" &&
                    entry.context.extras?.get("pending_operation.error_detail")?.contains(failureMarker) == true
            },
            "A failed request must log its kind, disposition, error kind, and original error detail.",
        )
        syncScope.cancel()
    }

    /**
     * P5o.5b 主判据（ADR-0069 §4.8.5b）：进程重启后，行里持久化的未来 next_attempt_at 必须
     * 重新排上退避唤醒——退避唤醒原本是 scope.launch 的内存协程，进程退出即丢；重启落在退避
     * 窗口内时 drainBucket 对未到期桶头整桶静默 return，队列躺平到下一次 enqueue/网络翻转。
     */
    @Test
    fun startReschedulesPersistedFutureRetryAndDrainsWhenItElapses() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(database), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        // 种一行未来退避：enqueue → markInFlight → markRetry(next_attempt_at = 31_000)，模拟
        // 上个进程在 30s 退避窗口内被关闭（内存唤醒协程随进程消失，行里只剩持久化时刻）。
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-deferred", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val gate = CompletableDeferred<Unit>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration -> recordedDelays += duration; gate.await() },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        // 桶头未到期：启动那一发 wakeup 不得发出请求。
        assertNull(datasource.favoriteCalls["server-1"], "未到期的桶头不得在启动时发请求")
        // 重启必须按持久化的 next_attempt_at 重排退避唤醒（31_000 - 1_000 = 30s）。
        assertEquals(listOf(30.seconds), recordedDelays, "重启必须按持久化的 next_attempt_at 重排退避唤醒")

        now = 31_000L
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().isEmpty(), "唤醒到期后队列必须排空")
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5o.5b 护栏 a：已到期的行不排唤醒——启动那一发 wakeup 直接排空它们。 */
    @Test
    fun startDoesNotScheduleBackoffForAlreadyDueRetries() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-due", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 500L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { duration -> recordedDelays += duration },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertTrue(recordedDelays.isEmpty(), "已到期的行不得再排退避唤醒")
        assertEquals(1, datasource.favoriteCalls["server-1"], "启动一发即排空已到期行")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5o.5b 护栏 b：重排的唤醒到期后仍走 drainIfOnline 的网络门，不绕过。 */
    @Test
    fun rescheduledRetryStillWaitsForNetworkGate() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(database), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-offline-deferred", PendingOperationKind.SetFavorite, "true"))
        val id = store.pendingOperations().single().id
        store.markInFlight(id)
        store.markRetry(id, nextAttemptAtEpochMs = 31_000L, errorKind = "NetworkFailure", errorDetail = "fixture")

        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { now },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        now = 31_000L
        testScheduler.advanceUntilIdle()
        assertNull(datasource.favoriteCalls["server-1"], "离线时唤醒到期也不得发请求")

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "网络恢复后必须排空")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5o.5b 护栏 c：同一时刻只排一次唤醒（distinct），不得每个桶各起一个协程。 */
    @Test
    fun startSchedulesOneWakeupPerDistinctNextAttemptTime() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        var now = 1_000L
        val store = PendingOperationStore(YanamixCache(database), clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        // 两桶各一行同 31_000；第三行 45_000。
        listOf(
            Triple("media-a", "user-1", 31_000L),
            Triple("media-b", "user-2", 31_000L),
            Triple("media-c", "user-1", 45_000L),
        ).forEach { (entityId, userId, nextAttempt) ->
            store.enqueue(PendingOperationInput("server-1", userId, entityId, PendingOperationKind.SetFavorite, "true"))
            val id = store.pendingOperations().single { it.entityId == entityId }.id
            store.markInFlight(id)
            store.markRetry(id, nextAttemptAtEpochMs = nextAttempt, errorKind = "NetworkFailure", errorDetail = "fixture")
        }

        val datasource = MultiServerDatasource()
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { now },
            backoffDelay = { duration -> recordedDelays += duration },
        )
        synchronizer.start()
        testScheduler.advanceUntilIdle()

        assertEquals(
            listOf(30.seconds, 44.seconds),
            recordedDelays.sorted(),
            "同一时刻只排一次唤醒：distinct 时刻各一条，不是每行一条",
        )
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun authenticationFailureBlocksWholeServerKeepsRowsAndSessionUpdateResumesOnlyThatServer() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens)

        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired")
            favoriteFailures["server-2"] = null
            reporter("server-1").watchStateResult = DatasourceResult.Success(Unit)
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-favorite", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-2", "user-2", "media-other", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()

        assertTrue(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertEquals(1, datasource.favoriteCalls["server-2"])
        assertEquals(1, store.pendingOperations().count { it.serverId == "server-1" })
        assertTrue(store.failedByBucket("server-1", "user-1", "media-favorite").isEmpty())

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-watched", PendingOperationKind.SetWatched, WatchStatus.Watched.name))
        testScheduler.advanceUntilIdle()
        assertEquals(0, datasource.reporter("server-1").watchStates.size)
        assertEquals(2, store.pendingOperations().count { it.serverId == "server-1" })

        datasource.favoriteFailures["server-1"] = null
        synchronizer.onSessionUpdated(ServerId("server-1"))
        testScheduler.advanceUntilIdle()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertEquals(1, datasource.reporter("server-1").watchStates.size)
        assertEquals(WatchStatus.Watched, datasource.reporter("server-1").watchStates.single().status)
        assertTrue(store.pendingOperations().none { it.serverId == "server-1" })
        assertTrue(store.failedByBucket("server-1", "user-1", "media-favorite").isEmpty())
        assertTrue(store.failedByBucket("server-1", "user-1", "media-watched").isEmpty())

        synchronizer.stop()
        syncScope.cancel()
    }

    // 分支 2 第 8 项（替代 legacy ADR-0068 §8 的 401/403 同一服务器级 Blocked）：权限不足靠重新登录解决不了，
    // 403 只让该操作失败（可见、可重试/丢弃），不暂停服务器上的其它写入。修复前本用例断言的是相反契约，
    // 改为现状后在 isBlocked 处红。
    @Test
    fun permissionDeniedFailsOnlyThatOperationWithoutBlockingTheServer() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.PermissionDenied("forbidden")
        }
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-2", PendingOperationKind.SetWatched, WatchStatus.Watched.name))

        synchronizer.drainOnce()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")), "403 不得阻塞服务器")
        val failed = store.failedByBucket("server-1", "user-1", "media-1").single()
        assertEquals("PermissionDenied", failed.lastErrorKind)
        assertTrue(store.pendingOperations().isEmpty(), "同服务器的其它操作继续发送")
        assertEquals(1, datasource.reporter("server-1").watchStates.size)
    }

    // 分支 2 第 2 项：同一服务器上旧用户 A 留有队列行、用户 B 已登录。修复前 A 的行以 user mismatch 把整台服务器
    // 加入阻塞集，B 的桶在分桶过滤或 process 入口被跳过（favoriteCalls 为 null），isBlocked 为 true；
    // 每次会话更新清除后 A 的行又会把整台服务器重新阻塞。
    @Test
    fun residualRowsOfAnotherUserBlockOnlyThatUserAndNotTheLoggedInUser() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        // server-1 当前登录的是 user-2（B）。
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"," +
                "\"session\":{\"sessionId\":\"session-b\",\"userId\":\"user-2\",\"userName\":\"B\"}}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-b")
        val datasource = MultiServerDatasource()
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-a", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-1", "user-2", "media-b", PendingOperationKind.SetFavorite, "true"))

        synchronizer.drainOnce()

        assertEquals(1, datasource.favoriteCalls["server-1"], "B 的收藏必须发出")
        assertFalse(synchronizer.isBlocked(ServerId("server-1")), "A 的残留行不得让当前登录的 B 被拦")
        val remaining = store.pendingOperations().single()
        assertEquals("user-1", remaining.userId)
        assertEquals("Blocked", remaining.lastErrorKind)

        // B 之后的新写入同样不被 A 的残留行阻塞；会话更新后 A 的行再次判为 mismatch 也只阻塞 A 自己。
        synchronizer.onSessionUpdated(ServerId("server-1"))
        store.enqueue(PendingOperationInput("server-1", "user-2", "media-c", PendingOperationKind.SetFavorite, "true"))
        synchronizer.drainOnce()
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(listOf("user-1"), store.pendingOperations().map { it.userId })
    }

    // 分支 2 第 2 项：对外阻塞集按当前持久会话重算。重启时持久 Blocked 行属于另一用户 → 首次排空后不再算作
    // 当前登录受阻；当前用户随后登出（无会话）→ 该服务器重新进入对外阻塞集，主动操作会被引向登录。
    @Test
    fun blockedServerProjectionFollowsTheStoredSessionAcrossRestartAndLogout() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"," +
                "\"session\":{\"sessionId\":\"session-b\",\"userId\":\"user-2\",\"userName\":\"B\"}}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-b")
        val residual = store.enqueue(PendingOperationInput("server-1", "user-1", "media-a", PendingOperationKind.SetFavorite, "true"))
        store.markInFlight(residual.id)
        store.markBlocked(residual.id, errorKind = "Blocked", errorDetail = "previous user")
        val synchronizer = PendingOperationSynchronizer(
            store, MultiServerDatasource(), settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )

        synchronizer.drainOnce()
        assertFalse(synchronizer.isBlocked(ServerId("server-1")), "另一用户的持久 Blocked 行不得让当前登录的 B 受阻")

        // B 登出：记录保留、session 清空（RealServerRepository.logout 的本地形态）。
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), null)
        synchronizer.drainOnce()
        assertTrue(synchronizer.isBlocked(ServerId("server-1")), "无会话时服务器上仍有受阻意图，必须对外可见")
    }

    // 分支 2 第 4 项补充：删除服务器时已在途的请求随后返回 401，不得把已删除服务器重新加入阻塞集。
    @Test
    fun lateAuthenticationFailureAfterServerDiscardDoesNotReblock() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val requestEntered = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val datasource = object : MultiServerDatasource() {
            override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> {
                favoriteCalls[session.serverId.value] = (favoriteCalls[session.serverId.value] ?: 0) + 1
                requestEntered.complete(Unit)
                releaseResponse.await()
                return DatasourceResult.Failure(DatasourceError.InvalidSession("expired"))
            }
        }
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        val drain = backgroundScope.launch { synchronizer.drainOnce() }
        requestEntered.await()

        synchronizer.discardServer(ServerId("server-1"))
        releaseResponse.complete(Unit)
        drain.join()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(emptySet(), synchronizer.blockedServers.value)
        assertTrue(store.pendingOperations().isEmpty())
    }

    // 分支 2 第 4 项补充：读会话期间服务器被删除（记录已移除 → 读到缺会话），旧判定不得阻塞已删除服务器。
    // 依赖「代际在读会话之前捕获」；捕获移到读会话之后时本测试红。
    @Test
    fun sessionMissingObservedDuringServerDiscardDoesNotReblock() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = GatedSettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings.delegate, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        settings.armServersGate()
        val drain = backgroundScope.launch { synchronizer.drainOnce() }
        settings.entered.await()

        synchronizer.discardServer(ServerId("server-1"))
        settings.delegate.writeString("emby.servers", "{\"servers\":[]}")
        settings.release.complete(Unit)
        drain.join()

        assertNull(datasource.favoriteCalls["server-1"])
        assertEquals(emptySet(), synchronizer.blockedServers.value)
        assertTrue(store.pendingOperations().isEmpty())
    }

    @Test
    fun blockedMarkerSurvivesReplacementAndRestartUntilSessionUpdateClearsIt() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val input = PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true")
        val failing = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired")
        }
        val first = PendingOperationSynchronizer(
            store, failing, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        store.enqueue(input)
        first.drainOnce()
        assertEquals("Blocked", store.pendingOperations().single().lastErrorKind)

        // A newer local value for the same coalesce key must not erase the only durable server-block marker.
        store.enqueue(input.copy(payload = "false"))
        assertEquals("Blocked", store.pendingOperations().single().lastErrorKind)

        val succeeding = MultiServerDatasource()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val restarted = PendingOperationSynchronizer(
            store, succeeding, settings, tokens, ControlledNetworkMonitor(true), syncScope,
            clock = { 2_000L }, backoffDelay = { _ -> },
        )
        restarted.drainOnce()
        assertTrue(restarted.isBlocked(ServerId("server-1")))
        assertEquals(null, succeeding.favoriteCalls["server-1"])

        restarted.onSessionUpdated(ServerId("server-1"))
        testScheduler.advanceUntilIdle()
        restarted.drainOnce()
        assertEquals(1, succeeding.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().isEmpty())
        syncScope.cancel()
    }

    @Test
    fun sessionUpdateAtBlockNotificationCannotLeaveAStaleMarkerForRestart() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            YanamixCache.Schema.create(database)
            val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
            val settings = MemorySettingsStore()
            val tokens = MemoryTokenStore()
            seedSessions(settings, tokens, onlyServer1 = true)
            val server = ServerId("server-1")
            val failing = MultiServerDatasource().apply {
                favoriteFailures[server.value] = DatasourceError.InvalidSession("old session")
            }
            lateinit var synchronizer: PendingOperationSynchronizer
            val loginFinished = CompletableDeferred<Unit>()
            val logger = object : AppLogger {
                override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                    val status = context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS)
                    if (status != LogContext.PENDING_OPERATION_STATUS_BLOCKED) return
                    // 旧实现此时已发布内存阻塞，drainBucket 却还未提交 SQL。用同步入口精确插入登录，
                    // 随后模拟在下一轮唤醒前退出，避免定时器或调度运气决定是否复现。
                    backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        synchronizer.onSessionUpdated(server)
                        loginFinished.complete(Unit)
                    }
                }
            }
            synchronizer = PendingOperationSynchronizer(
                store, failing, settings, tokens, ControlledNetworkMonitor(true), backgroundScope, logger = logger,
            )
            store.enqueue(PendingOperationInput(server.value, "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
            synchronizer.drainOnce()
            assertTrue(loginFinished.isCompleted)
            assertFalse(synchronizer.isBlocked(server))
            assertNull(store.pendingOperations().single().lastErrorKind)

            val succeeding = MultiServerDatasource()
            val restarted = PendingOperationSynchronizer(
                store, succeeding, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            )
            restarted.drainOnce()
            assertEquals(1, succeeding.favoriteCalls[server.value])
            assertTrue(store.pendingOperations().isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun oldSessionAuthenticationResponseCannotReblockAfterSessionUpdate() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val requestEntered = CompletableDeferred<Unit>()
        val releaseOldResponse = CompletableDeferred<Unit>()
        val datasource = object : MultiServerDatasource() {
            override suspend fun setFavorite(
                session: DatasourceAuthSession,
                ref: MediaRef,
                favorite: Boolean,
            ): DatasourceResult<Unit> {
                val call = (favoriteCalls[session.serverId.value] ?: 0) + 1
                favoriteCalls[session.serverId.value] = call
                if (call == 1) {
                    requestEntered.complete(Unit)
                    releaseOldResponse.await()
                    return DatasourceResult.Failure(DatasourceError.InvalidSession("old session"))
                }
                return DatasourceResult.Success(Unit)
            }
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(true), syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        synchronizer.start()
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        requestEntered.await()

        synchronizer.onSessionUpdated(ServerId("server-1"))
        releaseOldResponse.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun manualRetryUsesNetworkGateAndEventuallyDrainsAfterReturningOnline() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource().also {
            it.favoriteFailures["server-1"] = DatasourceError.ResponseFailure("gone", 404)
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, monitor, syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        synchronizer.start()
        val operation = store.enqueue(PendingOperationInput("server-1", "user-1", "media-retry", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"])
        assertEquals(PendingOperationState.Failed, store.failedByBucket("server-1", "user-1", "media-retry").single().state)

        datasource.favoriteFailures["server-1"] = null
        monitor.setOnline(false)
        assertTrue(store.retryFailed(operation.id) is PendingOperationStore.FailedRetryResult.Requeued)
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "offline retry must not send a request")
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-retry"))

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()
        assertEquals(2, datasource.favoriteCalls["server-1"])
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-retry"))
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun progressReplaysAfterWatchedAndConfirmationMatchesLatestOverlayIntent() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )

        store.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-1", PendingOperationKind.SetWatched, WatchStatus.Watched.name,
            ),
        )
        store.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-1", PendingOperationKind.SetProgress,
                progressPayload(positionMs = 20_000L, durationMs = 60_000L, lastPlayedEpochMs = 2_000L),
            ),
        )

        val effectiveBeforeSync = cache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(20_000L, effectiveBeforeSync.playback_position_ms)

        synchronizer.drainOnce()

        val reporter = datasource.reporter("server-1")
        assertEquals(listOf(20_000L), reporter.progresses.map { it.position.inWholeMilliseconds })
        assertEquals(listOf(WatchStatus.Watched), reporter.watchStates.map { it.status })
        assertTrue(store.pendingOperations().isEmpty())
        val confirmed = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-1"))
            .executeAsOne()
        assertEquals(20_000L, confirmed.playback_position_ms)
        assertEquals(60_000L, confirmed.playback_duration_ms)
        assertEquals(2_000L, confirmed.last_played_epoch_ms)

        val secondDatabase = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(secondDatabase)
        val secondCache = YanamixCache(secondDatabase)
        val secondStore = PendingOperationStore(secondCache, clock = { 1_000L })
        val secondDatasource = MultiServerDatasource()
        val secondSynchronizer = PendingOperationSynchronizer(
            secondStore, secondDatasource, settings, tokens, ControlledNetworkMonitor(true), backgroundScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        secondStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-2", PendingOperationKind.SetProgress,
                progressPayload(positionMs = 10_000L, durationMs = 60_000L, lastPlayedEpochMs = 2_000L),
            ),
        )
        secondStore.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-2", PendingOperationKind.SetWatched, WatchStatus.Watched.name,
            ),
        )
        val watchedBeforeSync = secondCache.cachedMediaUserStateQueries
            .selectEffectiveUserStates("server-1", "user-1", listOf("media-2"))
            .executeAsOne()
        assertNull(watchedBeforeSync.playback_position_ms)
        secondSynchronizer.drainOnce()
        val watchedConfirmed = secondCache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-2"))
            .executeAsOne()
        assertNull(watchedConfirmed.playback_position_ms)
        assertEquals(WatchStatus.Watched.name, watchedConfirmed.watched_status)
    }

    @Test
    fun offlineProgressMakesNoRequestAndConvergesWhenNetworkReturns() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        store.enqueue(
            PendingOperationInput(
                "server-1", "user-1", "media-offline", PendingOperationKind.SetProgress,
                progressPayload(positionMs = 15_000L, durationMs = 60_000L, lastPlayedEpochMs = 2_000L),
            ),
        )
        testScheduler.advanceUntilIdle()

        assertEquals(0, datasource.reporter("server-1").progresses.size)
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-offline"))

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()

        assertEquals(1, datasource.reporter("server-1").progresses.size)
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-offline"))
        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun offlineReportStopReplaysAfterEarlierProgressAndConfirmsCacheOnReconnect() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = false)
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = syncScope,
            clock = { 5_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()
        store.enqueueProgress(
            me.paxton.yanamix.datasource.api.PlaybackProgressReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-stop"),
                position = 15_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 2_000L,
        )
        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-stop"),
                position = 45_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                playSessionId = "ps-1",
                mediaSourceId = "ms-1",
            ),
            lastPlayedEpochMs = 3_000L,
        )
        testScheduler.advanceUntilIdle()

        assertEquals(0, datasource.reporter("server-1").stops.size)
        assertEquals(2L, store.countByBucket("server-1", "user-1", "media-stop"))

        monitor.setOnline(true)
        testScheduler.advanceUntilIdle()

        val reporter = datasource.reporter("server-1")
        assertEquals(listOf(15_000L), reporter.progresses.map { it.position.inWholeMilliseconds })
        val stop = reporter.stops.single()
        assertEquals(45_000L, stop.position.inWholeMilliseconds)
        assertEquals(60_000L, stop.duration?.inWholeMilliseconds)
        assertEquals("ps-1", stop.playSessionId)
        assertEquals("ms-1", stop.mediaSourceId)
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-stop"))

        val confirmed = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-stop"))
            .executeAsOne()
        assertEquals(45_000L, confirmed.playback_position_ms)
        assertEquals(60_000L, confirmed.playback_duration_ms)
        assertEquals(3_000L, confirmed.last_played_epoch_ms)

        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun reportStopAppliesTransientRetryBackoffAndAuthBlockHandling() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val reporter = datasource.reporter("server-1")
        val recordedDelays = mutableListOf<kotlin.time.Duration>()
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 1_000L },
            backoffDelay = { delayDuration -> recordedDelays += delayDuration },
        )

        store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-retry"),
                position = 20_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 1_000L,
        )

        // Transient 503 schedules backoff retry.
        reporter.stopResult = DatasourceResult.Failure(DatasourceError.ResponseFailure("unavailable", statusCode = 503))
        synchronizer.drainOnce()
        val afterTransient = store.pendingOperations().single()
        assertEquals("ResponseFailure", afterTransient.lastErrorKind)
        assertTrue(afterTransient.nextAttemptAtEpochMs != null && afterTransient.nextAttemptAtEpochMs > 1_000L)

        // 401 blocks server until session updated.
        val database2 = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database2)
        val store2 = PendingOperationStore(YanamixCache(database2), clock = { 1_000L })
        val datasource2 = MultiServerDatasource()
        datasource2.reporter("server-1").stopResult = DatasourceResult.Failure(DatasourceError.InvalidSession("expired"))
        val synchronizer2 = PendingOperationSynchronizer(
            store = store2,
            datasource = datasource2,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        store2.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-auth"),
                position = 20_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 1_000L,
        )
        synchronizer2.drainOnce()
        assertTrue(synchronizer2.isBlocked(ServerId("server-1")))
        assertEquals("Blocked", store2.pendingOperations().single().lastErrorKind)
    }

    @Test
    fun awaitStopConfirmationHandlesEarlyCompletionRaceOfflineImmediateFailureAndPostStopReconciliationWithoutSubscriber() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val store = PendingOperationStore(cache, clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = true)
        val busEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                busEvents += event
            }
        }
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { 5_000L },
            backoffDelay = { _ -> },
            logger = null,
            dataChangeBus = bus,
        )

        // Scenario #5: Synchronizer finishes BEFORE waiter registers -> awaitStopConfirmation still returns Success!
        val stop1 = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-race"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                playSessionId = "ps-race",
            ),
            lastPlayedEpochMs = 4_000L,
            clientPlaybackSessionId = "client-race-1",
            onCommitted = {
                synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId)
            },
        )
        synchronizer.drainOnce()
        val raceResult = synchronizer.awaitStopConfirmation(
            StopConfirmationKey(stop1.id, "server-1", "user-1", "client-race-1"),
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(raceResult)
        // Post-stop reconciliation event emitted without fabricating watched_status locally.
        assertEquals(
            listOf<me.paxton.yanamix.domain.repository.DataChangeEvent>(
                me.paxton.yanamix.domain.repository.DataChangeEvent.PlaybackProgressChanged(
                    MediaRef(ServerId("server-1"), me.paxton.yanamix.domain.id.MediaId("media-race")),
                ),
            ),
            busEvents,
        )
        val confirmedRace = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-race"))
            .executeAsOne()
        assertEquals(50_000L, confirmedRace.playback_position_ms)
        assertNull(confirmedRace.watched_status)

        // Option A + Scenario #11: Offline stop fails awaitStopConfirmation immediately (no wait for network),
        // and later reconnect replay updates cache & emits reconciliation without active subscriber.
        monitor.setOnline(false)
        val stopOffline = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-offline-confirm"),
                position = 58_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = 4_500L,
            clientPlaybackSessionId = "client-offline-1",
        )
        val offlineConfirm = synchronizer.awaitStopConfirmation(
            StopConfirmationKey(stopOffline.id, "server-1", "user-1", "client-offline-1"),
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(offlineConfirm)
        assertEquals(1L, store.countByBucket("server-1", "user-1", "media-offline-confirm"))

        // Reconnect replays queued stop even with no active UI subscriber.
        monitor.setOnline(true)
        synchronizer.drainOnce()
        assertEquals(0L, store.countByBucket("server-1", "user-1", "media-offline-confirm"))
        val confirmedOffline = cache.cachedMediaUserStateQueries
            .selectByMediaIds("server-1", "user-1", listOf("media-offline-confirm"))
            .executeAsOne()
        assertEquals(58_000L, confirmedOffline.playback_position_ms)
        assertNull(confirmedOffline.watched_status)
        assertEquals(2, busEvents.size)
    }

    @Test
    fun historicalStopPayloadWithoutPlaySessionIdAndLostResponseResendWorkCleanly() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        var now = 1_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val reporter = datasource.reporter("server-1")
        // Throwing DataChangeBus proves reconciliation emission failure never retroactively fails stop.
        val throwingBus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                error("bus listener exploded")
            }
        }
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { now },
            backoffDelay = { _ -> },
            logger = null,
            dataChangeBus = throwingBus,
        )

        // Scenario #8: Historical ReportStop payload without playSessionId / clientPlaybackSessionId.
        val legacyStop = store.enqueue(
            PendingOperationInput(
                serverId = "server-1",
                userId = "user-1",
                entityId = "media-legacy-stop",
                kind = PendingOperationKind.ReportStop,
                payload = """{"positionMs":32000,"durationMs":60000,"lastPlayedEpochMs":1000}""",
            ),
        )

        // Scenario #4: First attempt sends to server, response is lost (network failure) -> retry -> resend succeeds.
        reporter.stopResult = DatasourceResult.Failure(DatasourceError.NetworkFailure("response lost"))
        synchronizer.drainOnce()
        assertEquals(1, reporter.stops.size)
        assertNull(reporter.stops.single().playSessionId)
        val afterLoss = store.operationById(legacyStop.id)
        assertNotNull(afterLoss)
        assertEquals(PendingOperationState.Pending, afterLoss.state)

        // Advance clock past backoff and succeed on resend (at-least-once delivery).
        now = (afterLoss.nextAttemptAtEpochMs ?: now) + 1L
        reporter.stopResult = DatasourceResult.Success(Unit)
        synchronizer.drainOnce()

        assertEquals(2, reporter.stops.size)
        assertNull(reporter.stops.last().playSessionId)
        assertNull(store.operationById(legacyStop.id))
        assertEquals(
            32_000L,
            cache.cachedMediaUserStateQueries
                .selectByMediaIds("server-1", "user-1", listOf("media-legacy-stop"))
                .executeAsOne()
                .playback_position_ms,
        )
    }

    @Test
    fun awaitStopConfirmationFailsImmediatelyWhenEarlierBucketOperationIsInRetryBackoff() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 5_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            backoffDelay = { _ -> CompletableDeferred<Unit>().await() },
        )

        val fav = store.enqueue(
            PendingOperationInput(
                serverId = "server-1",
                userId = "user-1",
                entityId = "media-bucket-backoff",
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        store.markInFlight(fav.id)
        store.markRetry(
            id = fav.id,
            nextAttemptAtEpochMs = now + 60_000L,
            errorKind = "NetworkFailure",
            errorDetail = "earlier op transient failure",
        )

        val stop = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-bucket-backoff"),
                position = 55_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "client-bucket-backoff",
        )

        val awaitDeferred = async {
            synchronizer.awaitStopConfirmation(
                StopConfirmationKey(stop.id, "server-1", "user-1", "client-bucket-backoff"),
            )
        }
        runCurrent()
        assertTrue(awaitDeferred.isCompleted, "awaitStopConfirmation must not hang behind backed-off bucket head")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(awaitDeferred.await())
    }

    @Test
    fun awaitStopConfirmationResolvesFailureOnPostRegistrationCancelClearSupersedeOfflineAuthBlockDiscardAndClose() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 5_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            backoffDelay = { _ -> },
        )

        fun stopReport(mediaId: String, posMs: Long = 50_000L) =
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId(mediaId),
                position = posMs.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            )

        // 1. Post-registration cancelPending -> must fail (row disappearance is NOT success).
        val sCancel = store.enqueueStop(stopReport("media-post-cancel"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-cancel")
        val waitCancel = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(sCancel.id, "server-1", "user-1", "c-cancel"))
        }
        runCurrent()
        assertFalse(waitCancel.isCompleted)
        assertTrue(store.cancelPending(sCancel.id))
        runCurrent()
        assertTrue(waitCancel.isCompleted, "Waiter must resolve after cancelPending")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitCancel.await())

        // 2. Post-registration clearQueue -> must fail.
        val sClear = store.enqueueStop(stopReport("media-post-clear"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-clear")
        val waitClear = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(sClear.id, "server-1", "user-1", "c-clear"))
        }
        runCurrent()
        assertFalse(waitClear.isCompleted)
        assertEquals(1, store.clearQueue())
        runCurrent()
        assertTrue(waitClear.isCompleted, "Waiter must resolve after clearQueue")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitClear.await())

        // 3. Post-registration coalesce replacement (superseded by newer ReportStop) -> must fail.
        val sOld = store.enqueueStop(stopReport("media-post-replace", 40_000L), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-old")
        val waitOld = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(sOld.id, "server-1", "user-1", "c-old"))
        }
        runCurrent()
        assertFalse(waitOld.isCompleted)
        store.enqueueStop(stopReport("media-post-replace", 55_000L), lastPlayedEpochMs = now + 100L, clientPlaybackSessionId = "c-new")
        runCurrent()
        assertTrue(waitOld.isCompleted, "Waiter must resolve when superseded by newer ReportStop")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitOld.await())
        store.clearQueue()

        // 4. Post-registration offline -> must fail.
        val sOffline = store.enqueueStop(stopReport("media-post-offline"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-offline")
        val waitOffline = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(sOffline.id, "server-1", "user-1", "c-offline"))
        }
        runCurrent()
        assertFalse(waitOffline.isCompleted)
        monitor.setOnline(false)
        runCurrent()
        assertTrue(waitOffline.isCompleted, "Waiter must resolve when network transitions offline")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitOffline.await())
        monitor.setOnline(true)
        store.clearQueue()

        // 5. Post-registration discardServer -> must fail.
        val sDiscard = store.enqueueStop(stopReport("media-post-discard"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-discard")
        val waitDiscard = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(sDiscard.id, "server-1", "user-1", "c-discard"))
        }
        runCurrent()
        assertFalse(waitDiscard.isCompleted)
        synchronizer.discardServer(ServerId("server-1"))
        runCurrent()
        assertTrue(waitDiscard.isCompleted, "Waiter must resolve on discardServer")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitDiscard.await())

        // 6. Post-registration close() and calling awaitStopConfirmation after close() -> must fail.
        val sClose = store.enqueueStop(stopReport("media-post-close"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-close")
        val waitClose = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(sClose.id, "server-1", "user-1", "c-close"))
        }
        runCurrent()
        assertFalse(waitClose.isCompleted)
        synchronizer.close()
        runCurrent()
        assertTrue(waitClose.isCompleted, "Waiter must resolve on synchronizer.close()")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitClose.await())

        val afterClose = synchronizer.awaitStopConfirmation(StopConfirmationKey(sClose.id, "server-1", "user-1", "c-close"))
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(afterClose)
    }

    @Test
    fun awaitStopConfirmationFailsWithoutReconciliationWhenCompleteStopReturnsFalse() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 5_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession): me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport): DatasourceResult<Unit> {
                        stopEntered.complete(Unit)
                        releaseStop.await()
                        return DatasourceResult.Success(Unit)
                    }
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) = DatasourceResult.Success(Unit)
                }
        }
        val busEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                busEvents += event
            }
        }
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = backgroundScope,
            clock = { now },
            backoffDelay = { _ -> },
            logger = null,
            dataChangeBus = bus,
        )

        val stop = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-complete-false"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-complete-false",
        )
        val waitJob = async {
            synchronizer.awaitStopConfirmation(
                StopConfirmationKey(stop.id, "server-1", "user-1", "c-complete-false"),
            )
        }
        val drainJob = async { synchronizer.drainOnce() }
        stopEntered.await()

        // Delete the InFlight row while HTTP stop is in flight so store.completeStop returns false.
        store.deleteByServer("server-1")
        releaseStop.complete(Unit)
        drainJob.await()
        runCurrent()

        assertTrue(waitJob.isCompleted, "Waiter must resolve when completeStop returns false")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitJob.await())
        assertEquals(emptyList(), busEvents)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun awaitStopConfirmationFailsWhenEarlierBucketOpEntersBackoffOrScopeBlocksAndReleasesOutcomes() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 5_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            backoffDelay = { _ -> CompletableDeferred<Unit>().await() },
        )

        fun stopReport(mediaId: String) = me.paxton.yanamix.datasource.api.PlaybackStopReport(
            serverId = ServerId("server-1"),
            userId = me.paxton.yanamix.domain.id.UserId("user-1"),
            mediaId = me.paxton.yanamix.domain.id.MediaId(mediaId),
            position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
            duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
        )

        // 1. Earlier op in same bucket enters retry backoff AFTER ReportStop waiter registered.
        datasource.favoriteFailures["server-1"] = DatasourceError.NetworkFailure("transient")
        store.enqueue(
            PendingOperationInput(
                serverId = "server-1",
                userId = "user-1",
                entityId = "media-dynamic-backoff",
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        val stopBehind = store.enqueueStop(stopReport("media-dynamic-backoff"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-dyn")
        val waitBehind = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(stopBehind.id, "server-1", "user-1", "c-dyn"))
        }
        runCurrent()
        assertFalse(waitBehind.isCompleted)

        synchronizer.drainOnce()
        runCurrent()
        assertTrue(waitBehind.isCompleted, "Waiter must resolve when earlier op in bucket enters retry backoff")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitBehind.await())
        store.clearQueue()

        // 2. Another op in the same (serverId, userId) scope hits 401 -> scope blocks -> waiter fails immediately.
        datasource.favoriteFailures["server-1"] = DatasourceError.InvalidSession("401")
        val stopsBeforeAuth = datasource.reporter("server-1").stops.size
        store.enqueue(
            PendingOperationInput(
                serverId = "server-1",
                userId = "user-1",
                entityId = "media-other-auth",
                kind = PendingOperationKind.SetFavorite,
                payload = "true",
            ),
        )
        val stopAuth = store.enqueueStop(stopReport("media-auth-wait"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-auth")
        val waitAuth = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(stopAuth.id, "server-1", "user-1", "c-auth"))
        }
        runCurrent()
        assertFalse(waitAuth.isCompleted)

        synchronizer.drainOnce()
        runCurrent()
        assertTrue(waitAuth.isCompleted, "Waiter must resolve when user scope becomes auth-blocked")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitAuth.await())
        assertEquals(stopsBeforeAuth, datasource.reporter("server-1").stops.size, "Blocked scope must prevent sending stopAuth")
        store.clearQueue()
        synchronizer.onSessionUpdated(ServerId("server-1"))
        datasource.favoriteFailures.remove("server-1")

        // 3. completedStopOutcomes release conditions:
        // (a) Early confirmation before registration is retained strictly for registered wait intent,
        // then released on consumption (all counts == 0).
        val earlyStop = store.enqueueStop(
            stopReport("media-early-release"),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-early",
            onCommitted = {
                synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId)
            },
        )
        synchronizer.drainOnce()
        assertEquals(1, synchronizer.completedStopOutcomeCountForTest())
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(
            synchronizer.awaitStopConfirmation(StopConfirmationKey(earlyStop.id, "server-1", "user-1", "c-early")),
        )
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())

        // (b) Manual stop (no wait intent registered) never accumulates in completedStopOutcomes.
        val manualStop = store.enqueueStop(
            stopReport("media-manual-unawaited"),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-manual",
        )
        synchronizer.drainOnce()
        assertNull(store.operationById(manualStop.id))
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())

        // (c) stop() fails active waiters and clears outcomes.
        val stopOnStop = store.enqueueStop(stopReport("media-on-stop"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-stop")
        val waitOnStop = async {
            synchronizer.awaitStopConfirmation(StopConfirmationKey(stopOnStop.id, "server-1", "user-1", "c-stop"))
        }
        runCurrent()
        assertFalse(waitOnStop.isCompleted)
        synchronizer.stop()
        runCurrent()
        assertTrue(waitOnStop.isCompleted)
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitOnStop.await())
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun accountSwitchOnSameServerWhileStopIsInFlightDoesNotConfirmOldAccount() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)

        val stopInFlightEntered = CompletableDeferred<Unit>()
        val stopInFlightGate = CompletableDeferred<Unit>()
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession): me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport): DatasourceResult<Unit> =
                        DatasourceResult.Success(Unit)

                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport): DatasourceResult<Unit> =
                        DatasourceResult.Success(Unit)

                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport): DatasourceResult<Unit> {
                        if (report.userId.value == "user-1") {
                            stopInFlightEntered.complete(Unit)
                            stopInFlightGate.await()
                        }
                        return DatasourceResult.Success(Unit)
                    }

                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport): DatasourceResult<Unit> =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
        )

        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-acct-switch"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-user-a",
        )
        val keyA = StopConfirmationKey(stopA.id, "server-1", "user-1", "c-user-a")
        val waitA = async { synchronizer.awaitStopConfirmation(keyA) }
        val drainJob = async { synchronizer.drainOnce() }
        stopInFlightEntered.await()

        // Switch same server-1 from user-1 (A) to user-2 (B) and notify synchronizer while A's stop is in flight.
        val server1AsUserB = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1-b\",\"userId\":\"user-2\",\"userName\":\"Bob\"}}"
        settings.writeString("emby.servers", "{\"servers\":[$server1AsUserB]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-user-2")
        synchronizer.onSessionUpdated(ServerId("server-1"))
        runCurrent()

        // Release A's late HTTP success response.
        stopInFlightGate.complete(Unit)
        drainJob.await()
        runCurrent()

        val resultA = assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            waitA.await(),
            "Old account A's late stop success after switching to B must NEVER confirm auto-next",
        )
        assertIs<me.paxton.yanamix.domain.error.DomainError.Unauthorized>(resultA.error)
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            synchronizer.awaitStopConfirmation(keyA),
            "Post-completion awaitStopConfirmation for switched-out account A must also fail",
        )
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun revokedWaitIntentAfterAccountSwitchCannotResurrectWhenSwitchingBackBeforeLateHttp() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_500L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val stopInFlightEntered = CompletableDeferred<Unit>()
        val stopInFlightGate = CompletableDeferred<Unit>()
        var gateFirstStop = true
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport): DatasourceResult<Unit> {
                        if (gateFirstStop) {
                            gateFirstStop = false
                            stopInFlightEntered.complete(Unit)
                            stopInFlightGate.await()
                        }
                        return DatasourceResult.Success(Unit)
                    }
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
        )

        // Production onCommitted registers wait intent for A BEFORE awaitStopConfirmation is called.
        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-resurrect"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-resurrect-a",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val keyA = StopConfirmationKey(stopA.id, "server-1", "user-1", "c-resurrect-a")

        // Let A's HTTP reportStop go in-flight without entering awaitStopConfirmation yet.
        val drainJob = async { synchronizer.drainOnce() }
        stopInFlightEntered.await()

        // Switch server-1 to user-2 (B) and complete onSessionUpdated (revokes A's intent).
        val server1AsUserB = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1-b\",\"userId\":\"user-2\",\"userName\":\"Bob\"}}"
        settings.writeString("emby.servers", "{\"servers\":[$server1AsUserB]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-user-2")
        synchronizer.onSessionUpdated(ServerId("server-1"))
        runCurrent()

        // Now caller calls awaitStopConfirmation(keyA) AFTER A's intent was revoked.
        val waitA = async { synchronizer.awaitStopConfirmation(keyA) }
        runCurrent()

        // Switch server-1 BACK to user-1 (A) and release A's original HTTP response.
        seedSessions(settings, tokens, onlyServer1 = true)
        synchronizer.onSessionUpdated(ServerId("server-1"))
        runCurrent()

        stopInFlightGate.complete(Unit)
        drainJob.await()
        runCurrent()

        val resultA = assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            waitA.await(),
            "Revoked wait intent for A must NOT resurrect into Confirmed after switching B -> A",
        )
        assertIs<me.paxton.yanamix.domain.error.DomainError.Unauthorized>(resultA.error)
        // Old operation A itself still durably completed.
        assertNull(store.operationById(stopA.id))
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())

        // Normal early-arrival confirmation for a brand-new stop under A still works.
        val freshStopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-fresh-a"),
                position = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now + 100L,
            clientPlaybackSessionId = "c-fresh-a",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        synchronizer.drainOnce()
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(
            synchronizer.awaitStopConfirmation(StopConfirmationKey(freshStopA.id, "server-1", "user-1", "c-fresh-a")),
            "Normal early-arrival stop confirmation for new session must still succeed",
        )
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun accountSwitchAfterHttpSuccessBeforeCompleteStopCommitDoesNotConfirmOrEmitReconciliationToNewAccount() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_800L
        val beforeCompleteStopEntered = CompletableDeferred<Unit>()
        val beforeCompleteStopRelease = CompletableDeferred<Unit>()
        var armNextStorageDispatch = false
        val gatedStorageContext = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                if (armNextStorageDispatch) {
                    armNextStorageDispatch = false
                    backgroundScope.launch {
                        beforeCompleteStopEntered.complete(Unit)
                        beforeCompleteStopRelease.await()
                        block.run()
                    }
                } else {
                    block.run()
                }
            }
        }
        val store = PendingOperationStore(cache, clock = { now }, storageContext = gatedStorageContext)
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val reconciliationEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                reconciliationEvents += event
            }
        }
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport): DatasourceResult<Unit> {
                        // Arm storage gate right as HTTP succeeds so completeStop pauses before committing.
                        armNextStorageDispatch = true
                        return DatasourceResult.Success(Unit)
                    }
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            dataChangeBus = bus,
        )

        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-commit-window"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-commit-window-a",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val keyA = StopConfirmationKey(stopA.id, "server-1", "user-1", "c-commit-window-a")
        val waitA = async { synchronizer.awaitStopConfirmation(keyA) }
        runCurrent()

        val drainJob = async { synchronizer.drainOnce() }
        beforeCompleteStopEntered.await()

        // HTTP has succeeded, completeStop has NOT committed yet -> switch server-1 to user-2 (B).
        val server1AsUserB = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1-b\",\"userId\":\"user-2\",\"userName\":\"Bob\"}}"
        settings.writeString("emby.servers", "{\"servers\":[$server1AsUserB]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-user-2")
        val switchJob = async { synchronizer.onSessionUpdated(ServerId("server-1")) }
        runCurrent()

        // Release completeStop commit.
        beforeCompleteStopRelease.complete(Unit)
        drainJob.await()
        switchJob.await()
        runCurrent()

        val resultA = assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            waitA.await(),
            "Account switch after HTTP success and before completeStop commit must fail A's wait",
        )
        assertIs<me.paxton.yanamix.domain.error.DomainError.Unauthorized>(resultA.error)
        assertTrue(
            reconciliationEvents.isEmpty(),
            "Must NOT emit old account A's PlaybackProgressChanged reconciliation event to new account B: $reconciliationEvents",
        )
        assertNull(store.operationById(stopA.id), "A's durable stop row still completes cleanly")
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun lateStopSuccessAfterLogoutDoesNotConfirmAutoNextOrEmitReconciliation() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_900L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val reconciliationEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                reconciliationEvents += event
            }
        }
        val stopInFlightEntered = CompletableDeferred<Unit>()
        val stopInFlightGate = CompletableDeferred<Unit>()
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport): DatasourceResult<Unit> {
                        stopInFlightEntered.complete(Unit)
                        stopInFlightGate.await()
                        return DatasourceResult.Success(Unit)
                    }
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            dataChangeBus = bus,
        )
        synchronizer.onSessionUpdated(ServerId("server-1"))

        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-logout"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-logout-a",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val keyA = StopConfirmationKey(stopA.id, "server-1", "user-1", "c-logout-a")
        val waitA = async { synchronizer.awaitStopConfirmation(keyA) }
        val drainJob = async { synchronizer.drainOnce() }
        stopInFlightEntered.await()

        val serverRepository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            invalidateServerCache = {},
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(
            serverRepository.logout(ServerId("server-1")),
        )
        assertNull(tokens.read(RealServerRepository.tokenKey(ServerId("server-1"))))

        stopInFlightGate.complete(Unit)
        drainJob.await()
        runCurrent()

        assertNull(store.operationById(stopA.id), "Completed remote stop row must still be dequeued")
        val resultA = assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            waitA.await(),
            "Late stop success after logout must NOT confirm auto-next",
        )
        assertIs<me.paxton.yanamix.domain.error.DomainError.Unauthorized>(resultA.error)
        assertTrue(
            reconciliationEvents.isEmpty(),
            "Must NOT emit PlaybackProgressChanged reconciliation event after logout: $reconciliationEvents",
        )
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun wiredLogoutImmediatelyRevokesInFlightWaiterPreservesQueueAndBlocksResurrection() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_920L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val reconciliationEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                reconciliationEvents += event
            }
        }
        val stopInFlightEntered = CompletableDeferred<Unit>()
        val stopInFlightGate = CompletableDeferred<Unit>()
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport): DatasourceResult<Unit> {
                        stopInFlightEntered.complete(Unit)
                        stopInFlightGate.await()
                        return DatasourceResult.Success(Unit)
                    }
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            dataChangeBus = bus,
        )
        synchronizer.onSessionUpdated(ServerId("server-1"))

        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-logout-wired"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-logout-wired-a",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val keyA = StopConfirmationKey(stopA.id, "server-1", "user-1", "c-logout-wired-a")
        val waitA = async { synchronizer.awaitStopConfirmation(keyA) }
        val drainJob = async { synchronizer.drainOnce() }
        stopInFlightEntered.await()

        // Queue another pending stop after drainOnce has enumerated buckets to confirm ordinary logout keeps queued rows.
        val queuedUnstarted = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-logout-preserved"),
                position = 10_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now + 1L,
            clientPlaybackSessionId = "c-logout-preserved",
        )

        val serverRepository = RealServerRepository(
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            invalidateServerCache = {},
            cpuDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            onSessionCleared = { synchronizer.onSessionCleared(it) },
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(
            serverRepository.logout(ServerId("server-1")),
        )
        assertNull(tokens.read(RealServerRepository.tokenKey(ServerId("server-1"))))
        runCurrent()

        // Immediately revoked on logout commit — does NOT wait for the in-flight HTTP response!
        assertTrue(waitA.isCompleted, "Logout commit must immediately fail the active stop waiter")
        val resultA = assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(waitA.await())
        assertIs<me.paxton.yanamix.domain.error.DomainError.Unauthorized>(resultA.error)
        // Ordinary logout must preserve queued rows (does not discard pending operations).
        assertNotNull(store.operationById(stopA.id))
        assertNotNull(store.operationById(queuedUnstarted.id))

        // Releasing the late HTTP response while logged out completes the row without reconciliation.
        stopInFlightGate.complete(Unit)
        drainJob.await()
        runCurrent()

        assertNull(store.operationById(stopA.id))
        assertNotNull(store.operationById(queuedUnstarted.id), "Ordinary logout must preserve unrelated queued operations")
        assertTrue(
            reconciliationEvents.isEmpty(),
            "Logged-out late stop completion must not emit reconciliation events: $reconciliationEvents",
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            synchronizer.awaitStopConfirmation(keyA),
        )
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun staleOnSessionUpdatedCannotOverwriteNewerAccountAndBreakNewAccountConfirmation() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_950L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val firstReadEntered = CompletableDeferred<Unit>()
        val firstReadRelease = CompletableDeferred<Unit>()
        var gateFirstTokenRead = true
        val gatedTokens = object : me.paxton.yanamix.platform.api.storage.TokenStore by tokens {
            override suspend fun read(key: String): String? {
                val value = tokens.read(key)
                if (gateFirstTokenRead) {
                    gateFirstTokenRead = false
                    firstReadEntered.complete(Unit)
                    firstReadRelease.await()
                }
                return value
            }
        }
        val reconciliationEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                reconciliationEvents += event
            }
        }
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = true)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = gatedTokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            dataChangeBus = bus,
        )

        // Enqueue an awaited stop for A so we also verify A's old wait cannot resurrect.
        val stopA = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-stale-a"),
                position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-stale-a",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val keyA = StopConfirmationKey(stopA.id, "server-1", "user-1", "c-stale-a")

        // Start A's onSessionUpdated; its first TokenStore.read captures A and pauses.
        val staleUpdateA = async { synchronizer.onSessionUpdated(ServerId("server-1")) }
        firstReadEntered.await()

        // While A's read is paused, switch to B and run B's onSessionUpdated to completion.
        val server1AsUserB = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1-b\",\"userId\":\"user-2\",\"userName\":\"Bob\"}}"
        settings.writeString("emby.servers", "{\"servers\":[$server1AsUserB]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-user-2")
        synchronizer.onSessionUpdated(ServerId("server-1"))

        // Now release A's stale read and let A's onSessionUpdated finish.
        firstReadRelease.complete(Unit)
        staleUpdateA.await()

        // Order 1: B early-arrival (register -> drain -> await).
        val stopBEarly = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-2"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-b-early"),
                position = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now + 10L,
            clientPlaybackSessionId = "c-b-early",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        synchronizer.drainOnce()
        assertNull(store.operationById(stopBEarly.id))
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(
            synchronizer.awaitStopConfirmation(
                StopConfirmationKey(stopBEarly.id, "server-1", "user-2", "c-b-early"),
            ),
            "B's early-arrival stop confirmation must succeed even after stale A onSessionUpdated finishes",
        )
        assertEquals(
            listOf(me.paxton.yanamix.domain.id.MediaId("media-b-early")),
            reconciliationEvents.map { (it as me.paxton.yanamix.domain.repository.DataChangeEvent.PlaybackProgressChanged).ref.mediaId },
        )

        // Order 2: B waiter-first (register -> await -> drain).
        val stopBWaiter = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-2"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-b-waiter"),
                position = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now + 20L,
            clientPlaybackSessionId = "c-b-waiter",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val waitB = async {
            synchronizer.awaitStopConfirmation(
                StopConfirmationKey(stopBWaiter.id, "server-1", "user-2", "c-b-waiter"),
            )
        }
        runCurrent()
        synchronizer.drainOnce()
        assertNull(store.operationById(stopBWaiter.id))
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Success<Unit>>(
            waitB.await(),
            "B's waiter-first stop confirmation must succeed",
        )
        assertEquals(
            listOf(
                me.paxton.yanamix.domain.id.MediaId("media-b-early"),
                me.paxton.yanamix.domain.id.MediaId("media-b-waiter"),
            ),
            reconciliationEvents.map { (it as me.paxton.yanamix.domain.repository.DataChangeEvent.PlaybackProgressChanged).ref.mediaId },
        )

        // A's old wait intent still cannot resurrect.
        val resultA = assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            synchronizer.awaitStopConfirmation(keyA),
            "A's revoked wait intent must never resurrect",
        )
        assertIs<me.paxton.yanamix.domain.error.DomainError.Unauthorized>(resultA.error)
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun revokingNaturalStopForAutoNextDoesNotSuppressReconciliationForOtherMediaOfSameAccount() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 6_980L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val reconciliationEvents = mutableListOf<me.paxton.yanamix.domain.repository.DataChangeEvent>()
        val bus = object : me.paxton.yanamix.domain.repository.DataChangeBus {
            override val events = kotlinx.coroutines.flow.MutableSharedFlow<me.paxton.yanamix.domain.repository.DataChangeEvent>()
            override fun emit(event: me.paxton.yanamix.domain.repository.DataChangeEvent) {
                reconciliationEvents += event
            }
        }
        val datasource = object : BaseDatasource() {
            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport) =
                        DatasourceResult.Success(Unit)
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport) =
                        DatasourceResult.Success(Unit)
                }
        }
        val monitor = ControlledNetworkMonitor(online = false)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
            dataChangeBus = bus,
        )
        synchronizer.onSessionUpdated(ServerId("server-1"))

        // Offline: enqueue manual stop for A's media X (no confirmation wait registered).
        val stopX = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-x"),
                position = 30_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-manual-x",
        )
        // Offline: enqueue natural-completion stop for A's media Y (with confirmation wait registered).
        val stopY = store.enqueueStop(
            me.paxton.yanamix.datasource.api.PlaybackStopReport(
                serverId = ServerId("server-1"),
                userId = me.paxton.yanamix.domain.id.UserId("user-1"),
                mediaId = me.paxton.yanamix.domain.id.MediaId("media-y"),
                position = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
                duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
            ),
            lastPlayedEpochMs = now + 10L,
            clientPlaybackSessionId = "c-natural-y",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )

        // Before draining, switch to B and notify, then switch back to A and notify.
        val server1AsUserB = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1-b\",\"userId\":\"user-2\",\"userName\":\"Bob\"}}"
        settings.writeString("emby.servers", "{\"servers\":[$server1AsUserB]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-user-2")
        synchronizer.onSessionUpdated(ServerId("server-1"))

        seedSessions(settings, tokens, onlyServer1 = true)
        synchronizer.onSessionUpdated(ServerId("server-1"))

        // Go online and drain under A's valid session.
        monitor.setOnline(true)
        synchronizer.drainOnce()

        assertNull(store.operationById(stopX.id), "Manual stop X must complete and dequeue")
        assertNull(store.operationById(stopY.id), "Natural stop Y must complete and dequeue")
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            synchronizer.awaitStopConfirmation(
                StopConfirmationKey(stopY.id, "server-1", "user-1", "c-natural-y"),
            ),
            "Y's revoked auto-next wait must NOT succeed after switching A -> B -> A",
        )
        val reconciledMediaIds = reconciliationEvents.map {
            (it as me.paxton.yanamix.domain.repository.DataChangeEvent.PlaybackProgressChanged).ref.mediaId.value
        }
        assertEquals(
            1,
            reconciledMediaIds.count { it == "media-x" },
            "Manual stop X must trigger remote truth reconciliation exactly once; actual=$reconciledMediaIds",
        )
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest())
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())
        assertEquals(0, synchronizer.activeStopWaiterCountForTest())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun lateReplayAfterOfflineReturnAndRestartedStopsDoNotLeakCompletedOutcomes() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val cache = YanamixCache(database)
        val now = 7_000L
        val store = PendingOperationStore(cache, clock = { now })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val monitor = ControlledNetworkMonitor(online = false)
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = monitor,
            scope = backgroundScope,
            clock = { now },
        )

        fun stopReport(mediaId: String) = me.paxton.yanamix.datasource.api.PlaybackStopReport(
            serverId = ServerId("server-1"),
            userId = me.paxton.yanamix.domain.id.UserId("user-1"),
            mediaId = me.paxton.yanamix.domain.id.MediaId(mediaId),
            position = 50_000L.let { kotlin.time.Duration.parse("${it}ms") },
            duration = 60_000L.let { kotlin.time.Duration.parse("${it}ms") },
        )

        // 1. Offline natural-completion stops across multiple media (wait intent registered):
        // awaitStopConfirmation returns Failure immediately and releases its wait intent.
        val offline1 = store.enqueueStop(
            stopReport("media-off-1"),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-off-1",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        val offline2 = store.enqueueStop(
            stopReport("media-off-2"),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-off-2",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            synchronizer.awaitStopConfirmation(StopConfirmationKey(offline1.id, "server-1", "user-1", "c-off-1")),
        )
        assertIs<me.paxton.yanamix.domain.error.DomainResult.Failure>(
            synchronizer.awaitStopConfirmation(StopConfirmationKey(offline2.id, "server-1", "user-1", "c-off-2")),
        )
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest())

        // 2. Manual stops cancelled via cancelPending / clearQueue leave zero tracking residue.
        val manualCancel = store.enqueueStop(stopReport("media-manual-cancel"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-mc")
        assertTrue(store.cancelPending(manualCancel.id))
        store.enqueueStop(stopReport("media-manual-clear"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-mcl")
        // Clear only the manual-clear stop by cancelling it; then verify clearQueue on another server/bucket.
        val switchedStop = store.enqueueStop(
            stopReport("media-switched"),
            lastPlayedEpochMs = now,
            clientPlaybackSessionId = "c-sw",
            onCommitted = { synchronizer.registerExpectedStopConfirmation(it.id, it.serverId, it.userId) },
        )
        synchronizer.cancelExpectedStopConfirmation(switchedStop.id)

        // 3. Restarted / recovered stop persisted before this synchronizer started (nobody awaits it).
        store.enqueueStop(stopReport("media-recovered"), lastPlayedEpochMs = now, clientPlaybackSessionId = "c-rec")

        // 4. Network returns and synchronizer replays all remaining stops.
        monitor.setOnline(true)
        synchronizer.drainOnce()
        assertEquals(0, synchronizer.completedStopOutcomeCountForTest(), "Unawaited late replays & recovered stops must not leak outcomes")
        assertEquals(0, synchronizer.awaitedStopIntentCountForTest(), "No stale wait intents may remain after replay")
        assertEquals(0, synchronizer.activeStopWaiterCountForTest(), "No active waiters may remain")
    }

    /**
     * P5p.5a 主判据（ADR-0068 v1.13）：任何一次操作的**落库**异常不得杀死消费协程——
     * 请求已成功、completeX 落库失败时：留 commit_failed 日志（含异常原文）、行保持 InFlight、
     * 下一次唤醒（入队/网络翻转/退避）经 recoverInFlight 重置后重发（HTTP 幂等）。
     * 红：HEAD 无任何 catch ⇒ 工作协程死亡，第二条永不发送。
     */
    @Test
    fun commitFailureAfterSuccessfulRequestKeepsWorkerAliveAndRetriesOnNextWakeup() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val logger = RecordingLogger()
        // 入队留证日志在 store 侧（.5a #4），logger 必须传给 store。
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L }, logger = logger)
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val workerFailures = mutableListOf<Throwable>()
        val syncScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, throwable -> workerFailures += throwable },
        )
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(online = true), syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> }, logger = logger,
        )
        synchronizer.start()
        // 让第一次 completeFavorite（is_favorite=1 的 userState 写入）落库失败：请求已成功、确认失败。
        database.execute(
            null,
            "CREATE TRIGGER p5p5a_commit_fail BEFORE INSERT ON CachedMediaUserState " +
                "WHEN NEW.is_favorite = 1 BEGIN SELECT RAISE(ABORT, 'fixture commit failure'); END;",
            0, null,
        )
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-commit-fail", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "失败点在确认落库，请求必须已发出")

        database.execute(null, "DROP TRIGGER p5p5a_commit_fail", 0, null)
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-after-retry", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()

        // (b) 两条都完成：失败条经下次唤醒重发（HTTP 幂等，工单写 2，实际含重发共 3——照实登记）。
        assertEquals(
            3, datasource.favoriteCalls["server-1"],
            "commit 失败不得杀死工作协程：失败条重发一次 + 新条目一次",
        )
        assertTrue(store.pendingOperations().isEmpty(), "两条操作都完成后队列必须排空")
        // (a) commit_failed 日志 + 异常原文（不截断）。
        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.extras?.get("pending_operation.sync.status") == "commit_failed" &&
                    entry.context?.extras?.get("pending_operation.error_detail")?.contains("fixture commit failure") == true
            },
            "commit 失败必须留 commit_failed 日志与异常原文",
        )
        // 入队留证日志（.5a #4）：两条入队各一条 enqueued。
        assertEquals(
            2,
            logger.entries.count { entry ->
                entry.tag == "PendingOperationStore" &&
                    entry.context?.extras?.get("pending_operation.sync.status") == "enqueued"
            },
            "每次入队成功必须留 enqueued 日志（kind/entityId/coalesced 留证）",
        )
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5p.5a 护栏：同桶第一条 commit 失败 ⇒ 停桶（第二条本轮不发送）；下轮唤醒按 id 顺序补发（ADR-0068 §3 FIFO）。 */
    @Test
    fun commitFailureDoesNotSkipBucketOrderInvariant() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val events = mutableListOf<String>()
        // 自建替身（不用 MultiServerDatasource：其 playbackReporter 已收窄返回 FakePlaybackReporter，
        // 包装对象非其子类型）；收藏与已看都进同一 events 列表以观察桶内发送顺序。
        val datasource = object : BaseDatasource() {
            override suspend fun setFavorite(
                session: DatasourceAuthSession,
                ref: MediaRef,
                favorite: Boolean,
            ): DatasourceResult<Unit> {
                events += "favorite:${ref.mediaId.value}"
                return DatasourceResult.Success(Unit)
            }

            override fun playbackReporter(session: DatasourceAuthSession) =
                object : me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter {
                    override suspend fun reportStart(report: me.paxton.yanamix.datasource.api.PlaybackStartReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportProgress(report: me.paxton.yanamix.datasource.api.PlaybackProgressReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportStop(report: me.paxton.yanamix.datasource.api.PlaybackStopReport) = DatasourceResult.Success(Unit)
                    override suspend fun reportWatchState(report: me.paxton.yanamix.datasource.api.WatchStateReport): DatasourceResult<Unit> {
                        events += "watched:${report.mediaId.value}"
                        return DatasourceResult.Success(Unit)
                    }
                }
        }
        val workerFailures = mutableListOf<Throwable>()
        val syncScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, throwable -> workerFailures += throwable },
        )
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, ControlledNetworkMonitor(online = true), syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> },
        )
        synchronizer.start()
        database.execute(
            null,
            "CREATE TRIGGER p5p5a_commit_fail BEFORE INSERT ON CachedMediaUserState " +
                "WHEN NEW.is_favorite = 1 BEGIN SELECT RAISE(ABORT, 'fixture commit failure'); END;",
            0, null,
        )
        // 同桶两条（同 server/user/entity，不同 kind）：SetFavorite(id 小) + SetWatched(id 大)。
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-bucket", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-bucket", PendingOperationKind.SetWatched, WatchStatus.Watched.name))
        testScheduler.advanceUntilIdle()

        // 第一条发送后 commit 失败 ⇒ 停桶：第二条（SetWatched）不得发送。favorite 在本轮
        // 可能被每次唤醒重发（触发器仍失败，事件驱动唤醒每次都重试——设计行为），不钉次数。
        assertTrue(events.isNotEmpty() && events.all { it.startsWith("favorite") }, "停桶后本轮只可能重发 favorite")
        assertTrue(events.none { it.startsWith("watched") }, "commit 失败必须停桶：同桶第二条本轮不得发送")

        database.execute(null, "DROP TRIGGER p5p5a_commit_fail", 0, null)
        // 下轮唤醒：用入队触发（与生产唤醒源一致），按 id 顺序补发——favorite(id=1) 先重发，watched(id=2) 后发。
        store.enqueue(PendingOperationInput("server-1", "user-1", "media-wake", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()

        // 下轮唤醒按 id 顺序补发同桶两条（favorite 先完成，watched 后发——ADR-0068 §3 FIFO），再发新桶。
        val watchedIndex = events.indexOfFirst { it.startsWith("watched") }
        assertTrue(watchedIndex > 0, "watched 必须已发送")
        assertTrue(
            events.subList(0, watchedIndex).any { it == "favorite:media-bucket" },
            "同桶 FIFO：watched 只能在 favorite 完成之后发送",
        )
        assertEquals(1, events.count { it.startsWith("watched") }, "watched 恰好发送一次")
        assertTrue(events.last() == "favorite:media-wake", "新桶最后发送")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /** P5p.5a 护栏：drain 层异常（网络门读取）⇒ drain_failed 日志，消费循环存活，下次 wakeup 正常排空。 */
    @Test
    fun drainLevelFailureIsLoggedAndLoopContinues() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        // 直接实现 NetworkMonitor（ControlledNetworkMonitor 非 open）：首次 currentState 读取抛一次。
        val monitor = object : NetworkMonitor {
            var failedOnce = false
            private val flow = MutableStateFlow(NetworkState(isOnline = true))
            override val state: StateFlow<NetworkState> = flow.asStateFlow()
            override val currentState: NetworkState
                get() {
                    if (!failedOnce) {
                        failedOnce = true
                        error("fixture drain failure")
                    }
                    return flow.value
                }
        }
        val workerFailures = mutableListOf<Throwable>()
        val syncScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler) +
                CoroutineExceptionHandler { _, throwable -> workerFailures += throwable },
        )
        val synchronizer = PendingOperationSynchronizer(
            store, datasource, settings, tokens, monitor, syncScope,
            clock = { 1_000L }, backoffDelay = { _ -> }, logger = logger,
        )
        synchronizer.start()
        // 启动首发 wakeup 触发第一次 drain：currentState 抛 ⇒ drain_failed 日志，循环存活。
        testScheduler.advanceUntilIdle()

        assertTrue(
            logger.entries.any { entry ->
                entry.tag == "PendingOperationSynchronizer" &&
                    entry.context?.extras?.get("pending_operation.sync.status") == "drain_failed" &&
                    entry.context?.extras?.get("pending_operation.error_detail")?.contains("fixture drain failure") == true
            },
            "drain 层异常必须留 drain_failed 日志且不杀死消费循环",
        )

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-after-drain-fail", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(1, datasource.favoriteCalls["server-1"], "下次 wakeup 必须正常排空")
        assertTrue(store.pendingOperations().isEmpty())
        synchronizer.stop()
        syncScope.cancel()
    }

    /**
     * `.3` 主判据：一次队列补发的「开始发送 → 数据源调用 → 发送结果」必须共享同一 traceId。
     *
     * 在此之前整条补发路径没有 trace 作用域，实测一次收藏补发在查看器里裂成 4 个互不相干的顶层条目
     * （入队素行 / 开始发送素行 / 数据源+HTTP 另成一个节点 / 发送结果素行）。三处日志同 trace 后，
     * 它们并入同一个操作节点。
     *
     * fake 数据源不写业务日志，故「数据源调用是否继承 trace」由 [MultiServerDatasource.favoriteTraceIds]
     * 就地观察，而不是断言它的日志。
     */
    @Test
    fun queuedSendSharesOneTraceAcrossStatusLogsAndDatasourceCall() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-trace", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val startedTraceId = logger.entries
            .single {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED
            }
            .traceId
        val finishedTraceId = logger.entries
            .single {
                it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                    LogContext.PENDING_OPERATION_STATUS_REQUEST_FINISHED
            }
            .traceId
        val datasourceTraceId = datasource.favoriteTraceIds["server-1"]

        val traceIds = listOf(startedTraceId, datasourceTraceId, finishedTraceId)
        assertTrue(
            traceIds.all { it != null },
            "开始发送 / 数据源调用 / 发送结果三处都必须带 traceId，为 null 时它们在查看器里裂成互不相干的散落条目：$traceIds",
        )
        assertEquals(
            1,
            traceIds.toSet().size,
            "一次补发的三处日志必须共享同一 traceId：$traceIds",
        )
        syncScope.cancel()
    }

    /**
     * `.3` 护栏：trace 的粒度必须是**单次发送**，而不是「一轮排空」。若把 withNewTrace 提到
     * drainReadyBuckets 层（一轮排空共用一个 trace），并发排空的多个桶会并进同一个操作节点，
     * 查看器里糊成一个大节点、桶与桶之间失去边界。
     */
    @Test
    fun concurrentBucketsDoNotShareATrace() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = false)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-bucket-a", PendingOperationKind.SetFavorite, "true"),
        )
        store.enqueue(
            PendingOperationInput("server-2", "user-2", "media-bucket-b", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val traceIds = listOf(
            datasource.favoriteTraceIds["server-1"],
            datasource.favoriteTraceIds["server-2"],
        )
        assertTrue(traceIds.all { it != null }, "两个桶的发送都必须带 traceId：$traceIds")
        assertNotEquals(traceIds[0], traceIds[1], "两个桶的发送必须各自持有独立 trace：$traceIds")
        syncScope.cancel()
    }

    /**
     * `.3` 反向护栏（守 ADR-0048 决策 27d）：离线跳过只产生这一条日志、不发起任何请求，包 trace 只会
     * 生成一个仅含单条子项的可展开操作节点——散日志素行本就是「一条独立日志」的正确形态。
     * 同理不得标记来源为后台同步：它不是一次发送。
     */
    @Test
    fun offlineSkipStaysAStandaloneEntry() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = false),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-offline", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val offlineEntry = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                LogContext.PENDING_OPERATION_STATUS_SKIPPED_OFFLINE
        }
        assertNull(offlineEntry.traceId, "离线跳过不发起请求，必须保持素行，不得被包进 trace")
        assertNull(offlineEntry.pageScope, "离线跳过不是一次发送，不得标为后台同步来源")
        assertEquals(0, datasource.favoriteCalls["server-1"] ?: 0, "离线态不得发起请求")
        syncScope.cancel()
    }

    /**
     * `.3`：发送路径的日志必须标注来源为「后台同步」（[LogEntry.PAGE_SCOPE_SYNC]）。否则它在查看器里
     * 与「从收藏页发起」显示完全一样（都退回业务域标签），用户无从区分「我刚点的」与「它自己在跑」。
     */
    @Test
    fun queuedSendCarriesSyncOrigin() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource()
        val logger = RecordingLogger()
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = synchronizerWithOptionalLogger(
            store = store,
            datasource = datasource,
            settings = settings,
            tokens = tokens,
            monitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            logger = logger,
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-origin", PendingOperationKind.SetFavorite, "true"),
        )

        synchronizer.drainOnce()

        val statusEntries = logger.entries.filter {
            it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) in setOf(
                LogContext.PENDING_OPERATION_STATUS_REQUEST_STARTED,
                LogContext.PENDING_OPERATION_STATUS_REQUEST_FINISHED,
            )
        }
        assertEquals(2, statusEntries.size, "一次补发应有开始发送与发送结果两条状态日志")
        assertTrue(
            statusEntries.all { it.pageScope == LogEntry.PAGE_SCOPE_SYNC },
            "两条状态日志的来源都必须是后台同步：${statusEntries.map { it.pageScope }}",
        )
        syncScope.cancel()
    }

    @Test
    fun cancellingLastBlockedPendingRowClearsBlockedScopeWhileKeepingOtherBlockedServers() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired-1")
            favoriteFailures["server-2"] = DatasourceError.InvalidSession("expired-2")
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        val firstServer1Op = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"),
        )
        val secondServer1Op = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-2", PendingOperationKind.SetFavorite, "true"),
        )
        store.enqueue(
            PendingOperationInput("server-2", "user-2", "media-3", PendingOperationKind.SetFavorite, "true"),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1", "server-2"), synchronizer.blockedServers.value)

        // Cancelling only one of two blocked rows on server-1 must keep server-1 blocked.
        assertTrue(store.cancelPending(firstServer1Op.id))
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1", "server-2"), synchronizer.blockedServers.value)

        // Cancelling the last remaining Pending row on server-1 prunes its BlockedScope while leaving server-2 blocked.
        assertTrue(store.cancelPending(secondServer1Op.id))
        testScheduler.advanceUntilIdle()
        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(setOf("server-2"), synchronizer.blockedServers.value)

        // Verify blockedScopes itself was pruned: a new operation for (server-1, user-1) drains without onSessionUpdated.
        datasource.favoriteFailures["server-1"] = null
        val callsBeforeNewEnqueue = datasource.favoriteCalls["server-1"] ?: 0
        store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-4", PendingOperationKind.SetFavorite, "true"),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(callsBeforeNewEnqueue + 1, datasource.favoriteCalls["server-1"])
        assertTrue(store.pendingOperations().none { it.serverId == "server-1" })
        assertEquals(setOf("server-2"), synchronizer.blockedServers.value)

        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun clearQueueClearsBlockedServersForClearedScopeOnly() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired-1")
            favoriteFailures["server-2"] = DatasourceError.InvalidSession("expired-2")
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        store.enqueue(PendingOperationInput("server-1", "user-1", "media-1", PendingOperationKind.SetFavorite, "true"))
        store.enqueue(PendingOperationInput("server-2", "user-2", "media-2", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1", "server-2"), synchronizer.blockedServers.value)

        assertEquals(1, store.clearQueue(serverId = "server-1"))
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-2"), synchronizer.blockedServers.value)

        assertEquals(1, store.clearQueue())
        testScheduler.advanceUntilIdle()
        assertEquals(emptySet(), synchronizer.blockedServers.value)

        // Verify blockedScopes was pruned for server-2 as well.
        datasource.favoriteFailures["server-2"] = null
        val callsBeforeNewEnqueue = datasource.favoriteCalls["server-2"] ?: 0
        store.enqueue(PendingOperationInput("server-2", "user-2", "media-3", PendingOperationKind.SetFavorite, "true"))
        testScheduler.advanceUntilIdle()
        assertEquals(callsBeforeNewEnqueue + 1, datasource.favoriteCalls["server-2"])
        assertTrue(store.pendingOperations().isEmpty())

        synchronizer.stop()
        syncScope.cancel()
    }

    @Test
    fun cancellingLoggedInUserBlockedRowUnblocksServerWhileKeepingOtherUserScopeBlocked() = runTest {
        val database = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(database)
        val store = PendingOperationStore(YanamixCache(database), clock = { 1_000L })
        val settings = MemorySettingsStore()
        val tokens = MemoryTokenStore()
        seedSessions(settings, tokens, onlyServer1 = true)
        val datasource = MultiServerDatasource().apply {
            favoriteFailures["server-1"] = DatasourceError.InvalidSession("expired")
        }
        val syncScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val synchronizer = PendingOperationSynchronizer(
            store = store,
            datasource = datasource,
            settingsStore = settings,
            tokenStore = tokens,
            networkMonitor = ControlledNetworkMonitor(online = true),
            scope = syncScope,
            clock = { 1_000L },
            backoffDelay = { _ -> },
        )
        synchronizer.start()

        val loggedInOp = store.enqueue(
            PendingOperationInput("server-1", "user-1", "media-user-1", PendingOperationKind.SetFavorite, "true"),
        )
        store.enqueue(
            PendingOperationInput("server-1", "user-2", "media-user-2", PendingOperationKind.SetFavorite, "true"),
        )
        testScheduler.advanceUntilIdle()
        assertEquals(setOf("server-1"), synchronizer.blockedServers.value)

        // Cancelling user-1's row prunes (server-1, user-1); user-2's residual scope stays blocked without blocking user-1.
        assertTrue(store.cancelPending(loggedInOp.id))
        testScheduler.advanceUntilIdle()
        assertFalse(synchronizer.isBlocked(ServerId("server-1")))
        assertEquals(listOf("user-2"), store.pendingOperations().map { it.userId })

        // Logging out user-1 makes the remaining blocked scope (user-2) visible on server-1 again.
        settings.writeString(
            "emby.servers",
            "{\"servers\":[{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\"}]}",
        )
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), null)
        synchronizer.drainOnce()
        assertTrue(synchronizer.isBlocked(ServerId("server-1")))

        synchronizer.stop()
        syncScope.cancel()
    }

    private suspend fun seedSessions(
        settings: MemorySettingsStore,
        tokens: MemoryTokenStore,
        onlyServer1: Boolean = false,
    ) {
        val server1 = "{\"id\":\"server-1\",\"name\":\"server-1\",\"type\":\"Emby\",\"baseUrl\":\"https://one.example.test\",\"session\":{\"sessionId\":\"session-server-1\",\"userId\":\"user-1\",\"userName\":\"Demo\"}}"
        val server2 = "{\"id\":\"server-2\",\"name\":\"server-2\",\"type\":\"Emby\",\"baseUrl\":\"https://two.example.test\",\"session\":{\"sessionId\":\"session-server-2\",\"userId\":\"user-2\",\"userName\":\"Demo\"}}"
        settings.writeString("emby.servers", "{\"servers\":[${if (onlyServer1) server1 else "$server1,$server2"}]}")
        tokens.write(RealServerRepository.tokenKey(ServerId("server-1")), "token-server-1")
        if (!onlyServer1) tokens.write(RealServerRepository.tokenKey(ServerId("server-2")), "token-server-2")
    }

    private fun progressPayload(positionMs: Long, durationMs: Long?, lastPlayedEpochMs: Long): String =
        Json.encodeToString(PendingProgressPayload(positionMs, durationMs, lastPlayedEpochMs))

    /**
     * The red baseline has no logger constructor parameter. Reflection keeps this exact test source
     * executable on both sides: red constructs the old public interface, green supplies the newly
     * added optional logger. Assertions still exercise only the public drain behavior.
     */
    private fun synchronizerWithOptionalLogger(
        store: PendingOperationStore,
        datasource: MediaDatasource,
        settings: SettingsStore,
        tokens: TokenStore,
        monitor: NetworkMonitor,
        scope: CoroutineScope,
        logger: AppLogger,
    ): PendingOperationSynchronizer {
        val clock: () -> Long = { 1_000L }
        val backoffDelay: suspend (kotlin.time.Duration) -> Unit = { _ -> }
        val baseArguments = arrayOf<Any?>(
            store,
            datasource,
            settings,
            tokens,
            monitor,
            scope,
            clock,
            backoffDelay,
        )
        val constructor = PendingOperationSynchronizer::class.java.declaredConstructors.single {
            it.parameterCount == baseArguments.size || it.parameterCount == baseArguments.size + 1
        }
        constructor.isAccessible = true
        val arguments = if (constructor.parameterCount == baseArguments.size) {
            baseArguments
        } else {
            baseArguments + logger
        }
        return constructor.newInstance(*arguments) as PendingOperationSynchronizer
    }

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<Entry>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            // traceId / pageScope **不在** `AppLogger.log()` 签名里——生产链路由 StorageBackedLogger 在
            // log() 同步段调 currentTraceId() / currentPageScope() 捕获并写入 LogEntry。替身必须自己捕获，
            // 否则「这条日志是否带 trace / 来源」这个契约对测试完全不可见（正是本单要修的缺陷所在）。
            entries += Entry(level, tag, message, cause, context, currentTraceId(), currentPageScope())
        }

        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val cause: Throwable?,
            val context: LogContext?,
            val traceId: String?,
            val pageScope: String?,
        )
    }

    private open class MultiServerDatasource : BaseDatasource() {
        val favoriteFailures = mutableMapOf<String, DatasourceError?>()
        val favoriteCalls = mutableMapOf<String, Int>()

        /**
         * 每次 `setFavorite` 调用时协程上下文的 traceId。fake 数据源不写业务日志，故「数据源调用是否
         * 继承发送协程的 trace」只能在此就地观察（范式见 CachingMediaRepositoryTest 的
         * `lastLibrariesTraceId = currentTraceId()`）。
         */
        val favoriteTraceIds = mutableMapOf<String, String?>()
        private val reporters = mutableMapOf<String, FakePlaybackReporter>()

        fun reporter(serverId: String): FakePlaybackReporter = reporters.getOrPut(serverId) { FakePlaybackReporter() }

        override suspend fun setFavorite(
            session: DatasourceAuthSession,
            ref: MediaRef,
            favorite: Boolean,
        ): DatasourceResult<Unit> {
            favoriteCalls[session.serverId.value] = (favoriteCalls[session.serverId.value] ?: 0) + 1
            favoriteTraceIds[session.serverId.value] = currentTraceId()
            return favoriteFailures[session.serverId.value]?.let { DatasourceResult.Failure(it) }
                ?: DatasourceResult.Success(Unit)
        }

        override fun playbackReporter(session: DatasourceAuthSession) = reporter(session.serverId.value)
    }

    private open class BaseDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("test"), DatasourceKind.MediaServer, "Test")
        override val capabilities = DatasourceCapabilities()

        protected fun <T> unsupported(): DatasourceResult<T> =
            DatasourceResult.Failure(DatasourceError.Unsupported("not used"))

        override suspend fun testConnection(request: DatasourceConnectionRequest) = unsupported<Unit>()
        override suspend fun authenticate(request: DatasourceAuthRequest) = unsupported<DatasourceAuthSession>()
        override suspend fun restoreSession(session: DatasourceAuthSession) = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession) = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery) = unsupported<List<LibrarySummary>>()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery) = unsupported<List<Genre>>()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery) = unsupported<PagedResult<MediaItem>>()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef) = unsupported<MediaDetail>()
        override suspend fun personDetails(session: DatasourceAuthSession, ref: PersonRef) = unsupported<me.paxton.yanamix.domain.media.PersonDetail>()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean) = unsupported<Unit>()
        override suspend fun playback(session: DatasourceAuthSession, request: DatasourcePlaybackRequest) = unsupported<DatasourcePlayback>()
        override fun playbackReporter(session: DatasourceAuthSession): me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter? = null
    }

    private class ControlledNetworkMonitor(online: Boolean) : NetworkMonitor {
        private val mutableState = MutableStateFlow(NetworkState(isOnline = online))
        override val state: StateFlow<NetworkState> = mutableState.asStateFlow()

        fun setOnline(online: Boolean) {
            mutableState.value = NetworkState(isOnline = online)
        }
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }

    /** 武装后，下一次读取 `emby.servers` 在返回前挂起，直到 [release]；读到的是放行那一刻的值。 */
    private class GatedSettingsStore : SettingsStore {
        val delegate = MemorySettingsStore()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        private var armed = false

        fun armServersGate() {
            armed = true
        }

        override suspend fun readString(key: String): String? {
            if (armed && key == "emby.servers") {
                armed = false
                entered.complete(Unit)
                release.await()
            }
            return delegate.readString(key)
        }
        override suspend fun writeString(key: String, value: String?) = delegate.writeString(key, value)
        override suspend fun readBoolean(key: String): Boolean? = delegate.readBoolean(key)
        override suspend fun writeBoolean(key: String, value: Boolean?) = delegate.writeBoolean(key, value)
    }
}
