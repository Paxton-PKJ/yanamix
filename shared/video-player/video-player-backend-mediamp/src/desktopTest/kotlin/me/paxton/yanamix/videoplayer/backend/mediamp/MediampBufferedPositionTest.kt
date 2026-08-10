package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult

/**
 * 缓冲进度上报：验证适配器确实从真实 libmpv 读到 `demuxer-cache-time` 并作为
 * [me.paxton.yanamix.videoplayer.api.PlayerBufferingState.bufferedPosition] 外发——
 * 进度条的缓冲条完全依赖该字段，字段为 null 时 UI 不画缓冲条。
 *
 * 用 mpv 内建 lavfi 合成源（无网络依赖）：合成源同样经 demuxer 缓存，可产生非空的缓冲末端。
 */
class MediampBufferedPositionTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun bufferingEventsCarryBufferedPositionFromRealRuntime() {
        if (!isWindows) return
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                val media = PlayerMedia(
                    id = "buffered",
                    sources = listOf(
                        PlayerMediaSource(
                            id = "src-1",
                            uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                        ),
                    ),
                )
                assertIsSuccess(player.load(media, null))
                assertIsSuccess(player.play())

                // 首帧后 demuxer 已缓存若干秒，缓冲末端应为非空正值。
                withTimeout(30_000) { player.events.first { it is PlayerEvent.FirstFrameRendered } }
                val buffered = withTimeout(15_000) {
                    player.events
                        .first { it is PlayerEvent.BufferingChanged && it.buffering.bufferedPosition != null }
                        as PlayerEvent.BufferingChanged
                }
                val position = assertNotNull(
                    buffered.buffering.bufferedPosition,
                    "adapter never reported a bufferedPosition; the progress bar would draw no buffered track",
                )
                assertTrue(
                    position.isPositive(),
                    "bufferedPosition must be an absolute timestamp of the cached end, got $position",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    private fun assertIsSuccess(result: PlayerResult<Unit>) {
        assertTrue(result is PlayerResult.Success, "expected success, got $result")
    }
}
