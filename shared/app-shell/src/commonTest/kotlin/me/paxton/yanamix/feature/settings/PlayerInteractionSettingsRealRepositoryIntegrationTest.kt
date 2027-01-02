package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.player.RealPlayerInteractionSettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerInteractionSettingsRealRepositoryIntegrationTest {

    private data class LogEntry(val level: LogLevel, val tag: String, val message: String)

    private class RecordingLogger : AppLogger {
        val entries = mutableListOf<LogEntry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += LogEntry(level, tag, message)
        }
    }

    private class RecordingSettingsStore(initial: Map<String, String>) : SettingsStore {
        val values = initial.toMutableMap()
        val writes = mutableListOf<Pair<String, String?>>()

        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            writes += key to value
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = values[key]?.toBooleanStrictOrNull()
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) values.remove(key) else values[key] = value.toString()
        }
    }

    @Test
    fun malformedJsonLogsSanitizedWarningAndDoesNotOverwriteStorageWhenHolderLoadsOrReceivesEdit() = runTest {
        val secret = "super-secret-interaction-value"
        val raw = """{"showBufferSpeed":true,"secret":"$secret","broken":"""
        val store = RecordingSettingsStore(mapOf("player.interaction.config" to raw))
        val logger = RecordingLogger()
        val writeFailures = mutableListOf<Throwable>()
        val repo = RealPlayerInteractionSettingsRepository(store, logger = logger)
        val holderScope = CoroutineScope(coroutineContext + Job())
        try {
            val holder = PlayerInteractionSettingsStateHolder(
                repository = repo,
                scope = holderScope,
                writeErrors = SettingsWriteErrors(logger) { writeFailures += it },
            )
            advanceUntilIdle()
            assertTrue(writeFailures.isEmpty(), "读取失败本身不应上报为写入失败")

            holder.update { it.copy(showSystemTime = true) }
            advanceUntilIdle()

            assertTrue(store.writes.isEmpty(), "解码失败后任何编辑都不得覆写损坏的原件")
            assertEquals(raw, store.values["player.interaction.config"])
            assertFalse(holder.config.value.showSystemTime, "读取失败后编辑不得修改 UI 状态")
            assertEquals(1, writeFailures.size)
            writeFailures.forEach { error ->
                assertFalse(secret in error.message.orEmpty())
                assertFalse(raw in error.message.orEmpty())
            }
            assertTrue(logger.entries.any { it.level == LogLevel.Warning && it.tag == "RealPlayerInteractionSettingsRepository" })
            assertTrue(logger.entries.any { it.level == LogLevel.Error && it.tag == "PlayerInteractionSettingsStateHolder" })
            logger.entries.forEach { entry ->
                assertFalse(secret in entry.message)
                assertFalse(raw in entry.message)
            }
        } finally {
            holderScope.cancel()
        }
    }
}
