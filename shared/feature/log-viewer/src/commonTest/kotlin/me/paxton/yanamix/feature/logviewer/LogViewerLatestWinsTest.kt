package me.paxton.yanamix.feature.logviewer

import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore

/**
 * 日志查看器的筛选 / 搜索 / 静默刷新按「最新的赢」写回，取消不当成错误。
 *
 * 读取跑在可注入的 workDispatcher 上；这里用手动调度器排住每次读取，按测试指定的顺序放行，
 * 复现「两次快速切换、完成顺序颠倒」。修复前 filterByLevel 以 `latest.copy(nodes = fresh.nodes)`
 * 写回、applyFilter 整体覆盖，都不判断结果是否过期，旧读取晚到就把新筛选的结果盖掉；
 * 8 处 `catch (e: Exception)` 把 CancellationException 写成 Error 态或静默吞掉。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LogViewerLatestWinsTest {

    /** 只入队不执行，由测试按下标放行。 */
    private class ManualDispatcher : CoroutineDispatcher() {
        val queue = mutableListOf<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue += block
        }

        fun runAt(index: Int) = queue.removeAt(index).run()
        fun runAll() {
            while (queue.isNotEmpty()) queue.removeAt(0).run()
        }
    }

    private class LevelStorage : LogStorage {
        override val changes: Flow<Unit> = emptyFlow()
        private val entries = LogLevel.entries.map { level ->
            LogEntry(timestamp = level.ordinal.toLong(), level = level, tag = "Test", message = level.name)
        }

        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
            entries.filter { minLevel == null || it.level >= minLevel }.reversed()

        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
            emptyList()

        override suspend fun clearAllLogs() = Unit
        override suspend fun getLogCount(): Long = entries.size.toLong()
    }

    private suspend fun TestScope.withAppHolder(block: suspend (LogViewerStateHolder, ManualDispatcher) -> Unit) {
        val work = ManualDispatcher()
        val holderScope = CoroutineScope(coroutineContext + Job())
        val holder = LogViewerStateHolder(LevelStorage(), holderScope, workDispatcher = work)
        try {
            advanceUntilIdle()
            work.runAll()
            advanceUntilIdle()
            assertTrue(holder.state.value is LogViewerUiState.Content, "首次加载应完成")
            block(holder, work)
        } finally {
            holderScope.cancel()
        }
    }

    private fun LogViewerUiState.levels(): Set<LogLevel> =
        (this as LogViewerUiState.Content).nodes.map { (it as LogNode.Standalone).entry.level }.toSet()

    @Test
    fun laterFilterWinsWhenEarlierReadFinishesLast() = runTest {
        withAppHolder { holder, work ->
            launch { holder.filterByLevel(LogLevel.Warning) }
            launch { holder.filterByLevel(LogLevel.Error) }
            advanceUntilIdle()
            assertEquals(2, work.queue.size)

            work.runAt(1) // Error 的读取先完成
            advanceUntilIdle()
            work.runAt(0) // Warning 的读取晚到
            advanceUntilIdle()

            val state = holder.state.value as LogViewerUiState.Content
            assertEquals(LogLevel.Error, state.filterLevel)
            assertEquals(setOf(LogLevel.Error), state.levels(), "节点应与最后一次筛选一致")
        }
    }

    @Test
    fun staleSilentRefreshDoesNotOverwriteNewerFilter() = runTest {
        withAppHolder { holder, work ->
            launch { holder.refreshSilently() } // 以「全部」开始读取
            advanceUntilIdle()
            launch { holder.filterByLevel(LogLevel.Error) }
            advanceUntilIdle()
            assertEquals(2, work.queue.size)

            work.runAt(1)
            advanceUntilIdle()
            work.runAt(0) // 旧筛选下的刷新晚到
            advanceUntilIdle()

            val state = holder.state.value as LogViewerUiState.Content
            assertEquals(LogLevel.Error, state.filterLevel)
            assertEquals(setOf(LogLevel.Error), state.levels())
        }
    }

    @Test
    fun cancelledFilterIsNotReportedAsError() = runTest {
        withAppHolder { holder, work ->
            val job = launch { holder.filterByLevel(LogLevel.Error) }
            advanceUntilIdle()
            job.cancel()
            work.runAll()
            advanceUntilIdle()

            val state = holder.state.value
            assertTrue(state is LogViewerUiState.Content, "取消不是错误，实际=$state")
        }
    }

    @Test
    fun laterMpvQueryWinsWhenEarlierReadFinishesLast() = runTest {
        val work = ManualDispatcher()
        val holderScope = CoroutineScope(coroutineContext + Job())
        val holder = MpvLogViewerStateHolder(MpvLogStore(holderScope), holderScope, workDispatcher = work)
        try {
            advanceUntilIdle()
            work.runAll()
            advanceUntilIdle()

            launch { holder.setQuery("a") }
            launch { holder.setQuery("ab") }
            advanceUntilIdle()
            assertEquals(2, work.queue.size)

            work.runAt(1)
            advanceUntilIdle()
            work.runAt(0)
            advanceUntilIdle()

            val state = holder.state.value as MpvLogViewerUiState.Content
            assertEquals("ab", state.filter.query, "晚到的旧搜索结果不应覆盖最后一次输入")
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun cancelledMpvFilterIsNotReportedAsError() = runTest {
        val work = ManualDispatcher()
        val holderScope = CoroutineScope(coroutineContext + Job())
        val holder = MpvLogViewerStateHolder(MpvLogStore(holderScope), holderScope, workDispatcher = work)
        try {
            advanceUntilIdle()
            work.runAll()
            advanceUntilIdle()

            val job = launch { holder.setQuery("a") }
            advanceUntilIdle()
            job.cancel()
            work.runAll()
            advanceUntilIdle()

            val state = holder.state.value
            assertTrue(state is MpvLogViewerUiState.Content, "取消不是错误，实际=$state")
        } finally {
            holderScope.cancel()
        }
    }
}
