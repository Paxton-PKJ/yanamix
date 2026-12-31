package me.paxton.yanamix.feature.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

class PlayerInteractionObservationTest {

    private data class LogRecord(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<LogRecord>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += LogRecord(level, tag, message, cause, context)
        }
    }

    private class StubRepository(
        private val observeFlow: Flow<PlayerInteractionConfig>,
    ) : PlayerInteractionSettingsRepository {
        override suspend fun getConfig(): PlayerInteractionConfig = PlayerInteractionConfig()
        override suspend fun setConfig(config: PlayerInteractionConfig) = Unit
        override suspend fun updateConfig(
            transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
        ): PlayerInteractionConfig = transform(PlayerInteractionConfig())
        override fun observeConfig(): Flow<PlayerInteractionConfig> = observeFlow
    }

    @Test
    fun observePlayerInteractionConfigCatchesStorageAndDecodeErrorsWithSanitizedLog() = runTest {
        val logger = RecordingLogger()
        val repo = StubRepository(
            flow { throw SerializationException("raw secret json payload") },
        )

        val emissions = observePlayerInteractionConfig(repo, logger).toList()

        assertTrue(emissions.isEmpty(), "失败时应安全结束观察流，保留 collectAsState 初始回退值")
        val log = logger.entries.single()
        assertEquals(LogLevel.Error, log.level)
        assertEquals(LogDomain.Playback, log.context?.domain)
        assertNull(log.cause)
        assertTrue("设置读取失败" in log.message)
        assertTrue("SerializationException" in log.message)
        assertFalse("raw secret json payload" in log.message)
    }

    @Test
    fun observePlayerInteractionConfigRethrowsCancellationWithoutLogging() = runTest {
        val logger = RecordingLogger()
        val cancellation = CancellationException("upstream cancelled")
        val repo = StubRepository(
            flow { throw cancellation },
        )

        val thrown = assertFailsWith<CancellationException> {
            observePlayerInteractionConfig(repo, logger).toList()
        }

        assertSame(cancellation, thrown)
        assertTrue(logger.entries.isEmpty())
    }
}
