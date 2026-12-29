package me.paxton.yanamix.data.media

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

@OptIn(ExperimentalCoroutinesApi::class)
class RealMediaUserDataUseCaseTest {
    private val serverId = ServerId("server-1")
    private val mediaRef = MediaRef(serverId, MediaId("media-1"))

    @Test
    fun markWatchedCommitsLocalQueueAndReturnsWithoutNetwork() = runTest {
        val fixture = fixture()

        val result = fixture.useCase.markWatched(mediaRef)

        assertIs<DomainResult.Success<Unit>>(result)
        val operation = fixture.store.pendingOperations().single()
        assertEquals(PendingOperationKind.SetWatched, operation.kind)
        assertEquals("Watched", operation.payload)
        assertEquals(1, fixture.bus.eventsSeen.size)
        assertEquals(DataChangeEvent.WatchedChanged(mediaRef, watched = true), fixture.bus.eventsSeen.single())
    }

    @Test
    fun markUnwatchedCommitsExplicitUnwatchedValue() = runTest {
        val fixture = fixture()

        val result = fixture.useCase.markUnwatched(mediaRef)

        assertIs<DomainResult.Success<Unit>>(result)
        val operation = fixture.store.pendingOperations().single()
        assertEquals(PendingOperationKind.SetWatched, operation.kind)
        assertEquals("Unwatched", operation.payload)
        assertEquals(1, fixture.bus.eventsSeen.size)
        assertEquals(DataChangeEvent.WatchedChanged(mediaRef, watched = false), fixture.bus.eventsSeen.single())
    }

    @Test
    fun missingStoredSessionReturnsUnauthorizedWithoutQueueRow() = runTest {
        val fixture = fixture(writeSession = false)

        val failure = assertIs<DomainResult.Failure>(fixture.useCase.markWatched(mediaRef))

        assertIs<DomainError.Unauthorized>(failure.error)
        assertEquals(0, fixture.store.pendingOperations().size)
    }

    /**
     * `.8` 主判据（写入口二）：`writeWatchState`（`markWatched` / `markUnwatched` 的唯一实现）必须自建
     * trace。它与 `CachingMediaRepository.setFavorite` 是本地用户状态的**两处写入口**，此前都没包
     * `withNewTrace`——两处贡献了真机实测剩余 10 条素行中的 3 条。红态：入队日志 `traceId` 为 null。
     */
    @Test
    fun markWatchedEnqueueLogOpensATrace() = runTest {
        val logger = RecordingAppLogger()
        val fixture = fixture(logger = logger)

        assertIs<DomainResult.Success<Unit>>(fixture.useCase.markWatched(mediaRef))

        val enqueued = logger.entries.single {
            it.context?.extras?.get(LogContext.EXTRA_PENDING_OPERATION_SYNC_STATUS) ==
                LogContext.PENDING_OPERATION_STATUS_ENQUEUED
        }
        assertNotNull(
            enqueued.traceId,
            "入队日志必须带 traceId：为 null 时它在查看器里是没有操作节点的素行——${enqueued.message}",
        )
    }

    @Test
    fun cancellationFromStorageIsRethrownInsteadOfMappedToFailure() = runTest {
        val settingsStore = MemorySettingsStore(throwCancellation = true)
        val tokenStore = MemoryTokenStore()
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val store = PendingOperationStore(YanamixCache(driver))
        val useCase = RealMediaUserDataUseCase(
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            dataChangeBus = RecordingDataChangeBus(),
            pendingOperationStore = store,
        )

        assertFailsWith<CancellationException> { useCase.markWatched(mediaRef) }
    }

