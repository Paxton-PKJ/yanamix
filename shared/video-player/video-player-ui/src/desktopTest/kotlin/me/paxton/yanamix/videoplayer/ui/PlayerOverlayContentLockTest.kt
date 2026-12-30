package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.ui.foundation.i18n.currentLocalizedAppText
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 页面锁定后 overlay 的**组合门控**：从真实的 [PlayerOverlayContent] 装配路径进入，验证锁定时整棵常规
 * 控件（播放键、截图、统计、全屏、锁定入口本身）都不再组合，解锁后恢复。
 *
 * 为什么必须真渲染：门控若只放在某一层（例如只藏底栏而漏了顶栏/信息簇），静态读代码不易发现；只有
 * 「锁定时这些节点在语义树里都不存在」才能同时证伪「藏了」与「藏得不全」。
 *
 * 状态取 [PlayerState.Paused]：Playing 会触发 overlay 自动隐藏计时，断言会随之抖动。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerOverlayContentLockTest {
    private val playLabel = currentLocalizedAppText(simplifiedChinese = "播放", english = "Play")
    private val screenshotLabel = currentLocalizedAppText(simplifiedChinese = "截图", english = "Screenshot")
    private val statsLabel = currentLocalizedAppText(simplifiedChinese = "播放统计数据", english = "Playback stats")
    private val fullscreenLabel = currentLocalizedAppText(simplifiedChinese = "全屏", english = "Fullscreen")
    private val lockLabel = currentLocalizedAppText(simplifiedChinese = "锁定页面", english = "Lock page")

    @Test
    fun lockEntryExistsAndRequestsTheHostLockWhenOffered() {
        var requests = 0
        runComposeUiTest {
            setContent {
                Harness(lockState = PlayerPageLockState(), onRequestLock = { requests++ })
            }

            onNodeWithContentDescription(lockLabel).assertExists().performClick()
            waitForIdle()
        }

        assertEquals(1, requests, "工具栏锁入口必须触发宿主下发的锁定回调")
    }

    @Test
    fun lockedOverlayComposesNoControlsAtAll() {
        val locked = PlayerPageLockState().apply { lock() }
        runComposeUiTest {
            setContent { Harness(lockState = locked, onRequestLock = {}) }

            onNodeWithContentDescription(lockLabel).assertDoesNotExist()
            onNodeWithContentDescription(playLabel).assertDoesNotExist()
            onNodeWithContentDescription(screenshotLabel).assertDoesNotExist()
            onNodeWithContentDescription(statsLabel).assertDoesNotExist()
            onNodeWithContentDescription(fullscreenLabel).assertDoesNotExist()
        }
    }

    @Test
    fun unlockedOverlayStillShowsItsControls() {
        runComposeUiTest {
            setContent { Harness(lockState = PlayerPageLockState(), onRequestLock = {}) }

            onNodeWithContentDescription(lockLabel).assertExists()
            onNodeWithContentDescription(playLabel).assertExists()
            onNodeWithContentDescription(screenshotLabel).assertExists()
            onNodeWithContentDescription(statsLabel).assertExists()
            onNodeWithContentDescription(fullscreenLabel).assertExists()
        }
    }

    @Composable
    private fun Harness(
        lockState: PlayerPageLockState,
        onRequestLock: (() -> Unit)?,
    ) {
        Box(Modifier.background(Color.Black).size(width = 900.dp, height = 600.dp)) {
            PlayerOverlayContent(
                state = PlayerState.Paused,
                positionProvider = { PlayerPosition(position = 10.seconds, duration = 100.seconds) },
                buffering = PlayerBufferingState(isBuffering = false),
                tracks = PlayerTracks(),
                selected = SelectedTrackState(),
                sources = emptyList(),
                commandError = null,
                onPlayPause = {},
                onSeek = {},
                onStop = {},
                onExit = {},
                onVideoSelected = {},
                onAudioSelected = {},
                onSubtitleSelected = {},
                onSourceSelected = {},
                onToggleStats = {},
                onScreenshot = {},
                isFullscreen = false,
                onToggleFullscreen = {},
                pageLock = lockState,
                onRequestLock = onRequestLock,
            )
        }
    }
}
