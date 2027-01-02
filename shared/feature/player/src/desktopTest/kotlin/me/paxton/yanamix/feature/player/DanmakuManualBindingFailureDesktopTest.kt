package me.paxton.yanamix.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DanmakuManualBindingFailureDesktopTest {

    @Test
    fun manualSelectionPanelRendersSafeLocalizedBindingFailureAndClearsOnRetry() = runComposeUiTest {
        val sensitiveError = IllegalStateException(
            "SQLITE_READONLY C:\\Users\\alice\\yanamix\\settings.db /home/alice/bindings.json " +
                "https://cdn.example.invalid/danmaku?X-Amz-Signature=deadbeef&token=secret_tok_99",
        )
        var failBindingWrite = true
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                if (failBindingWrite) throw sensitiveError
                delegate.setBinding(serverId, mediaId, episodeId)
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("d1")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        val reported = mutableListOf<Pair<String, Throwable>>()
        lateinit var loader: PlayerDanmakuLoader

        mainClock.autoAdvance = false
        setContent {
            val scope: CoroutineScope = rememberCoroutineScope()
            val snackbarManager = remember { AppSnackbarManager() }
            loader = PlayerDanmakuLoader(
                scope = scope,
                useCase = useCase,
                settingsRepository = repository,
                host = target,
                panelState = panelState,
                logger = null,
                onSettingsWriteFailure = { op, error -> reported += op to error },
            )
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column {
                            ManualSelectionSection(
                                state = panelState,
                                onManualSearch = {},
                                onManualSelect = {},
                                onLoadCounts = {},
                            )
                        }
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        mainClock.advanceTimeBy(500)
        waitForIdle()

        val item = ManualSelectItem("provider-a", "ep-1", "Episode 1")
        val mediaRef = testRef("server-1", "media-1")
        runOnIdle { loader.manualSelect(item, mediaRef) }
        mainClock.advanceTimeBy(500)
        waitForIdle()

        // 面板通过底部 AppSnackbar 渲染安全本地化文案，绝不泄漏路径、查询串或异常原文。
        onNodeWithText("弹幕选集绑定保存失败。").assertIsDisplayed()
        listOf("C:\\Users", "/home/alice", "X-Amz-Signature", "secret_tok_99", "SQLITE_READONLY").forEach { fragment ->
            onNodeWithText(fragment, substring = true).assertDoesNotExist()
        }
        assertEquals(1, reported.size)
        assertEquals(DanmakuBindingSaveOperation, reported.single().first)
        assertSame(sensitiveError, reported.single().second)
        assertTrue(target.loadedIds.isEmpty())

        // 重试成功后旧错误提示消失并提交弹幕。
        failBindingWrite = false
        runOnIdle { loader.manualSelect(item, mediaRef) }
        mainClock.advanceTimeBy(500)
        waitForIdle()

        onNodeWithText("弹幕选集绑定保存失败。").assertDoesNotExist()
        assertEquals(listOf("d1"), target.loadedIds)
    }

    @Test
    fun manualSelectionPanelReEnablesResultsAfterBindingWriteCancellation() = runComposeUiTest {
        var cancelNextBinding = true
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                if (cancelNextBinding) {
                    cancelNextBinding = false
                    throw CancellationException("binding write cancelled")
                }
                delegate.setBinding(serverId, mediaId, episodeId)
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, episodeId ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("dm-$episodeId")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panelState = DanmakuPanelState()
        panelState.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "provider-a",
                    sourceName = "SrcManual",
                    matches = listOf(
                        DanmakuMatch(
                            providerId = "provider-a",
                            episodeId = "ep-1",
                            title = "第 1 集",
                            score = 0.95,
                        ),
                    ),
                    error = null,
                ),
            ),
        )
        val reported = mutableListOf<Throwable>()
        val mediaRef = testRef("server-1", "media-1")
        lateinit var loader: PlayerDanmakuLoader

        mainClock.autoAdvance = false
        setContent {
            val scope: CoroutineScope = rememberCoroutineScope()
            val snackbarManager = remember { AppSnackbarManager() }
            loader = PlayerDanmakuLoader(
                scope = scope,
                useCase = useCase,
                settingsRepository = repository,
                host = target,
                panelState = panelState,
                logger = null,
                onSettingsWriteFailure = { _, error -> reported += error },
            )
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column {
                            ManualSelectionSection(
                                state = panelState,
                                onManualSearch = {},
                                onManualSelect = { item -> loader.manualSelect(item, mediaRef) },
                                onLoadCounts = {},
                            )
                        }
                        AppSnackbarHost(
                            manager = snackbarManager,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
        mainClock.advanceTimeBy(500)
        waitForIdle()

        // 首次点击触发绑定写入取消：不得停留加载态，不得报错或误提交，结果行恢复可点。
        onNodeWithText("第 1 集").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        assertFalse(panelState.manualFetchLoading)
        onNodeWithText("正在加载弹幕…").assertDoesNotExist()
        onNodeWithText("弹幕选集绑定保存失败。").assertDoesNotExist()
        assertTrue(reported.isEmpty())
        assertTrue(target.loadedIds.isEmpty())

        // 再次点击同一结果行可重新选集并成功提交。
        onNodeWithText("第 1 集").performClick()
        mainClock.advanceTimeBy(500)
        waitForIdle()

        assertFalse(panelState.manualFetchLoading)
        assertEquals(listOf("dm-ep-1"), target.loadedIds)
        assertEquals("provider-a|ep-1", delegate.getBinding("server-1", "media-1"))
    }
}
