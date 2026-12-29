package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import me.paxton.yanamix.videoplayer.api.CachedRange
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 缓冲段在**完整 overlay 装配路径**下的可见性验证。
 *
 * 为什么必须从 [PlayerOverlayContent] 进入：后端把已缓冲位置写在 [PlayerBufferingState] 上，
 * 而进度条组件需要它作为独立参数。中间任何一层漏传，线上就看不见缓冲段——曾真实发生过
 * （UI 去 PlayerPosition 上读了一个没人写的同名字段）。若测试直接把值传给下层组件，
 * 就会绕过这段接线，测试通过而线上不可见。因此入口必须是持有 `buffering` 状态的那一层。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerOverlayBufferedTrackWiringTest {

    private fun renderPixels(buffering: PlayerBufferingState): List<Int> {
        var pixels: List<Int> = emptyList()
        runComposeUiTest {
            setContent {
                Box(Modifier.background(Color.Black).size(width = 900.dp, height = 600.dp)) {
                    PlayerOverlayContent(
                        state = PlayerState.Playing,
                        positionProvider = { PlayerPosition(position = 10.seconds, duration = 100.seconds) },
                        buffering = buffering,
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
                        pageLock = PlayerPageLockState(),
                    )
                }
            }
            val image = onRoot().captureToImage()
            val buffer = IntArray(image.width * image.height)
            image.readPixels(buffer)
            // 比较整帧像素：缓冲段真被画出来则两次渲染必有差异；被遮住或中途漏传则完全一致。
            pixels = buffer.toList()
        }
        return pixels
    }

    @Test
    fun cachedRangesReportedByTheBackendReachTheTimeline() {
        val withCache = renderPixels(
            PlayerBufferingState(
                isBuffering = false,
                cachedRanges = listOf(CachedRange(20.seconds, 60.seconds)),
            ),
        )
        val withoutCache = renderPixels(
            PlayerBufferingState(isBuffering = false, cachedRanges = null),
        )

        require(withCache.size == withoutCache.size && withCache.isNotEmpty()) {
            "overlay render produced no comparable pixels"
        }
        val differing = withCache.indices.count { withCache[it] != withoutCache[it] }
        assertTrue(
            differing > 0,
            "reporting cachedRanges via PlayerBufferingState changed nothing on screen; " +
                "some layer between the overlay and the timeline is dropping it",
        )
    }

    @Test
    fun multipleDiscontiguousRangesReachTheTimelineDistinctly() {
        // 单段与多段必须渲染出不同结果，否则说明中间层把区间压成了「末端」这一个标量
        // （旧实现即如此），多段能力在链路上被悄悄丢弃。
        val single = renderPixels(
            PlayerBufferingState(
                isBuffering = false,
                cachedRanges = listOf(CachedRange(20.seconds, 80.seconds)),
            ),
        )
        val islands = renderPixels(
            PlayerBufferingState(
                isBuffering = false,
                cachedRanges = listOf(
                    CachedRange(20.seconds, 40.seconds),
                    CachedRange(60.seconds, 80.seconds),
                ),
            ),
        )

        val differing = single.indices.count { single[it] != islands[it] }
        assertTrue(
            differing > 0,
            "two discontiguous cached ranges rendered identically to one continuous range; " +
                "the gap between islands was lost somewhere between the API and the track",
        )
    }
}
