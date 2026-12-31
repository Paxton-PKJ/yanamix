package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentTraceId
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class PlayerVideoEnhancementLoggingTest {
    @Test
    fun successfulModeChangeIsAnInfoApplicationLog() = runTest {
        val records = mutableListOf<Record>()
        logVideoEnhancementChange(CapturingLogger(records), VideoEnhancementMode.Quality)
        val record = records.single()
        assertEquals(LogLevel.Info, record.level)
        assertTrue("质量" in record.message)
        assertEquals(LogDomain.Playback, record.context?.domain)
        assertEquals("切换 Anime4K 画质增强档位", record.context?.operation)
        assertTrue(record.traceId != null)
        assertEquals(PlayerPageScope, record.pageScope)
    }

    @Test
    fun persistenceFailureIsAWarningApplicationLog() = runTest {
        val records = mutableListOf<Record>()
        logVideoEnhancementChange(CapturingLogger(records), VideoEnhancementMode.Performance, IllegalStateException("disk"))
        assertEquals(LogLevel.Warning, records.single().level)
        assertTrue("失败" in records.single().message)
    }

    @Test
    fun cancelledModeChangeUpdatePropagatesCancellationWithoutLoggingWarning() = runTest {
        val records = mutableListOf<Record>()
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        val repository = FakePlayerEngineSettingsRepository(
            writeStarted = writeStarted,
            continueWrite = continueWrite,
        )

        val job = async {
            updateVideoEnhancementMode(
                repository = repository,
                mode = VideoEnhancementMode.Quality,
                appLogger = CapturingLogger(records),
            )
        }
        writeStarted.await()
        job.cancel()
        assertFailsWith<CancellationException> { job.await() }
        continueWrite.complete(Unit)

        assertTrue(records.isEmpty(), "取消设置更新时不得记录失败警告")
    }

    @Test
    fun failedModeChangeUpdateLogsWarning() = runTest {
        val records = mutableListOf<Record>()
        val repository = FakePlayerEngineSettingsRepository(
            writeFailure = IllegalStateException("disk full"),
        )

        updateVideoEnhancementMode(
            repository = repository,
            mode = VideoEnhancementMode.Performance,
            appLogger = CapturingLogger(records),
        )

        val record = records.single()
        assertEquals(LogLevel.Warning, record.level)
        assertTrue("失败" in record.message)
    }

    private data class Record(
        val level: LogLevel,
        val message: String,
        val context: LogContext?,
        val traceId: String?,
        val pageScope: String?,
    )

    private class CapturingLogger(private val records: MutableList<Record>) : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            records += Record(level, message, context, currentTraceId(), currentPageScope())
        }
    }

    private class FakePlayerEngineSettingsRepository(
        private val writeStarted: CompletableDeferred<Unit>? = null,
        private val continueWrite: CompletableDeferred<Unit>? = null,
        private val writeFailure: Throwable? = null,
    ) : PlayerEngineSettingsRepository {
        private var current = PlayerEngineSettings()

        override suspend fun getSettings(): PlayerEngineSettings = current

        override suspend fun setSettings(settings: PlayerEngineSettings) {
            writeStarted?.complete(Unit)
            continueWrite?.await()
            writeFailure?.let { throw it }
            current = settings
        }

        override suspend fun updateSettings(
            transform: (PlayerEngineSettings) -> PlayerEngineSettings,
        ): PlayerEngineSettings {
            val next = transform(getSettings())
            setSettings(next)
            return next
        }

        override fun observeSettings(): Flow<PlayerEngineSettings> = emptyFlow()
    }
}