    /**
     * 取消时机 (c)：已看入队已提交、还没返回给调用方时被取消。
     *
     * 取消点选在**入队留证日志**（存储块内提交之后的第一个同步动作），而不是数据变更总线：
     * `emit` 在正确实现里本就位于提交回调内，由它触发取消会让用例看不见「回调是否真的在块内」
     * ——那恰恰是本条要断言的事。断言 `WatchedChanged` 恰好一次：`emit` 若被挪到 `enqueue`
     * 返回之后，调用方被取消时它根本走不到，事件就丢了。
     */
    @Test
    fun watchedChangedEmittedOnceWhenCallerCancelledAfterCommit() = runTest {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "yanamix-usecase-store") }
        try {
            var callerJob: Job? = null
            val bus = RecordingDataChangeBus()
            val logger = RecordingAppLogger { callerJob?.cancel() }
            val fixture = fixture(
                bus = bus,
                logger = logger,
                storageContext = executor.asCoroutineDispatcher(),
            )

            var result: DomainResult<Unit>? = null
            val caller = async {
                callerJob = currentCoroutineContext()[Job]
                result = fixture.useCase.markWatched(mediaRef)
            }

            assertFailsWith<CancellationException> { caller.await() }
            assertNull(result, "被取消的调用方不得拿到返回值")
            assertEquals(1, fixture.bus.eventsSeen.size, "提交后发出的 WatchedChanged 必须恰好一次")
            assertEquals(DataChangeEvent.WatchedChanged(mediaRef, watched = true), fixture.bus.eventsSeen.single())
            assertEquals(1, fixture.store.pendingOperations().size, "行必须已经提交")
        } finally {
            executor.shutdown()
        }
    }

    /**
     * 取消时机 (a)：存储块还停在「已派发、尚未开始」时调用方被取消——什么都不改、不发通知，
     * 并且取消**不得**被映射成 `DomainResult.Failure`（那会让界面弹出一条并不存在的存储失败）。
     */
    @Test
    fun watchedCancelledBeforeWriteEmitsNothingAndIsNotReportedAsFailure() = runTest {
        val storageDispatcher = StandardTestDispatcher(testScheduler)
        val bus = RecordingDataChangeBus()
        val fixture = fixture(bus = bus, storageContext = storageDispatcher)

        var result: DomainResult<Unit>? = null
        val caller = async(UnconfinedTestDispatcher(testScheduler)) {
            result = fixture.useCase.markWatched(mediaRef)
        }
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "取消不得被映射成 DomainResult.Failure")
        assertTrue(bus.eventsSeen.isEmpty(), "存储块没开始，不得发出任何通知")
        assertTrue(
            fixture.cache.pendingOperationQueries.selectPending().executeAsList().isEmpty(),
            "存储块没开始，不得落任何行",
        )
    }

    private suspend fun fixture(
        writeSession: Boolean = true,
        logger: AppLogger? = null,
        bus: RecordingDataChangeBus = RecordingDataChangeBus(),
        // 队列 store 的存储上下文（ADR-0051 v1.2）。默认 EmptyCoroutineContext 与「本参数不存在」等价。
        storageContext: CoroutineContext = EmptyCoroutineContext,
    ): Fixture {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        if (writeSession) {
            settingsStore.writeString(
                "emby.servers",
                """{"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"}}]}""",
            )
            tokenStore.write(RealServerRepository.tokenKey(serverId), "token-1")
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        YanamixCache.Schema.create(driver)
        val cache = YanamixCache(driver)
        val store = PendingOperationStore(
            cache = cache,
            clock = { 1_000L },
            logger = logger,
            storageContext = storageContext,
        )
        return Fixture(
            useCase = RealMediaUserDataUseCase(settingsStore, tokenStore, bus, store),
            store = store,
            bus = bus,
            cache = cache,
        )
    }

    private data class Fixture(
        val useCase: RealMediaUserDataUseCase,
        val store: PendingOperationStore,
        val bus: RecordingDataChangeBus,
        val cache: YanamixCache,
    )

    /**
     * 替身范式同 `CachingMediaRepositoryTest.RecordingAppLogger`：`traceId` 不在 [AppLogger.log] 签名里
     * （生产由 `StorageBackedLogger` 在 `log()` 同步段经协程上下文捕获），故替身必须自己捕获才能断言。
     */
    private class RecordingAppLogger(
        // 每次写入日志时的额外动作。入队留证日志是存储块内**提交之后**的第一个同步动作，
        // 取消时机 (c) 的用例借它把取消落在「已提交、还没返回给调用方」那一刻。
        private val onLog: () -> Unit = {},
    ) : AppLogger {
        data class Entry(
            val message: String,
            val traceId: String?,
            val context: LogContext?,
        )

        // 发出的线程现在是存储上下文（不再保证是调用方线程），故用 COW。
        val entries = java.util.concurrent.CopyOnWriteArrayList<Entry>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += Entry(message, currentTraceId(), context)
            onLog()
        }
    }

    private class RecordingDataChangeBus(
        // 事件发出时的额外动作。取消时机 (c) 的用例用它取消调用方：`emit` 现在位于存储块内、
        // 提交之后（ADR-0051 v1.2），因此这里正好是「已提交、还没返回给调用方」那一刻。
        private val onEmit: (DataChangeEvent) -> Unit = {},
    ) : DataChangeBus {
        private val delegate = MutableSharedFlow<DataChangeEvent>()

        // 发出的线程现在是存储上下文（不再保证是调用方线程），故用 COW：测试体在别的线程上读它。
        val eventsSeen = java.util.concurrent.CopyOnWriteArrayList<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = delegate
        override fun emit(event: DataChangeEvent) {
            eventsSeen += event
            onEmit(event)
            delegate.tryEmit(event)
        }
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore(
        private val throwCancellation: Boolean = false,
    ) : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? {
            if (throwCancellation) throw CancellationException("test cancellation")
            return strings[key]
        }
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
