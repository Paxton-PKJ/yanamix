package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerStatsOverlayVisibilitySupport
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.mpv.MPVHandle

/**
 * 复现回路：**全页锁定的 native 前置 `setStatsOverlaySuppressed` 被在途 load 阻塞**。
 *
 * ## 用户症状
 *
 * 「缓冲时点击锁定要等首帧才生效。」原因是锁定前置必须先抑制 native 统计 OSD 才置锁
 * （`PlayerPageLockController.requestLock` → `setStatsOverlaySuppressed`），而
 * `DesktopMediampMediaPlayer` 的 `load` 与 `setStatsOverlaySuppressed` **共用同一把 `commandMutex`**，
 * 且 `load` 在 `mediamp.setMediaData` 挂起期间一直持锁。MediaMP 0.5 的 Windows 首次 open 在有 surface
 * 时一直挂到实际 SkiaLayer redrawer 就绪（≈首帧），于是「加载中/缓冲中」点锁定，抑制只能排在整段
 * load 之后，锁态要等首帧才发布。
 *
 * ## 这些用例怎么分工（前两个是「修复前红→修复后绿」的复现，其余为修复的回归守卫）
 *
 * 1. [statsSuppressionForPageLockIsNotBlockedByAnInFlightLoad]（**修复前红**，复现轮红证据见
 *    `D:/Yanamix-evidence/mediamp-0.5.1-lock-repro/repro1.log` 与同轮 XML）：load 停在 Opening 期间调
 *    `setStatsOverlaySuppressed(true)`，**期望它能在很短预算内返回**。
 * 2. [suppressionCompletesOnceTheLoadIsNoLongerInFlight]（因果对照）：取消在途 load 释放
 *    `commandMutex` 后，同一抑制调用立刻完成——证明「卡住抑制的正是那把在途 load 持有的锁」。
 * 3. [suppressionDuringAnInFlightLoadClearsTheNativeStatsBodyAndLeavesFontAndSubtitlesUntouched]：
 *    **回读真实 mpv 属性**（`osd-msg1` / `osd-font-size` / `sid`），证明抑制在在途 load 期间真的清掉了
 *    正文且不动字号/字幕；解除同样不被阻塞，并按用户请求位（本夹具为「未请求」）恢复。
 * 4. [repeatedSuppressionDuringAnInFlightLoadDoesNotDeadlockAndReleaseCompletes]：重复抑制/解除不卡死，
 *    release 能完成，释放后抑制被显式拒绝。
 *
 * 不挂 surface 是刻意的（与 [MediampOpeningCancellationTest] 同一夹具口径）：用上游状态信号
 * `mediaStatus == Opening` 确定性地证明 load 确实持锁挂在 Opening，不用 sleep 当同步。整例用 JUnit
 * `@Test(timeout=…)` 兜底，协程内 `withTimeout` 只界定被测行为的时间预算，不是产品超时。
 */
class MediampLockDuringLoadSuppressionTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 90_000)
    fun statsSuppressionForPageLockIsNotBlockedByAnInFlightLoad() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val adapter = assertIs<DesktopMediampMediaPlayer>(player)
            val loadJob = launch { player.load(syntheticMedia(), null) }
            try {
                // 上游状态信号证明 load 已挂在 Opening 且仍持有 commandMutex（不是 sleep）。
                withTimeout(60_000) {
                    adapter.mediamp.state.first { it.mediaStatus == MediaStatus.Opening }
                }
                assertTrue(loadJob.isActive, "precondition: load is still suspended in Opening and holds commandMutex")

                val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)
                // 期望：锁定的统计抑制不应排在整段 load 之后，应在短预算内返回。
                // 现状：与 load 争同一把 commandMutex，load 未结束时永远拿不到 ⇒ withTimeout 抛 TimeoutCancellationException。
                val result = withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(true) }
                assertIs<PlayerResult.Success<Unit>>(result)
            } finally {
                runCatching { withTimeout(60_000) { loadJob.cancelAndJoin() } }
                runCatching { withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } } }
            }
        }
    }

    @Test(timeout = 90_000)
    fun suppressionCompletesOnceTheLoadIsNoLongerInFlight() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val adapter = assertIs<DesktopMediampMediaPlayer>(player)
            val loadJob = launch { player.load(syntheticMedia(), null) }
            try {
                withTimeout(60_000) {
                    adapter.mediamp.state.first { it.mediaStatus == MediaStatus.Opening }
                }
                // 取消在途 load：其取消路径释放 commandMutex（见 MediampOpeningCancellationTest）。
                withTimeout(60_000) { loadJob.cancelAndJoin() }

                // 同一个抑制调用此刻必须能在短预算内完成——把「卡住抑制的是在途 load 持有的锁」坐实。
                val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)
                val result = withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(true) }
                assertIs<PlayerResult.Success<Unit>>(result)
            } finally {
                runCatching { withTimeout(60_000) { loadJob.cancelAndJoin() } }
                runCatching { withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } } }
            }
        }
    }

    /**
     * 在途 load 期间的抑制：**回读真实 mpv 属性**证明抑制真的生效（不是只信返回的 `Success`），且只动统计
     * 正文、不动字号与字幕。夹具先把统计模板写进 `osd-msg1` 模拟「上一集开着统计」，这样要清空的是真实存在
     * 的正文，不是本就为空的槽。
     */
    @Test(timeout = 90_000)
    fun suppressionDuringAnInFlightLoadClearsTheNativeStatsBodyAndLeavesFontAndSubtitlesUntouched() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val handle = assertIs<DesktopMediampMediaPlayer>(player).mediamp.impl as MPVHandle
            val loadJob = launch { player.load(syntheticMedia(), null) }
            try {
                withTimeout(60_000) {
                    assertIs<DesktopMediampMediaPlayer>(player).mediamp.state
                        .first { it.mediaStatus == MediaStatus.Opening }
                }
                assertTrue(loadJob.isActive, "precondition: load is still suspended in Opening")

                // 夹具前置：模拟「已有统计正文」（上一集开着统计）。
                assertTrue(
                    handle.setPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY, MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE),
                    "precondition: the stats template must be writable into osd-msg1",
                )
                assertTrue(
                    isStatsBodyVisible(handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY)),
                    "precondition: osd-msg1 must hold the visible stats body",
                )

                val fontBefore = handle.getPropertyString(MEDIAMP_OSD_FONT_SIZE_PROPERTY)
                val subtitleBefore = handle.getPropertyString(MEDIAMP_SUBTITLE_PROPERTY)
                assertNotNull(fontBefore, "precondition: osd-font-size must be readable")
                assertNotNull(subtitleBefore, "precondition: $MEDIAMP_SUBTITLE_PROPERTY must be readable")

                val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(true) },
                )
                assertTrue(
                    handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY).isNullOrEmpty(),
                    "suppression must clear the native stats body even while a load is in flight",
                )
                assertEquals(
                    fontBefore,
                    handle.getPropertyString(MEDIAMP_OSD_FONT_SIZE_PROPERTY),
                    "suppression during an in-flight load must not touch the stats font size",
                )
                assertEquals(
                    subtitleBefore,
                    handle.getPropertyString(MEDIAMP_SUBTITLE_PROPERTY),
                    "suppression during an in-flight load must not touch any subtitle property",
                )

                // 解除同样不被在途 load 阻塞。本夹具未经 toggleStatsOverlay 打开统计（适配器的用户请求位为
                // false），故解除后正文按「用户未请求」保持清空——这正是「按用户意图恢复」的一条边界；
                // 请求位为 true 的恢复由已加载夹具 MediampStatsOverlaySuppressionTest 覆盖。
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(false) },
                )
                assertTrue(
                    handle.getPropertyString(MEDIAMP_STATS_OVERLAY_OSD_PROPERTY).isNullOrEmpty(),
                    "restore must honor the user's requested visibility (never requested -> stays cleared)",
                )
                assertEquals(
                    fontBefore,
                    handle.getPropertyString(MEDIAMP_OSD_FONT_SIZE_PROPERTY),
                    "restore during an in-flight load must not touch the stats font size either",
                )
            } finally {
                runCatching { withTimeout(60_000) { loadJob.cancelAndJoin() } }
                runCatching { withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } } }
            }
        }
    }

    /**
     * 重复抑制/解除不得死锁（锁定抑制与 load 用不同的锁），release 仍能完成，且**释放后**抑制被显式拒绝、
     * 不再写 handle（关闭门）。
     *
     * 不在这里重复 `toggleStatsOverlay`：它按设计仍与命令路径串行（`commandMutex`），在途 load 期间调用会
     * 合法地排队等待，不是「死锁」。它的重复调用由已加载夹具
     * [MediampStatsOverlaySuppressionTest.repeatedToggleAndSuppressionOnALoadedPlayerDoNotDeadlock] 覆盖。
     */
    @Test(timeout = 90_000)
    fun repeatedSuppressionDuringAnInFlightLoadDoesNotDeadlockAndReleaseCompletes() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val loadJob = launch { player.load(syntheticMedia(), null) }
            val support = assertIs<PlayerStatsOverlayVisibilitySupport>(player)
            try {
                withTimeout(60_000) {
                    assertIs<DesktopMediampMediaPlayer>(player).mediamp.state
                        .first { it.mediaStatus == MediaStatus.Opening }
                }
                repeat(6) {
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(true) },
                    )
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(false) },
                    )
                }
                assertTrue(loadJob.isActive, "precondition: the load stays in flight throughout")

                // 取消在途 load 后才能拿到 commandMutex 完成 release（release 与 load 同锁是既有契约）。
                withTimeout(60_000) { loadJob.cancelAndJoin() }
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } },
                )

                // 释放后：抑制被显式拒绝（关闭门），且不再触碰已拆除的 handle。
                assertIs<PlayerResult.Failure>(
                    withTimeout(SUPPRESSION_BUDGET_MS) { support.setStatsOverlaySuppressed(true) },
                )
            } finally {
                runCatching { withTimeout(60_000) { loadJob.cancelAndJoin() } }
                runCatching { withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } } }
            }
        }
    }

    private fun syntheticMedia(): PlayerMedia = PlayerMedia(
        id = "lock-during-load",
        title = "lock-during-load",
        duration = 30.seconds,
        sources = listOf(
            PlayerMediaSource(
                id = "src",
                uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 320, height = 180))),
            ),
        ),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 320, height = 180))),
    )

    /** `osd-msg1` 是模板文本，正文可见＝仍含 Video 段标题（清空后为空）。 */
    private fun isStatsBodyVisible(body: String?): Boolean = body != null && body.contains("=== Video ===")

    private companion object {
        /**
         * 抑制的时间预算。刻意取小：本夹具下 load 无 surface ⇒ 永远不会结束，正常实现应在毫秒级返回；
         * 2s 远大于一次 OSD 属性写，只用来把「被 load 阻塞」与「正常完成」分开。
         */
        const val SUPPRESSION_BUDGET_MS = 2_000L

        /** 后端选轨时实际写入的 mpv 字幕属性；用于断言锁定切换不触碰字幕配置。 */
        const val MEDIAMP_SUBTITLE_PROPERTY = "sid"
    }
}
