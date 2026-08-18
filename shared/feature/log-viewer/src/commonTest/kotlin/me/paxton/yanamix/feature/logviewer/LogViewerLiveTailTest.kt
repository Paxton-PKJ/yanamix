package me.paxton.yanamix.feature.logviewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.coroutines.ContinuationInterceptor

/**
 * [LogViewerStateHolder] 的实时追加订阅行为（ADR-0049）。
 *
 * 这里锁定的是把「2 秒轮询」换成「订阅 LogStorage.changes」时最容易做错的三件事：
 * 订阅与补发的先后顺序、可见性/暂停门控是否真的断开订阅、以及首次加载失败后能否自愈。
 */
class LogViewerLiveTailTest {

    /**
     * 可控假存储：`changes` 由测试显式发射；记录 `readRecentLogs` 次数以判断刷新是否真的发生。
     *
     * `subscriberSeen` 用于锁定「先订阅、后补发」——若 Holder 在订阅前就调读取，本标志会为 false。
     */
    private class FakeLogStorage : LogStorage {
        // 复刻 InMemoryLogStorage 的契约：replay=1 + 预置一条，使订阅者一订阅就收到一次（补全量）。
        private val _changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 8)
            .apply { tryEmit(Unit) }
        override val changes: Flow<Unit> = _changes.asSharedFlow()

        var readCount = 0
            private set
        var entries = mutableListOf<LogEntry>()
        var failNextRead = false

        /** 每次 Holder 发起读取时，记录当时是否已有 changes 订阅者。 */
        val subscribedAtRead = mutableListOf<Boolean>()

        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> {
            readCount += 1
            subscribedAtRead += _changes.subscriptionCount.value > 0
            if (failNextRead) {
                failNextRead = false
                throw IllegalStateException("boom")
            }
            return entries.filter { minLevel == null || it.level >= minLevel }.reversed()
        }

        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
            emptyList()

        override suspend fun clearAllLogs() {
            entries = mutableListOf()
        }

        override suspend fun getLogCount(): Long = entries.size.toLong()

        suspend fun emitChange() = _changes.emit(Unit)

