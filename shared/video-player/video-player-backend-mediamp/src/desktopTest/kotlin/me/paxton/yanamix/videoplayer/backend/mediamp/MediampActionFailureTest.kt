package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 动作失败语义（work 2676d3de 第 2 项）在真实 MediaMP 适配器上的守护：选轨、seek、统计层这类动作失败只返回
 * [PlayerResult.Failure]，不经 `fail()` 把公共状态切到 [PlayerState.Error]，也不发 [PlayerEvent.ErrorOccurred]。
 *
 * 用「未装载媒体」制造前置校验失败：无需 surface、无需图形环境，只需 Windows MediaMP runtime。
 * 整例 `@Test(timeout)` 只用于测试失败检测，不是产品路径的等待限制（沿用本模块 native 测试的 60s 预算）。
 */
class MediampActionFailureTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 60_000)
    fun actionPreconditionFailuresStayLocal() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            withPlayer { player ->
                val errorEvent = async(start = CoroutineStart.UNDISPATCHED) {
                    // 有任何 ErrorOccurred 进入事件流即判失败；正常情况下它不会完成，结束时取消。
                    player.events.collect { if (it is PlayerEvent.ErrorOccurred) error("unexpected $it") }
                }

                assertIs<PlayerError.InvalidState>(
                    assertIs<PlayerResult.Failure>(player.selectAudioTrack("a1")).error,
                )
                assertIs<PlayerError.InvalidState>(
                    assertIs<PlayerResult.Failure>(player.selectSubtitleTrack("s1")).error,
                )
                assertIs<PlayerError.InvalidState>(
                    assertIs<PlayerResult.Failure>(player.selectVideoTrack("v1")).error,
                )
                assertIs<PlayerError.InvalidState>(
                    assertIs<PlayerResult.Failure>(player.selectSource("src")).error,
                )
                assertIs<PlayerError.InvalidState>(
                    assertIs<PlayerResult.Failure>(player.seek(PlayerPosition(3.seconds))).error,
                )
                assertIs<PlayerError.InvalidState>(
                    assertIs<PlayerResult.Failure>(player.toggleStatsOverlay()).error,
                )

                assertEquals(PlayerState.Idle, player.state.value, "动作前置校验失败不得切 Error")
                assertFalse(errorEvent.isCompleted, "动作失败不得发 ErrorOccurred")
                errorEvent.cancel()
            }
        }
    }

    /** 第 8 项：适配器从不构造 PauseCheckpoint，能力位不得声称支持。 */
    @Test
    fun capabilitiesDoNotClaimPauseCheckpointThatIsNeverEmitted() {
        assertFalse(mediampWindowsCapabilities().eventCapabilities.supportsPauseCheckpoint)
    }

    private suspend fun withPlayer(block: suspend (MediaPlayer) -> Unit) {
        val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
        try {
            block(player)
        } finally {
            withContext(Dispatchers.IO) { player.release() }
        }
    }
}
