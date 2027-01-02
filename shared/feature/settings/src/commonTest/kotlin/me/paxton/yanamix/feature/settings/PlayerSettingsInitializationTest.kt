package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.player.BackwardCacheCapacity
import me.paxton.yanamix.data.player.FakePlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.ForwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.player.TempFileCacheLimit
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSettingsInitializationTest {

    private data class LogEntry(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<LogEntry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += LogEntry(level, tag, message, cause)
        }
    }

    private class InMemoryEngineRepository(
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

    private class InMemoryCacheRepository(
        initial: PlayerCacheConfig,
        private val readEntered: CompletableDeferred<Unit>? = null,
        private val releaseRead: CompletableDeferred<Unit>? = null,
        private val readFailure: Throwable? = null,
    ) : PlayerCacheSettingsRepository {
        private var current = initial
        private val writes = Mutex()
        private val version = MutableStateFlow(0L)
        var writeCount = 0

        override suspend fun getConfig(): PlayerCacheConfig {
            readEntered?.complete(Unit)
            releaseRead?.await()
            readFailure?.let { throw it }
            return current
        }

        override suspend fun setConfig(config: PlayerCacheConfig) = writes.withLock {
            writeCount++
            current = config
            version.value += 1L
        }

        override suspend fun updateConfig(
            transform: (PlayerCacheConfig) -> PlayerCacheConfig,
        ): PlayerCacheConfig = writes.withLock {
            val next = transform(current)
            writeCount++
            current = next
            version.value += 1L
            next
        }

        override fun observeConfig(): Flow<PlayerCacheConfig> = version.map { current }

        fun snapshot(): PlayerCacheConfig = current
    }

    @Test
    fun playerEngineEditBeforeLoadCompletesPreservesPersistedMpvOptions() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val stored = PlayerEngineSettings(
            videoEnhancementMode = VideoEnhancementMode.Off,
            mpvOptionsText = "deband=yes\nscale=ewa_lanczos",
        )
        val repository = InMemoryEngineRepository(stored, readEntered, releaseRead)
        val holder = PlayerEngineSettingsStateHolder(repository, this)

        readEntered.await()
        holder.setEnhancementMode(VideoEnhancementMode.Quality)
        assertEquals(VideoEnhancementMode.Quality, holder.settings.value.videoEnhancementMode)

        releaseRead.complete(Unit)
        advanceUntilIdle()

        val expected = stored.copy(videoEnhancementMode = VideoEnhancementMode.Quality)
        assertEquals(expected, holder.settings.value)
        assertEquals(expected, repository.snapshot())
    }

    @Test
    fun playerCacheEditBeforeLoadCompletesPreservesUntouchedPersistedFields() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val stored = PlayerCacheConfig(
            forwardDuration = ForwardCacheDuration.Min8,
            forwardCapacity = ForwardCacheCapacity.Mib512,
            backwardCapacity = BackwardCacheCapacity.Mib256,
            storage = PlayerCacheStorageChoice.TempFile,
            tempFileLimit = TempFileCacheLimit.Gib8,
        )
        val repository = InMemoryCacheRepository(stored, readEntered, releaseRead)
        val holder = PlayerCacheSettingsStateHolder(repository, PlayerCacheOptions.Desktop, this)

        readEntered.await()
        holder.selectForwardDuration(ForwardCacheDuration.Min4)
        assertEquals(ForwardCacheDuration.Min4, holder.config.value.forwardDuration)

        releaseRead.complete(Unit)
        advanceUntilIdle()

        val expected = stored.copy(forwardDuration = ForwardCacheDuration.Min4)
        assertEquals(expected, holder.config.value)
        assertEquals(expected, repository.snapshot())
    }

    @Test
    fun playerInteractionEditBeforeLoadCompletesPreservesUntouchedPersistedFields() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val stored = PlayerInteractionConfig(
            brightnessGestureEnabled = false,
            showBufferSpeed = true,
            showSystemTime = true,
            longPressSpeedMultiplier = 3.5f,
        )
        val delegate = FakePlayerInteractionSettingsRepository(stored)
        val repository = object : PlayerInteractionSettingsRepository by delegate {
            override suspend fun getConfig(): PlayerInteractionConfig {
                readEntered.complete(Unit)
                releaseRead.await()
                return delegate.getConfig()
            }
        }
        val holder = PlayerInteractionSettingsStateHolder(repository, this)

        readEntered.await()
        holder.update { it.copy(showLogo = false) }
        assertFalse(holder.config.value.showLogo)

        releaseRead.complete(Unit)
        advanceUntilIdle()

        val expected = stored.copy(showLogo = false)
        assertEquals(expected, holder.config.value)
        assertEquals(expected, delegate.getConfig())
    }

    @Test
    fun readFailureReportsReadErrorAndNeverOverwritesPersistedDataOnSubsequentEdits() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val stored = PlayerEngineSettings(
            videoEnhancementMode = VideoEnhancementMode.Performance,
            mpvOptionsText = "gpu-api=vulkan",
        )
        val repository = InMemoryEngineRepository(
            initial = stored,
            readEntered = readEntered,
            releaseRead = releaseRead,
            readFailure = IllegalStateException("corrupt storage /secret/path"),
        )
        val logger = RecordingLogger()
        val writeFailures = mutableListOf<Throwable>()
        val holderScope = CoroutineScope(coroutineContext + Job())
        try {
            val holder = PlayerEngineSettingsStateHolder(
                repository = repository,
                scope = holderScope,
                writeErrors = SettingsWriteErrors(logger) { writeFailures += it },
            )
            readEntered.await()
            // Early edit queued while initial read is in flight
            holder.setEnhancementMode(VideoEnhancementMode.Quality)
            releaseRead.complete(Unit)
            advanceUntilIdle()

            // Later edit after initial read failed
            holder.setMpvOptionsText("deband=no")
            advanceUntilIdle()

            assertTrue(holderScope.coroutineContext[Job]!!.isActive, "读取失败不应取消作用域")
            assertEquals(0, repository.writeCount, "读取失败后任何编辑都不得覆盖持久化原件")
            assertEquals(stored, repository.snapshot())
            assertEquals(PlayerEngineSettings(), holder.settings.value, "读取失败后 UI 状态不得保留未持久化编辑")
            assertEquals(2, writeFailures.size, "读取失败后的两次编辑均应上报脱敏拒绝错误")
            writeFailures.forEach { error ->
                assertFalse("/secret/path" in error.message.orEmpty())
            }
            val readLogs = logger.entries.filter { "设置读取失败:" in it.message }
            assertEquals(1, readLogs.size)
            val readLog = readLogs.single()
            assertEquals(LogLevel.Error, readLog.level)
            assertEquals("PlayerEngineSettingsStateHolder", readLog.tag)
            assertFalse("/secret/path" in readLog.message)
            assertEquals(null, readLog.cause)
            logger.entries.forEach { entry ->
                assertEquals(LogLevel.Error, entry.level)
                assertEquals("PlayerEngineSettingsStateHolder", entry.tag)
                assertFalse("/secret/path" in entry.message)
                assertEquals(null, entry.cause)
            }
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun readFailureWithoutEditsOnlyReportsReadErrorAndNeverReportsWriteFailure() = runTest {
        val stored = PlayerEngineSettings(
            videoEnhancementMode = VideoEnhancementMode.Performance,
            mpvOptionsText = "gpu-api=vulkan",
        )
        val repository = InMemoryEngineRepository(
            initial = stored,
            readFailure = IllegalStateException("corrupt storage /secret/path"),
        )
        val logger = RecordingLogger()
        val writeFailures = mutableListOf<Throwable>()
        val holderScope = CoroutineScope(coroutineContext + Job())
        try {
            val holder = PlayerEngineSettingsStateHolder(
                repository = repository,
                scope = holderScope,
                writeErrors = SettingsWriteErrors(logger) { writeFailures += it },
            )
            advanceUntilIdle()

            assertEquals(PlayerEngineSettings(), holder.settings.value)
            assertEquals(0, repository.writeCount)
            assertTrue(writeFailures.isEmpty(), "单纯读取失败不应误报为写入失败")
            val log = logger.entries.single()
            assertEquals(LogLevel.Error, log.level)
            assertEquals("PlayerEngineSettingsStateHolder", log.tag)
            assertTrue("设置读取失败" in log.message)
            assertFalse("/secret/path" in log.message)
            assertEquals(null, log.cause)
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun serializedHolderRethrowsCancellationWithoutReportingReadError() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val logger = RecordingLogger()
        val holderScope = CoroutineScope(coroutineContext + Job())
        var persistCalls = 0
        SerializedSettingsStateHolder(
            initialValue = "default",
            scope = holderScope,
            writeErrors = SettingsWriteErrors(logger),
            tag = "TestHolder",
            readOperation = "读取测试设置",
            load = {
                readEntered.complete(Unit)
                releaseRead.await()
                "loaded"
            },
            persist = { transform ->
                persistCalls++
                transform("loaded")
            },
        )
        readEntered.await()
        holderScope.cancel(CancellationException("scope closed"))
        advanceUntilIdle()

        assertTrue(logger.entries.isEmpty(), "协程取消不得记录为读取失败")
        assertEquals(0, persistCalls)
    }
}