        fun hasSubscriber(): Boolean = _changes.subscriptionCount.value > 0
    }

    private fun entry(message: String, level: LogLevel = LogLevel.Info) = LogEntry(
        timestamp = 1L,
        level = level,
        tag = "Test",
        message = message,
    )

    /**
     * 建 Holder 并在用例结束时取消它。
     *
     * Holder 的订阅协程是**常驻**的（随作用域取消才结束），故不能直接把 `TestScope` 当它的作用域——
     * `runTest` 会等所有子协程完成，永远等不到。这里给它一条可取消的子作用域，用例末尾显式收掉。
     */
    private suspend fun TestScope.withHolder(
        storage: FakeLogStorage,
        block: suspend (LogViewerStateHolder) -> Unit,
    ) {
        val holderScope = CoroutineScope(coroutineContext + Job())
        val holder = LogViewerStateHolder(
            logStorage = storage,
            scope = holderScope,
            // 用测试调度器承载「读取 + 建树」，使 advanceUntilIdle 能等到它完成；
            // 生产默认是 Dispatchers.Default（把这段 CPU 工作挪出 UI 线程）。
            workDispatcher = coroutineContext[ContinuationInterceptor]!!,
        )
        try {
            block(holder)
        } finally {
            holderScope.cancel()
        }
    }

    /**
     * 补发全量必须发生在**订阅之后**。
     *
     * 若顺序反了（先读、后订阅），两者之间写入的日志所发出的信号会因无订阅者被丢弃（replay=0），
     * 该条日志遂要等下一条无关日志到来才显现——空闲应用上可能就是永远不显现。
     */
    @Test
    fun catchUpReadHappensAfterSubscribing() = runTest {
        val storage = FakeLogStorage()
        withHolder(storage) { holder ->
            advanceUntilIdle()

            holder.setVisible(true)
            advanceUntilIdle()

            assertTrue(storage.hasSubscriber(), "进入活跃态后应持有 changes 订阅")
            // init 的首次 load() 发生在订阅之前（那是构造期的一次性加载，不在订阅窗口内），
            // 故只断言「活跃态触发的那次读取」时订阅已就位——即最后一次读取。
            assertTrue(
                storage.subscribedAtRead.last(),
                "补发全量时必须已订阅，实际各次读取的订阅状态=${storage.subscribedAtRead}",
            )
        }
    }

    /** 收到变更信号即刷新，且新日志出现在树里。 */
    @Test
    fun changeSignalRefreshesContent() = runTest {
        val storage = FakeLogStorage()
        withHolder(storage) { holder ->
            holder.setVisible(true)
            advanceUntilIdle()
            val before = storage.readCount

            storage.entries += entry("fresh")
            storage.emitChange()
            advanceUntilIdle()

            assertTrue(storage.readCount > before, "收到信号后应重新读取")
            val state = holder.state.value
            assertTrue(state is LogViewerUiState.Content)
            assertEquals(1L, state.totalCount)
        }
    }

    /** 暂停即断开订阅：不可见 / 暂停期间不应有任何订阅者，故不会在后台刷新。 */
    @Test
    fun pauseAndInvisibleDropSubscription() = runTest {
        val storage = FakeLogStorage()
        withHolder(storage) { holder ->
            holder.setVisible(true)
            advanceUntilIdle()
            assertTrue(storage.hasSubscriber())

            holder.setAutoRefreshEnabled(false)
            advanceUntilIdle()
            assertTrue(!storage.hasSubscriber(), "暂停后应断开订阅")

            holder.setAutoRefreshEnabled(true)
            advanceUntilIdle()
            assertTrue(storage.hasSubscriber(), "恢复后应重新订阅")

            holder.setVisible(false)
            advanceUntilIdle()
            assertTrue(!storage.hasSubscriber(), "不可见后应断开订阅")
        }
    }

    /**
     * 清空不再自己重读一遍，也不经过 Loading 态。
     *
     * `clearAllLogs` 本身会发变更信号、实时订阅随即刷新，故 clearLogs 若还调 load()（它先切 Loading 再读），
     * 用户点清空会先闪一下全屏加载指示，且两次全量重建换一个必然为空的结果。
     *
     * 断言「清空期间零次读取」而非「没见到 Loading」：后者在测试调度器下不可判别——`withContext` 传入同一个
     * 调度器时走不切换的快路径，Loading 态存在的窗口内订阅者根本没机会被唤醒，两种实现都观察不到 Loading。
     * 读取次数是真正能区分二者的信号。
     */
    @Test
    fun clearDoesNotReloadOrFlashLoading() = runTest {
        val storage = FakeLogStorage()
        storage.entries += entry("before-clear")
        withHolder(storage) { holder ->
            holder.setVisible(true)
            advanceUntilIdle()
            assertTrue(holder.state.value is LogViewerUiState.Content)

            val readsBefore = storage.readCount
            holder.clearLogs()

            assertEquals(
                readsBefore,
                storage.readCount,
                "clearLogs 自身不应再重读一遍（清空后内容必然为空，直接写回即可）",
            )
            val cleared = holder.state.value
            assertTrue(cleared is LogViewerUiState.Content, "清空后应直接是 Content 空态，实际=$cleared")
            assertEquals(0L, cleared.totalCount)
            assertTrue(cleared.nodes.isEmpty())
        }
    }

    /**
     * 首次加载失败留下 Error 态后，后续信号必须能自愈。
     *
     * 若只调 refreshSilently（其在非 Content 态直接 return），一次早期失败会把查看器永久钉在错误页上
     * ——独立窗口复用长生命周期 Holder，用户连关窗重开都救不回来。
     */
    @Test
    fun errorStateRecoversOnNextChange() = runTest {
        val storage = FakeLogStorage()
        storage.failNextRead = true
        withHolder(storage) { holder ->
            advanceUntilIdle()
            assertTrue(holder.state.value is LogViewerUiState.Error, "首次加载失败应为 Error 态")

            holder.setVisible(true)
            storage.entries += entry("after-recovery")
            storage.emitChange()
            advanceUntilIdle()

            val state = holder.state.value
            assertTrue(state is LogViewerUiState.Content, "后续变更应把状态救回 Content，实际=$state")
            assertEquals(1L, state.totalCount)
        }
    }
}
