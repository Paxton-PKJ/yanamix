package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerializationException
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.DanmakuUseCase
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogSink
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger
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
        val delegate = FakeDanmakuSettingsRepository()
        val writes = mutableListOf<String>()
        val repository = object : DanmakuSettingsRepository by delegate {
            override fun observeConfig(): Flow<DanmakuConfig> = flow {
                throw SerializationException("弹幕配置解码失败 (key=danmaku.config)")
            }
            override fun observeFonts(): Flow<List<DanmakuFontEntry>> = flow {
                throw SerializationException("弹幕字体列表解码失败 (key=danmaku.fonts)")
            }
            override fun observeBlocklist(): Flow<List<BlocklistEntry>> = flow {
                throw SerializationException("弹幕屏蔽词解码失败 (key=danmaku.blocklist)")
            }
            override suspend fun setConfig(config: DanmakuConfig) { writes += "setConfig" }
            override suspend fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig): DanmakuConfig {
                writes += "updateConfig"
                return delegate.updateConfig(transform)
            }
            override suspend fun setSources(sources: List<me.paxton.yanamix.data.danmaku.DanmakuSourceEntry>) { writes += "setSources" }
            override suspend fun setBlocklist(blocklist: List<BlocklistEntry>) { writes += "setBlocklist" }
            override suspend fun setFonts(fonts: List<DanmakuFontEntry>) { writes += "setFonts" }
        }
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
            assertTrue(writes.isEmpty(), "播放器 UI 占位不得写回存储")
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

    @Test
    fun corruptSourcesOnly_manualSearchShowsLocalizedFailureWithoutOverwritingAndRecoversAfterRepair() = runComposeUiTest {
        val secretUrl = "https://private.danmaku.example/api?token=corrupt-source-secret"
        val compatibleEpisodeId = "$secretUrl|ep-77"
        var sourcesCorrupt = true
        val writes = mutableListOf<String>()
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setSources(sources: List<me.paxton.yanamix.data.danmaku.DanmakuSourceEntry>) {
                writes += "setSources"
            }
            override suspend fun updateSources(
                transform: (List<me.paxton.yanamix.data.danmaku.DanmakuSourceEntry>) -> List<me.paxton.yanamix.data.danmaku.DanmakuSourceEntry>,
            ): List<me.paxton.yanamix.data.danmaku.DanmakuSourceEntry> {
                writes += "updateSources"
                return delegate.updateSources(transform)
            }
        }
        val entries = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                synchronized(entries) { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val loggerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val storageLogger = StorageBackedLogger(noopDelegate, sink, loggerScope)
        val useCase = object : DanmakuUseCase {
            override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> =
                if (sourcesCorrupt) {
                    DomainResult.Failure(
                        DomainError.StorageFailure("Failed to read danmaku settings (danmaku.sources: JsonDecodingException)"),
                    )
                } else {
                    DomainResult.Success(DanmakuResolveOutcome.Empty)
                }

            override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> =
                DomainResult.Success(DanmakuResolveOutcome.Empty)

            override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
                if (sourcesCorrupt) {
                    DomainResult.Failure(
                        DomainError.StorageFailure("Failed to read danmaku settings (danmaku.sources: JsonDecodingException)"),
                    )
                } else {
                    DomainResult.Success(
                        listOf(
                            DanmakuSourceSearchResult(
                                providerId = "dandanplay-compatible",
                                sourceName = "自建源",
                                matches = listOf(
                                    DanmakuMatch(
                                        episodeId = compatibleEpisodeId,
                                        title = "Frieren - 第1集",
                                        score = 0.95,
                                        providerId = "dandanplay-compatible",
                                        animeTitle = "Frieren",
                                        episodeNumber = 1,
                                    ),
                                ),
                                error = null,
                            ),
                        ),
                    )
                }

            override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> =
                DomainResult.Failure(DomainError.ExternalFailure("HTTP 503"))
        }
        val media = testMedia(id = "ep-1", title = "Frieren")
        lateinit var capturedPanelState: DanmakuPanelState

        mainClock.autoAdvance = false
        setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            val controller = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = media,
                mediaRef = testRef("srv", "ep-1"),
                danmakuUseCase = useCase,
                settingsRepository = repository,
                danmakuFontStore = FontStore,
                logger = storageLogger,
            )
            capturedPanelState = controller.panelState
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                Box(modifier = Modifier.fillMaxSize()) {
                    controller.panelContent()
                    AppSnackbarHost(
                        manager = snackbarManager,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        // config/fonts/blocklist 均健康，仅 danmaku.sources 损坏。
        runOnIdle {
            assertNull(capturedPanelState.settingsLoadError)
            assertEquals("Frieren", capturedPanelState.suggestedSearchTitle)
            assertTrue(writes.isEmpty(), "仅 sources 损坏时不得补写默认源")
        }

        // 打开手动选择弹窗并首次搜索：应展示安全的本地化设置读取失败提示，而不是回到空占位。
        onNodeWithText("手动选择").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()
        onNodeWithContentDescription("搜索").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText("弹幕源设置读取失败", substring = true).assertIsDisplayed()
        runOnIdle {
            assertTrue(writes.isEmpty(), "手动搜索失败后不得补写或覆盖原始 sources 配置")
        }

        // 用户修复 sources 后重试：应清除旧错误并正常展示搜索结果（同时触发 onLoadCounts 失败以验证 episodeId 脱敏）。
        runOnIdle {
            sourcesCorrupt = false
        }
        onNodeWithContentDescription("搜索").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText("弹幕源设置读取失败", substring = true).assertDoesNotExist()
        onNodeWithText("Frieren - 第1集").assertExists()

        // 存在历史结果时再次损坏 sources 并搜索：仍须显式展示失败提示，不能只静默显示旧结果。
        runOnIdle {
            sourcesCorrupt = true
        }
        onNodeWithContentDescription("搜索").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText("弹幕源设置读取失败", substring = true).assertIsDisplayed()

        kotlinx.coroutines.runBlocking { storageLogger.close() }
        val snapshot = synchronized(entries) { entries.toList() }
        assertTrue(snapshot.isNotEmpty())
        snapshot.forEach { entry ->
            assertTrue("private.danmaku.example" !in entry.message, "message 不得暴露兼容源地址: ${entry.message}")
            assertTrue("corrupt-source-secret" !in entry.message, "message 不得暴露查询参数: ${entry.message}")
            val throwable = entry.throwableMessage.orEmpty()
            assertTrue("private.danmaku.example" !in throwable, "throwableMessage 不得暴露兼容源地址: $throwable")
            assertTrue("corrupt-source-secret" !in throwable, "throwableMessage 不得暴露查询参数: $throwable")
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            assertTrue("private.danmaku.example" !in extrasText, "extras 不得暴露兼容源地址: $extrasText")
            assertTrue("corrupt-source-secret" !in extrasText, "extras 不得暴露查询参数: $extrasText")
        }
    }

    @Test
    fun storageReadFailureWithPath_redactsStorageBackedLoggerThrowableMessageAndPreservesCallback() = runComposeUiTest {
        val secretPath = "/Users/alice/private/yanamix/danmaku-config.json"
        val secretQuery = "token=player-read-secret"
        val storageError = IllegalStateException("Cannot open $secretPath?$secretQuery")
        val delegate = FakeDanmakuSettingsRepository()
        val failingRepo = object : DanmakuSettingsRepository by delegate {
            override fun observeConfig(): Flow<DanmakuConfig> = flow {
                throw storageError
            }
        }
        val entries = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                synchronized(entries) { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val loggerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val storageLogger = StorageBackedLogger(noopDelegate, sink, loggerScope)
        val callbackReceived = mutableListOf<Pair<String, Throwable>>()
        lateinit var capturedPanelState: DanmakuPanelState

        setContent {
            val controllerNoCallback = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = null,
                mediaRef = null,
                danmakuUseCase = FakeDanmakuUseCase(),
                settingsRepository = failingRepo,
                danmakuFontStore = FontStore,
                logger = storageLogger,
            )
            capturedPanelState = controllerNoCallback.panelState
            rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = null,
                mediaRef = null,
                danmakuUseCase = FakeDanmakuUseCase(),
                settingsRepository = failingRepo,
                danmakuFontStore = FontStore,
                logger = storageLogger,
                onSettingsReadFailure = { op, err -> callbackReceived += op to err },
            )
            Text(controllerNoCallback.panelState.settingsLoadError ?: "ok")
        }
        waitForIdle()
        kotlinx.coroutines.runBlocking { storageLogger.close() }

        val panelError = assertNotNull(capturedPanelState.settingsLoadError)
        assertTrue(secretPath !in panelError, "面板错误不得暴露路径")
        assertTrue(secretQuery !in panelError, "面板错误不得暴露查询参数")
        assertEquals(1, callbackReceived.size, "诊断回调应保留")
        assertEquals(storageError, callbackReceived.single().second, "诊断回调应收到原异常以保留错误分类")

        val snapshot = synchronized(entries) { entries.toList() }
        assertTrue(snapshot.any { "设置读取失败" in it.message && "IllegalStateException" in it.message })
        snapshot.forEach { entry ->
            assertTrue(secretPath !in entry.message, "message 不得暴露路径: ${entry.message}")
            assertTrue(secretQuery !in entry.message, "message 不得暴露查询参数: ${entry.message}")
            val throwable = entry.throwableMessage.orEmpty()
            assertTrue(secretPath !in throwable, "throwableMessage 不得暴露路径: $throwable")
            assertTrue(secretQuery !in throwable, "throwableMessage 不得暴露查询参数: $throwable")
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            assertTrue(secretPath !in extrasText, "extras 不得暴露路径: $extrasText")
            assertTrue(secretQuery !in extrasText, "extras 不得暴露查询参数: $extrasText")
        }
    }

    @Test
    fun manualSearchCancellationDoesNotReportFailure() = runComposeUiTest {
        val cancellingUseCase = object : me.paxton.yanamix.data.danmaku.DanmakuUseCase by FakeDanmakuUseCase() {
            override suspend fun search(query: DanmakuSearchQuery) =
                throw CancellationException("manual search cancelled")
        }
        val logged = mutableListOf<String>()
        val logger = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
                logged += message
            }
        }
        lateinit var capturedPanelState: DanmakuPanelState

        setContent {
            val controller = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = testMedia(id = "ep-2", title = "Frieren"),
                mediaRef = testRef("srv", "ep-2"),
                danmakuUseCase = cancellingUseCase,
                settingsRepository = FakeDanmakuSettingsRepository(),
                danmakuFontStore = FontStore,
                logger = logger,
            )
            capturedPanelState = controller.panelState
            controller.panelContent()
        }
        waitForIdle()

        onNodeWithText("手动选择").performClick()
        waitForIdle()
        onNodeWithContentDescription("搜索").performClick()
        waitForIdle()

        runOnIdle {
            assertEquals(false, capturedPanelState.manualSearchLoading, "取消后应结束加载态")
            assertNull(capturedPanelState.manualSearchError, "手动搜索取消不得误报失败")
            assertNull(capturedPanelState.settingsLoadError)
            assertTrue(logged.none { "手动搜索弹幕失败" in it }, "手动搜索取消不得记失败日志")
        }
    }

    @Test
    fun manualSearchNetworkAndResponseFailuresAreNotLabeledAsSettingsReadFailure() = runComposeUiTest {
        val secretUrl = "https://private.danmaku.example/search?token=net-secret"
        var nextFailure: me.paxton.yanamix.domain.error.DomainError =
            me.paxton.yanamix.domain.error.DomainError.NetworkFailure("connect $secretUrl timed out")
        val failingUseCase = object : me.paxton.yanamix.data.danmaku.DanmakuUseCase by FakeDanmakuUseCase() {
            override suspend fun search(query: DanmakuSearchQuery) =
                me.paxton.yanamix.domain.error.DomainResult.Failure(nextFailure)
        }
        lateinit var capturedPanelState: DanmakuPanelState

        mainClock.autoAdvance = false
        setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            val controller = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = testMedia(id = "ep-3", title = "Frieren"),
                mediaRef = testRef("srv", "ep-3"),
                danmakuUseCase = failingUseCase,
                settingsRepository = FakeDanmakuSettingsRepository(),
                danmakuFontStore = FontStore,
            )
            capturedPanelState = controller.panelState
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                Box(modifier = Modifier.fillMaxSize()) {
                    controller.panelContent()
                    AppSnackbarHost(
                        manager = snackbarManager,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("手动选择").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()
        onNodeWithContentDescription("搜索").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        val netError = assertNotNull(capturedPanelState.manualSearchError)
        assertTrue("网络" in netError, "网络失败应展示网络异常提示: $netError")
        assertTrue("设置读取失败" !in netError, "网络失败不得统一标为设置读取失败: $netError")
        assertTrue(secretUrl !in netError, "面板错误不得透传原始 URL: $netError")
        onNodeWithText("网络异常", substring = true).assertIsDisplayed()

        nextFailure = me.paxton.yanamix.domain.error.DomainError.ResponseFailure("bad gateway $secretUrl", statusCode = 502)
        onNodeWithContentDescription("搜索").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        val responseError = assertNotNull(capturedPanelState.manualSearchError)
        assertTrue("502" in responseError, "响应异常应保留必要状态码: $responseError")
        assertTrue("设置读取失败" !in responseError, "响应异常不得标为设置读取失败: $responseError")
        assertTrue(secretUrl !in responseError, "面板错误不得透传原始 URL: $responseError")
        onNodeWithText("502", substring = true).assertIsDisplayed()
    }

    @Test
    fun sourceLevelSearchErrorWithPrivateAddress_panelDisplaysSanitizedStatusWithoutLeaking() = runComposeUiTest {
        val secretHost = "private.invalid"
        val secretQuery = "token=panel_marker_33"
        val privateAddress = "https://$secretHost/danmu?$secretQuery"
        val repo = FakeDanmakuSettingsRepository(
            initialSources = listOf(
                me.paxton.yanamix.data.danmaku.DanmakuSourceEntry(
                    providerId = "dandanplay-compatible",
                    name = "私有兼容源",
                    enabled = true,
                    address = privateAddress,
                ),
            ),
        )
        val entries = mutableListOf<LogEntry>()
        val sink = object : LogSink {
            override suspend fun append(entry: LogEntry) {
                synchronized(entries) { entries += entry }
            }
        }
        val noopDelegate = object : AppLogger {
            override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
        }
        val loggerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val storageLogger = StorageBackedLogger(noopDelegate, sink, loggerScope)
        val useCase = object : DanmakuUseCase {
            override suspend fun resolve(query: DanmakuSearchQuery): DomainResult<DanmakuResolveOutcome> =
                DomainResult.Success(DanmakuResolveOutcome.Empty)

            override suspend fun manualFetch(providerId: String, episodeId: String): DomainResult<DanmakuResolveOutcome> =
                DomainResult.Failure(DomainError.ExternalFailure("HTTP 502"))

            override suspend fun search(query: DanmakuSearchQuery): DomainResult<List<DanmakuSourceSearchResult>> =
                DomainResult.Success(
                    listOf(
                        DanmakuSourceSearchResult(
                            providerId = "dandanplay-compatible",
                            sourceName = "私有兼容源",
                            matches = emptyList(),
                            error = "HTTP 502",
                        ),
                    ),
                )

            override suspend fun countDanmaku(providerId: String, episodeId: String): DomainResult<Int> =
                DomainResult.Failure(DomainError.ExternalFailure("HTTP 502"))
        }
        val media = testMedia(id = "ep-panel-33", title = "Frieren")
        lateinit var capturedPanelState: DanmakuPanelState

        mainClock.autoAdvance = false
        setContent {
            val snackbarManager = remember { AppSnackbarManager() }
            val controller = rememberPlayerDanmakuController(
                player = FakeMediaPlayer(),
                media = media,
                mediaRef = testRef("srv-1", "ep-panel-33"),
                danmakuUseCase = useCase,
                settingsRepository = repo,
                danmakuFontStore = FontStore,
                logger = storageLogger,
            )
            capturedPanelState = controller.panelState
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                Box(modifier = Modifier.fillMaxSize()) {
                    controller.panelContent()
                    AppSnackbarHost(
                        manager = snackbarManager,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("手动选择").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()
        onNodeWithContentDescription("搜索").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText("HTTP 502", substring = true).assertIsDisplayed()
        onNodeWithText(secretHost, substring = true).assertDoesNotExist()
        onNodeWithText("panel_marker_33", substring = true).assertDoesNotExist()
        onNodeWithText("panel_sig_33", substring = true).assertDoesNotExist()
        onNodeWithText("raw-panel-body-33", substring = true).assertDoesNotExist()

        runOnIdle {
            val sourceError = requireNotNull(capturedPanelState.manualSearchResults.single().error)
            assertEquals("HTTP 502", sourceError)
        }

        kotlinx.coroutines.runBlocking { storageLogger.close() }
        val snapshot = synchronized(entries) { entries.toList() }
        val sensitiveMarkers = listOf(secretHost, secretQuery, "panel_sig_33", "raw-panel-body-33")
        snapshot.forEach { entry ->
            val throwable = entry.throwableMessage.orEmpty()
            val extrasText = entry.context?.extras?.entries?.joinToString { "${it.key}=${it.value}" }.orEmpty()
            for (marker in sensitiveMarkers) {
                assertTrue(marker !in entry.message, "日志 message 不得泄露 $marker: ${entry.message}")
                assertTrue(marker !in throwable, "日志 throwableMessage 不得泄露 $marker: $throwable")
                assertTrue(marker !in extrasText, "日志 extras 不得泄露 $marker: $extrasText")
            }
        }
    }

    @Test
    fun leavingCompositionCancelsSupervisedChildScopeAndInFlightDanmakuCoroutines() = runComposeUiTest {
        val delegate = FakeDanmakuSettingsRepository()
        val bindingStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        var bindingCancelled = false
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getBinding(serverId: String, mediaId: String): String? {
                bindingStarted.complete(Unit)
                try {
                    kotlinx.coroutines.CompletableDeferred<Unit>().await()
                } catch (cancellation: CancellationException) {
                    bindingCancelled = true
                    throw cancellation
                }
                return null
            }
        }
        val readFailures = mutableListOf<Pair<String, Throwable>>()
        var mounted by mutableStateOf(true)
        val player = FakeMediaPlayer()
        val useCase = FakeDanmakuUseCase()
        val media = testMedia(id = "ep-dispose", title = "DisposeShow")
        val mediaRef = testRef("srv-1", "ep-dispose")

        setContent {
            if (mounted) {
                val controller = rememberPlayerDanmakuController(
                    player = player,
                    media = media,
                    mediaRef = mediaRef,
                    danmakuUseCase = useCase,
                    settingsRepository = repository,
                    danmakuFontStore = FontStore,
                    onSettingsReadFailure = { op, err -> readFailures += op to err },
                )
                Text(controller.panelState.config.enabled.toString())
            }
        }
        waitForIdle()
        assertTrue(bindingStarted.isCompleted, "Precondition: getBinding coroutine must be in flight")

        runOnIdle { mounted = false }
        waitForIdle()

        assertTrue(bindingCancelled, "Leaving composition must cancel in-flight getBinding coroutine")
        assertTrue(readFailures.isEmpty(), "Composition disposal cancellation must not report read failure")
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
