package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerStatsOverlayVisibilitySupport
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import org.junit.Assume.assumeTrue
import org.openani.mediamp.mpv.MPVHandle

/**
 * 全页锁定用的 native 统计 OSD 抑制：**读回真实 mpv 属性**验证「抑制清正文、解除按原请求恢复」，
 * 而不是只信一个布尔标志。
 *
 * 为什么必须读属性：`osd-msg1` 是 mpv 侧的常驻消息槽，正文是否真的被清掉只有回读才知道；只断言方法的
 * 返回值会把「算了个值但没写进 native」判成通过。属性回读口径与 [MediampDemuxerCacheOverrideTest] 一致。
 *
 * 无 Windows 或图形会话不可用时 JUnit `Assume` 显式跳过（MediaMP 0.5 的首次装载依赖真实 redrawer）。
 */
class MediampStatsOverlaySuppressionTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    private val sourceUri = "av://lavfi:testsrc2=duration=30:size=640x360:rate=30"

    @Test
    fun suppressionClearsTheBodyAndRestoreReappliesTheRequestedVisibility() = runBlocking {
        assumePreconditions()
        withLoadedPlayer { player, handle ->
            assertIs<PlayerResult.Success<Unit>>(player.toggleStatsOverlay())
            assertTrue(
                isStatsBodyVisible(handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY)),
                "precondition: toggling the stats overlay on must write the body into osd-msg1",
            )

            // 抑制只改**正文**：字号（用户设置）与字幕属性都必须在整个锁定切换中保持逐字节不变。
            val fontBefore = handle.getPropertyString(MEDIAMP_OSD_FONT_SIZE_PROPERTY)
            val subtitleBefore = handle.getPropertyString(MEDIAMP_SUBTITLE_PROPERTY)
            assertNotNull(fontBefore, "precondition: osd-font-size must be readable")
            assertNotNull(subtitleBefore, "precondition: $MEDIAMP_SUBTITLE_PROPERTY must be readable")

            val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)
            assertIs<PlayerResult.Success<Unit>>(support.setStatsOverlaySuppressed(true))
            assertTrue(
                handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY).isNullOrEmpty(),
                "suppression must clear the native stats body",
            )
            assertEquals(
                fontBefore,
                handle.getPropertyString(MEDIAMP_OSD_FONT_SIZE_PROPERTY),
                "locking suppression must not touch the stats font size",
            )
            assertEquals(
                subtitleBefore,
                handle.getPropertyString(MEDIAMP_SUBTITLE_PROPERTY),
                "locking suppression must not touch any subtitle property",
            )

            assertIs<PlayerResult.Success<Unit>>(support.setStatsOverlaySuppressed(false))
            assertTrue(
                isStatsBodyVisible(handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY)),
                "restore must re-apply the user's originally requested visibility",
            )
            assertEquals(
                fontBefore,
                handle.getPropertyString(MEDIAMP_OSD_FONT_SIZE_PROPERTY),
                "restore must not touch the stats font size either",
            )
            assertEquals(
                subtitleBefore,
                handle.getPropertyString(MEDIAMP_SUBTITLE_PROPERTY),
                "restore must not touch any subtitle property",
            )
        }
    }

    @Test
    fun suppressionNeverTurnsOnAnOverlayTheUserNeverRequested() = runBlocking {
        assumePreconditions()
        withLoadedPlayer { player, handle ->
            val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)

            assertIs<PlayerResult.Success<Unit>>(support.setStatsOverlaySuppressed(true))
            assertTrue(handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY).isNullOrEmpty())

            // 用户从未开统计：抑制解除后必须仍是关的（不得顺手把它打开）。
            assertIs<PlayerResult.Success<Unit>>(support.setStatsOverlaySuppressed(false))
            assertTrue(
                handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY).isNullOrEmpty(),
                "restore must not turn on a stats overlay the user never requested",
            )
        }
    }

    /**
     * 重复 `toggleStatsOverlay` 与抑制/恢复不得死锁：`toggleStatsOverlay` 经 `commandMutex → statsOverlayMutex`
     * 取锁，抑制/恢复只取 `statsOverlayMutex`，唯一锁序成立时二者交替串行都能完成。整例 JUnit 超时兜底。
     */
    @Test(timeout = 120_000)
    fun repeatedToggleAndSuppressionOnALoadedPlayerDoNotDeadlock() = runBlocking {
        assumePreconditions()
        withLoadedPlayer { player, _ ->
            val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)
            repeat(6) {
                assertIs<PlayerResult.Success<Unit>>(player.toggleStatsOverlay())
                assertIs<PlayerResult.Success<Unit>>(support.setStatsOverlaySuppressed(true))
                assertIs<PlayerResult.Success<Unit>>(support.setStatsOverlaySuppressed(false))
                assertIs<PlayerResult.Success<Unit>>(player.toggleStatsOverlay())
            }
        }
    }

    private fun assumePreconditions() {        assumeTrue("MediaMP Windows runtime is required", isWindows)
        assumeGraphicsEnvironment()
    }

    /** `osd-msg1` 是模板文本，正文可见＝仍含 Video 段标题（清空后为空）。 */
    private fun isStatsBodyVisible(body: String?): Boolean = body != null && body.contains("=== Video ===")

    /** 用于断言锁定切换不触碰字幕：`sid` 是后端选轨时实际写入的 mpv 字幕属性。 */
    private companion object {
        const val MEDIAMP_SUBTITLE_PROPERTY = "sid"
    }

    private suspend fun withLoadedPlayer(block: suspend (MediaPlayer, MPVHandle) -> Unit) {
        val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
        try {
            withMediampTestSurfaceWindow(player) {
                coroutineScope {
                    val firstFrame = async(start = CoroutineStart.UNDISPATCHED) {
                        player.events.first { it is PlayerEvent.FirstFrameRendered }
                    }
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(60_000) { player.load(syntheticMedia(), null) },
                    )
                    // MediaMP 的 FirstFrameRendered 由「播放意图 + 首个 time-pos」驱动（见 PlaybackLoop 测试），
                    // 未表达播放意图时不会到达，故先 play 再等首帧。
                    assertIs<PlayerResult.Success<Unit>>(player.play())
                    withTimeout(30_000) { firstFrame.await() }
                }
                block(player, (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle)
            }
        } finally {
            withContext(Dispatchers.IO) { player.release() }
        }
    }

    private fun syntheticMedia(): PlayerMedia = PlayerMedia(
        id = "stats-suppression",
        title = "stats-suppression",
        duration = 30.seconds,
        sources = listOf(
            PlayerMediaSource(
                id = "stats-src",
                uri = sourceUri,
                tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
            ),
        ),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
    )
}
