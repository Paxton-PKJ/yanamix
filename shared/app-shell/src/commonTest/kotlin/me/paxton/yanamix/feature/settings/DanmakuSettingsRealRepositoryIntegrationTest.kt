package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DanmakuSettingsRealRepositoryIntegrationTest {
    @Test
    fun corruptStoredSettingsExposeLoadErrorWithoutWritingPlaceholdersBack() = runTest {
        val secretAddress = "https://private.danmaku.example/secret-token"
        val rawSources = """[{"providerId":"dandanplay-compatible","name":"私有源","address":"$secretAddress"""
        val rawConfig = "{damaged-config"
        val store = object : SettingsStore {
            val values = mutableMapOf(
                "danmaku.sources" to rawSources,
                "danmaku.config" to rawConfig,
            )
            val writes = mutableListOf<Pair<String, String?>>()
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                writes += key to value
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val logMessages = mutableListOf<String>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logMessages += "$message | ${cause?.message.orEmpty()}"
            }
        }
        val reported = mutableListOf<Throwable>()
        val repository = RealDanmakuSettingsRepository(settingsStore = store, logger = logger)
        val holder = holder(repository, this, SettingsWriteErrors(logger) { reported += it })
        advanceUntilIdle()

        assertNotNull(holder.state.value.loadError, "读取失败时 UI 状态应显式展示失败提示")
        assertTrue(holder.state.value.sources.isEmpty(), "失败时仅保留占位，不伪造已加载源")
        assertTrue(reported.isEmpty(), "初始读取失败不应走设置写入失败回调")
        assertTrue(logMessages.any { it.contains("设置读取失败") }, "初始读取失败应记录设置读取失败日志")
        assertTrue(logMessages.none { it.contains("设置写入失败") }, "初始读取失败不得被标成设置写入失败")
        assertTrue(store.writes.isEmpty(), "UI 占位不得写回，也不得补写默认源")
        assertEquals(rawSources, store.values["danmaku.sources"])
        assertEquals(rawConfig, store.values["danmaku.config"])
        assertTrue(logMessages.none { it.contains(secretAddress) }, "错误日志不得泄露原始私有配置")

        // 后续在失败状态下触发修改，同样不得覆盖损坏原件，且写入失败仍经统一写入错误出口上报。
        holder.toggleEnabled(false)
        advanceUntilIdle()
        assertEquals(1, reported.size)
        assertTrue(reported.last() is SerializationException)
        assertTrue(store.writes.isEmpty())
        assertEquals(rawConfig, store.values["danmaku.config"])
    }

    private fun holder(
        repository: DanmakuSettingsRepository,
        scope: CoroutineScope,
        errors: SettingsWriteErrors = SettingsWriteErrors(),
        tokens: TokenStore = object : TokenStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String?) = Unit
        },
    ) = DanmakuSettingsStateHolder(repository, object : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String) = FileRef(fileName)
    }, tokens, scope, errors)
}
