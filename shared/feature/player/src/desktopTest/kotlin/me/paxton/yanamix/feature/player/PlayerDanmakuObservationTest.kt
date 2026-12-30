package me.paxton.yanamix.feature.player

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.RealDanmakuSettingsRepository
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PlayerDanmakuObservationTest {
    @Test
    fun realControllerRecompositionKeepsTheSameThreeObserversUntilRepositoryChanges() = runComposeUiTest {
        val first = CountingRepository()
        val second = CountingRepository()
        var repository by mutableStateOf(first)
        val player = FakeMediaPlayer()
        val useCase = FakeDanmakuUseCase()
        setContent {
            val controller = rememberPlayerDanmakuController(
                player, null, null, useCase, repository, FontStore,
            )
            Text(controller.panelState.config.opacity.toString())
        }
        waitForIdle()
        runOnIdle {
            assertEquals(listOf(1, 1, 1), first.created.toList())
            assertEquals(listOf(1, 1, 1), first.started.toList())
            first.config.value = DanmakuConfig(enabled = false, opacity = 0.4f)
        }
        waitForIdle()
        runOnIdle {
            first.fonts.value = listOf(DanmakuFontEntry("one", "Font", "one.ttf"))
            first.blocklist.value = listOf(BlocklistEntry("blocked"))
        }
        waitForIdle()
        runOnIdle {
            assertEquals(listOf(1, 1, 1), first.created.toList(), "配置/字体/过滤变更不得重新创建观察流")
            assertEquals(listOf(1, 1, 1), first.started.toList(), "真实 collectAsState 不得因重组重新读取存储")
            assertEquals(listOf(0, 0, 0), first.stopped.toList())
            repository = second
        }
        waitForIdle()
        runOnIdle {
            assertEquals(listOf(1, 1, 1), first.stopped.toList())
            assertEquals(listOf(1, 1, 1), second.created.toList())
            assertEquals(listOf(1, 1, 1), second.started.toList())
        }
    }

    @Test
    fun corruptStoredSettingsShowFailureWithPlaceholdersWithoutWritingBack() = runComposeUiTest {
        val rawConfig = "{corrupt-config"
        val rawFonts = "{corrupt-fonts"
        val rawBlocklist = "{corrupt-blocklist"
        val store = object : SettingsStore {
            val values = mutableMapOf(
                "danmaku.config" to rawConfig,
                "danmaku.fonts" to rawFonts,
                "danmaku.blocklist" to rawBlocklist,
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
        val repository = RealDanmakuSettingsRepository(settingsStore = store)
        val player = FakeMediaPlayer()
        val useCase = FakeDanmakuUseCase()
        val reportedWriteFailures = mutableListOf<Pair<String, Throwable>>()
        val reportedReadFailures = mutableListOf<Pair<String, Throwable>>()
        val loggedMessages = mutableListOf<String>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                loggedMessages += message
            }
        }
        lateinit var capturedPanelState: DanmakuPanelState

        setContent {
            val controller = rememberPlayerDanmakuController(
                player = player,
                media = null,
                mediaRef = null,
                danmakuUseCase = useCase,
                settingsRepository = repository,
                danmakuFontStore = FontStore,
                logger = logger,
                onSettingsWriteFailure = { op, error -> reportedWriteFailures += op to error },
                onSettingsReadFailure = { op, error -> reportedReadFailures += op to error },
            )
            capturedPanelState = controller.panelState
            Text(controller.panelState.settingsLoadError ?: "ok")
        }
        waitForIdle()
        runOnIdle {
            assertNotNull(capturedPanelState.settingsLoadError, "观察流读取失败时面板状态应展示失败提示")
            assertEquals(DanmakuConfig(), capturedPanelState.config)
            assertTrue(reportedWriteFailures.isEmpty(), "读取失败不得上报为设置写入失败")
            assertEquals(3, reportedReadFailures.size)
            assertTrue(reportedReadFailures.all { (_, error) -> error is SerializationException })
            assertTrue(loggedMessages.none { it.contains("设置写入失败") }, "读取失败日志不得标为设置写入失败")
            assertTrue(store.writes.isEmpty(), "播放器 UI 占位不得写回存储")
            assertEquals(rawConfig, store.values["danmaku.config"])
            assertEquals(rawFonts, store.values["danmaku.fonts"])
            assertEquals(rawBlocklist, store.values["danmaku.blocklist"])
        }
    }

    @Test
    fun readFailureWithoutReadCallbackLogsReadFailureNotWriteFailure() = runComposeUiTest {
        val delegate = FakeDanmakuSettingsRepository()
        val failingRepo = object : DanmakuSettingsRepository by delegate {
            override fun observeConfig(): Flow<DanmakuConfig> = flow {
                throw SerializationException("corrupt config")
            }
        }
        val loggedMessages = mutableListOf<String>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                loggedMessages += message
            }
        }
        val reportedWriteFailures = mutableListOf<Pair<String, Throwable>>()
        setContent {
            val controller = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = null,
                mediaRef = null,
                danmakuUseCase = FakeDanmakuUseCase(),
                settingsRepository = failingRepo,
                danmakuFontStore = FontStore,
                logger = logger,
                onSettingsWriteFailure = { op, err -> reportedWriteFailures += op to err },
            )
            Text(controller.panelState.settingsLoadError ?: "ok")
        }
        waitForIdle()
        runOnIdle {
            assertTrue(reportedWriteFailures.isEmpty(), "读取失败不得走 onSettingsWriteFailure")
            assertTrue(loggedMessages.any { it.contains("设置读取失败") }, "读取失败应记录设置读取失败日志")
            assertTrue(loggedMessages.none { it.contains("设置写入失败") }, "读取失败不得被标成设置写入失败")
        }
    }

    @Test
    fun upstreamCancellationExceptionDoesNotSetLoadErrorReportFailureOrWriteBack() = runComposeUiTest {
        val writes = mutableListOf<String>()
        val delegate = FakeDanmakuSettingsRepository()
        val cancellingRepo = object : DanmakuSettingsRepository by delegate {
            override fun observeConfig(): Flow<DanmakuConfig> = flow {
                throw CancellationException("upstream config cancelled")
            }
            override fun observeFonts(): Flow<List<DanmakuFontEntry>> = flow {
                throw CancellationException("upstream fonts cancelled")
            }
            override fun observeBlocklist(): Flow<List<BlocklistEntry>> = flow {
                throw CancellationException("upstream blocklist cancelled")
            }
            override suspend fun setConfig(config: DanmakuConfig) { writes += "setConfig" }
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                writes += "updateConfig"
                return delegate.updateConfig(transform)
            }
        }
        val player = FakeMediaPlayer()
        val useCase = FakeDanmakuUseCase()
        val reportedWriteFailures = mutableListOf<Pair<String, Throwable>>()
        val reportedReadFailures = mutableListOf<Pair<String, Throwable>>()
        val logged = mutableListOf<String>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += message
            }
        }
        lateinit var capturedPanelState: DanmakuPanelState

        setContent {
            val controller = rememberPlayerDanmakuController(
                player = player,
                media = null,
                mediaRef = null,
                danmakuUseCase = useCase,
                settingsRepository = cancellingRepo,
                danmakuFontStore = FontStore,
                logger = logger,
                onSettingsWriteFailure = { op, err -> reportedWriteFailures += op to err },
                onSettingsReadFailure = { op, err -> reportedReadFailures += op to err },
            )
            capturedPanelState = controller.panelState
            Text(controller.panelState.settingsLoadError ?: "ok")
        }
        waitForIdle()
        runOnIdle {
            assertNull(capturedPanelState.settingsLoadError, "上游主动抛 CancellationException 不得置 settingsLoadError")
            assertTrue(reportedWriteFailures.isEmpty(), "上游主动抛 CancellationException 不得上报设置写入错误")
            assertTrue(reportedReadFailures.isEmpty(), "上游主动抛 CancellationException 不得上报设置读取错误")
            assertTrue(logged.isEmpty(), "上游主动抛 CancellationException 不得记错误日志")
            assertTrue(writes.isEmpty(), "上游主动抛 CancellationException 不得触发写回")
        }
    }

    @Test
    fun switchingToHealthyRepositoryClearsOldLoadErrorAndReceivesNewConfig() = runComposeUiTest {
        val delegate = FakeDanmakuSettingsRepository()
        val failingRepo = object : DanmakuSettingsRepository by delegate {
            override fun observeConfig(): Flow<DanmakuConfig> = flow {
                throw SerializationException("corrupt config")
            }
        }
        val healthyConfig = DanmakuConfig(enabled = false, opacity = 0.35f)
        val healthyRepo = FakeDanmakuSettingsRepository(initialConfig = healthyConfig)
        var activeRepo by mutableStateOf<DanmakuSettingsRepository>(failingRepo)
        val player = FakeMediaPlayer()
        val useCase = FakeDanmakuUseCase()
        lateinit var capturedPanelState: DanmakuPanelState

        setContent {
            val controller = rememberPlayerDanmakuController(
                player = player,
                media = null,
                mediaRef = null,
                danmakuUseCase = useCase,
                settingsRepository = activeRepo,
                danmakuFontStore = FontStore,
            )
            capturedPanelState = controller.panelState
            Text(controller.panelState.settingsLoadError ?: "ok")
        }
        waitForIdle()
        runOnIdle {
            // fonts 和 blocklist 均为健康流且已发射，不得掩盖失败的 config 源。
            assertNotNull(capturedPanelState.settingsLoadError)
            assertEquals(setOf(DanmakuSettingsSource.Config), capturedPanelState.failedSettingsSources)
            activeRepo = healthyRepo
        }
        waitForIdle()
        runOnIdle {
            assertEquals(healthyConfig, capturedPanelState.config, "切换健康仓储后应收到新配置")
            assertNull(capturedPanelState.settingsLoadError, "切换健康仓储并收到新配置后应清除旧错误")
            assertTrue(capturedPanelState.failedSettingsSources.isEmpty())
        }
    }

    @Test
    fun explicitReloadRecoversRepairedSourceWithoutMaskingStillFailingSource() = runComposeUiTest {
        val recoveredConfig = DanmakuConfig(enabled = false, opacity = 0.6f)
        var configCorrupt = true
        var blocklistCorrupt = true
        val fontsFlow = MutableStateFlow(listOf(DanmakuFontEntry("f1", "Font1", "f1.ttf")))
        val delegate = FakeDanmakuSettingsRepository(initialConfig = recoveredConfig)
        val recoverableRepo = object : DanmakuSettingsRepository by delegate {
            override fun observeConfig(): Flow<DanmakuConfig> = flow {
                if (configCorrupt) throw SerializationException("corrupt config")
                emit(recoveredConfig)
            }
            override fun observeFonts(): Flow<List<DanmakuFontEntry>> = fontsFlow
            override fun observeBlocklist(): Flow<List<BlocklistEntry>> = flow {
                if (blocklistCorrupt) throw SerializationException("corrupt blocklist")
                emit(listOf(BlocklistEntry("ok")))
            }
        }
        lateinit var capturedPanelState: DanmakuPanelState

        setContent {
            val controller = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = null,
                mediaRef = null,
                danmakuUseCase = FakeDanmakuUseCase(),
                settingsRepository = recoverableRepo,
                danmakuFontStore = FontStore,
            )
            capturedPanelState = controller.panelState
            Text("${controller.panelState.config.opacity}:${controller.panelState.settingsLoadError ?: "ok"}")
        }
        waitForIdle()
        runOnIdle {
            assertNotNull(capturedPanelState.settingsLoadError)
            assertEquals(
                setOf(DanmakuSettingsSource.Config, DanmakuSettingsSource.Blocklist),
                capturedPanelState.failedSettingsSources,
                "健康字体流不得掩盖仍在失败的 config 与 blocklist",
            )
            // 仅修复 config，保持 blocklist 仍失败，触发显式重新加载。
            configCorrupt = false
            capturedPanelState.requestSettingsReload()
        }
        waitForIdle()
        runOnIdle {
            assertEquals(recoveredConfig, capturedPanelState.config, "显式重载后应收到恢复的新配置")
            assertEquals(
                setOf(DanmakuSettingsSource.Blocklist),
                capturedPanelState.failedSettingsSources,
                "config 恢复不得掩盖仍在失败的 blocklist",
            )
            assertNotNull(capturedPanelState.settingsLoadError)
            // 再修复 blocklist 并显式重新加载，全部错误应清除。
            blocklistCorrupt = false
            capturedPanelState.requestSettingsReload()
        }
        waitForIdle()
        runOnIdle {
            assertEquals(recoveredConfig, capturedPanelState.config)
            assertTrue(capturedPanelState.failedSettingsSources.isEmpty())
            assertNull(capturedPanelState.settingsLoadError, "所有源均恢复后应清除旧错误")
        }
    }

    private class CountingRepository : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
        val config = MutableStateFlow(DanmakuConfig(enabled = false))
        val fonts = MutableStateFlow<List<DanmakuFontEntry>>(emptyList())
        val blocklist = MutableStateFlow<List<BlocklistEntry>>(emptyList())
        val created = IntArray(3)
        val started = IntArray(3)
        val stopped = IntArray(3)
        private fun <T> observe(index: Int, values: Flow<T>): Flow<T> {
            created[index]++
            return flow {
                started[index]++
                try {
                    emitAll(values)
                } finally {
                    stopped[index]++
                }
            }
        }
        override fun observeConfig() = observe(0, config)
        override fun observeFonts() = observe(1, fonts)
        override fun observeBlocklist() = observe(2, blocklist)
    }

    private object FontStore : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String) = FileRef(fileName)
    }
}
