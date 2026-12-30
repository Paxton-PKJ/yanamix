package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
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
 * 工具栏截图入口的**能力门控**验证：从真实的 [PlayerOverlayContent] 装配路径进入。
 *
 * 为什么要真渲染而不是断言一个布尔：入口的存在/禁用是「宿主给不给回调」与「忙不忙」两条独立输入的结果，
 * 中间任何一层漏传（overlay → controls → control row）都会让按钮永远不出现或永远可点。只有渲染出来点一下，
 * 才能同时证伪「藏了」与「接了但没生效」。
 *
 * 状态取 [PlayerState.Paused]：Playing 会触发 overlay 自动隐藏计时，控件 3 秒后消失，断言会随之抖动。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerOverlayScreenshotEntryTest {
    private val label = currentLocalizedAppText(simplifiedChinese = "截图", english = "Screenshot")

    @Test
    fun entryIsAbsentWhenTheHostOffersNoScreenshotAction() {
        runComposeUiTest {
            setContent { Harness(onScreenshot = null) }

            onNodeWithContentDescription(label).assertDoesNotExist()
        }
    }

    @Test
    fun entryExistsAndInvokesTheHostCallbackWhenOffered() {
        var clicks = 0
        runComposeUiTest {
            setContent { Harness(onScreenshot = { clicks++ }) }

            onNodeWithContentDescription(label).assertExists().performClick()
            waitForIdle()
        }

        assertEquals(1, clicks, "the toolbar entry must call the host's screenshot action")
    }

    @Test
    fun entryStaysVisibleButDisabledWhileAnActionIsInFlight() {
        var clicks = 0
        runComposeUiTest {
            setContent { Harness(onScreenshot = { clicks++ }, enabled = false) }

            val node = onNodeWithContentDescription(label)
            node.assertExists()
            node.assertIsNotEnabled()
            node.performClick()
            waitForIdle()
        }

        assertEquals(0, clicks, "a disabled entry must not start a second screenshot action")
    }

    @Composable
    private fun Harness(onScreenshot: (() -> Unit)?, enabled: Boolean = true) {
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
                onScreenshot = onScreenshot,
                screenshotEnabled = enabled,
                pageLock = PlayerPageLockState(),
            )
        }
    }
}
