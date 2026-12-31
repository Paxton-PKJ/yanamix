package me.paxton.yanamix.appshell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalCoroutinesApi::class)
class MpvOptionsSettingsEntryTest {

    private data class LogEntry(val level: LogLevel, val tag: String, val message: String)

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<LogEntry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += LogEntry(level, tag, message)
        }
    }

    private class FakeEngineRepository(
        initial: PlayerEngineSettings,
        private val readEntered: CompletableDeferred<Unit>? = null,
        private val releaseRead: CompletableDeferred<Unit>? = null,
        private val readFailure: Throwable? = null,
    ) : PlayerEngineSettingsRepository {
        private var current = initial
        private val writes = Mutex()
        private val version = MutableStateFlow(0L)
        var writeCount = 0

        override suspend fun getSettings(): PlayerEngineSettings {
            readEntered?.complete(Unit)
            releaseRead?.await()
            readFailure?.let { throw it }
            return current
        }

        override suspend fun setSettings(settings: PlayerEngineSettings) = writes.withLock {
            writeCount++
            current = settings
            version.value += 1L
        }

        override suspend fun updateSettings(
            transform: (PlayerEngineSettings) -> PlayerEngineSettings,
        ): PlayerEngineSettings = writes.withLock {
            val next = transform(current)
            writeCount++
            current = next
            version.value += 1L
            next
        }

        override fun observeSettings(): Flow<PlayerEngineSettings> = version.map { current }

        fun snapshot(): PlayerEngineSettings = current
    }

    @Test
    fun savingBeforeInitialLoadCompletesPreservesVideoEnhancementModeAndDraft() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val repository = FakeEngineRepository(
            initial = PlayerEngineSettings(
                videoEnhancementMode = VideoEnhancementMode.Quality,
                mpvOptionsText = "old-option=yes",
            ),
            readEntered = readEntered,
            releaseRead = releaseRead,
        )
        val state = MpvOptionsEditorState(repository, this, SettingsWriteErrors())

        val loadJob = launch { state.load() }
        readEntered.await()

        state.onDraftChanged("deband=yes")
        var navigatedBack = false
        state.save { navigatedBack = true }
        advanceUntilIdle()

        assertTrue(navigatedBack)
        assertEquals(
            PlayerEngineSettings(
                videoEnhancementMode = VideoEnhancementMode.Quality,
                mpvOptionsText = "deband=yes",
            ),
            repository.snapshot(),
        )

        releaseRead.complete(Unit)
        loadJob.join()
        advanceUntilIdle()

        // Late load must not clobber the user's edited draft
        assertEquals("deband=yes", state.draft)
        assertEquals(VideoEnhancementMode.Quality, repository.snapshot().videoEnhancementMode)
    }

    @Test
    fun loadFailureReportsReadErrorDisablesSaveAndPreservesStorage() = runTest {
        val stored = PlayerEngineSettings(
            videoEnhancementMode = VideoEnhancementMode.Performance,
            mpvOptionsText = "gpu-api=vulkan",
        )
        val repository = FakeEngineRepository(
            initial = stored,
            readFailure = IllegalStateException("disk error /private/mpv.conf"),
        )
        val logger = RecordingLogger()
        val writeFailures = mutableListOf<Throwable>()
        val state = MpvOptionsEditorState(
            repository = repository,
            appScope = this,
            writeErrors = SettingsWriteErrors(logger) { writeFailures += it },
        )

        state.load()
        state.onDraftChanged("new-draft=yes")
        assertFalse(state.canSave)
        var navigatedBack = false
        state.save { navigatedBack = true }
        advanceUntilIdle()

        assertFalse(navigatedBack)
        assertEquals(0, repository.writeCount)
        assertEquals(stored, repository.snapshot())
        assertTrue(writeFailures.isEmpty())
        val log = logger.entries.single()
        assertEquals(LogLevel.Error, log.level)
        assertEquals("AppShell", log.tag)
        assertTrue("设置读取失败" in log.message)
        assertFalse("/private/mpv.conf" in log.message)
    }
}
