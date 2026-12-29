package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDanmakuSettingsWriterTest {
    @Test
    fun disposedScopeCannotStartAnUndispatchedSettingsWrite() = runTest {
        val repository = FakeDanmakuSettingsRepository()
        val scope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        scope.cancel()
        val reported = mutableListOf<Throwable>()
        val writer = PlayerDanmakuSettingsWriter(scope, repository, null) { _, error -> reported += error }
        val write = writer.updateConfig { it.copy(enabled = false) }
        write.join()
        assertTrue(write.isCancelled)
        assertTrue(repository.getConfig().enabled)
        assertTrue(reported.isEmpty())
    }

    @Test
    fun bindingWriteFailureReportsThroughTheSameOutletAndCannotCommitFetchSuccess() = runTest {
        val failure = IllegalStateException("binding denied")
        val repository = object : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) { throw failure }
        }
        val useCase = FakeDanmakuUseCase(onManualFetch = {
            _, _ -> DomainResult.Success(testOutcome("source", "show", listOf("new")))
        })
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val reported = mutableListOf<Throwable>()
        val loader = PlayerDanmakuLoader(this, useCase, repository, target, panel, null,
            onSettingsWriteFailure = { _, error -> reported += error })
        loader.manualSelect(ManualSelectItem("provider", "episode", "Show"), testRef("server", "media"))
        advanceUntilIdle()
        assertEquals<List<Throwable>>(listOf(failure), reported)
        assertEquals("binding denied", panel.manualFetchError)
        assertFalse(panel.manualFetchLoading)
        assertTrue(target.loadedIds.isEmpty())
    }

    @Test
    fun continuousActionsBeforeAnyRecompositionKeepAllChangesAndInvocationOrder() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        val release = CompletableDeferred<Unit>()
        var updates = 0
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                updates++
                if (updates == 1) release.await()
                return delegate.updateConfig(transform)
            }
        }
        val writer = PlayerDanmakuSettingsWriter(this, repository, null, null)
        writer.updateConfig { it.copy(opacity = 0.4f) }
        writer.updateConfig { it.copy(enabled = false) }
        writer.updateConfig { it.copy(enabled = true, speed = 2f) }
        writer.addBlocklistEntry(" first ", false)
        writer.addBlocklistEntry("second", true)
        writer.toggleBlocklistEntry(BlocklistEntry("first"), false)
        writer.addBlocklistEntry("first", true)
        writer.removeBlocklistEntry(BlocklistEntry("second"))
        assertEquals(1, updates)
        // 模拟另一设置入口在排队期间更改字体；面板操作不携带旧字体快照。
        delegate.updateConfig { it.copy(fontId = "settings-font") }
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(DanmakuConfig(opacity = 0.4f, speed = 2f, fontId = "settings-font"), delegate.getConfig())
        assertEquals(listOf(BlocklistEntry("first", enabled = false)), delegate.getBlocklist())
    }

    @Test
    fun writeFailuresReachPresentationAndLaterOperationsStillRun() = runTest {
        val failure = IllegalStateException("write denied")
        val delegate = FakeDanmakuSettingsRepository()
        var failNext = true
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                if (failNext) {
                    failNext = false
                    throw failure
                }
                return delegate.updateConfig(transform)
            }
            override suspend fun updateBlocklist(transform: (List<BlocklistEntry>) -> List<BlocklistEntry>): List<BlocklistEntry> = throw failure
        }
        val reported = mutableListOf<Throwable>()
        val writer = PlayerDanmakuSettingsWriter(this, repository, null) { _, error -> reported += error }
        writer.updateConfig { it.copy(enabled = false) }
        writer.updateConfig { it.copy(speed = 2f) }
        writer.addBlocklistEntry("bad", false)
        advanceUntilIdle()
        assertEquals<List<Throwable>>(listOf(failure, failure), reported)
        assertEquals(2f, delegate.getConfig().speed)
        assertTrue(delegate.getBlocklist().isEmpty())
    }

    @Test
    fun unconnectedPresentationStillLogsAndCancellationIsPropagatedWithoutFailureFeedback() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        var next: Throwable? = IllegalStateException("disk denied")
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                next?.let { throw it }
                return delegate.updateConfig(transform)
            }
        }
        val logged = mutableListOf<Throwable?>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                if (level == LogLevel.Error) logged += cause
            }
        }
        val writer = PlayerDanmakuSettingsWriter(this, repository, logger, null)
        writer.updateConfig { it.copy(enabled = false) }.join()
        assertEquals(listOf(next), logged)
        next = CancellationException("cancelled")
        val cancelled = writer.updateConfig { it.copy(enabled = false) }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(1, logged.size)
        next = null
        writer.updateConfig { it.copy(enabled = false) }.join()
        assertFalse(delegate.getConfig().enabled)
        assertEquals(1, logged.size)
    }
}
