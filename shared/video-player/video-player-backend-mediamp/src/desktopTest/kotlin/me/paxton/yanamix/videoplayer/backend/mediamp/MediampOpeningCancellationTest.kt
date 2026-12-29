package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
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
import me.paxton.yanamix.videoplayer.api.PlayerState
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.openani.mediamp.MediaStatus

/**
 * Opening 退出边界（静态风险 R4 的运行验证）。
 *
 * `DesktopMediampMediaPlayer.load/stop/release` 共用同一 [kotlinx.coroutines.sync.Mutex]：load 在
 * `mediamp.setMediaData` 挂起期间一直持锁。MediaMP 0.5 的 Windows 首次 open 在没有渲染环境时停在
 * Opening（见 [withMediampTestSurface] 与上游 `docs/playback-state-v2.md` §6 的 degraded
 * `surface-independent-open`），因此「取消正在 Opening 的 load」必须能真正结束并释放锁，否则
 * release（同锁）会无限等待。
 *
 * 本测试**刻意不挂 surface**：直接取消 load 后再 release，用来暴露「靠直接 release 掩盖等锁」。
 * 用上游状态信号（`mediaStatus == Opening`）证明 load 确实卡在 Opening，不用 sleep 当同步。
 *
 * 整例终止保障：`@Test(timeout = 60_000)`（沿用本模块 native 测试既有 60s 预算）在 JUnit 层兜底。
 * 协程内的 `withTimeout` 只覆盖它包裹的那一段：`cancelAndJoin` 夹在两个 `withTimeout` 之间，
 * 一旦取消路径回归使等待释放锁的 `cancelAndJoin`（或后续外部 `release()` 清理）永久挂起，
 * 控制流根本走不到后面那个 `withTimeout`，只有 JUnit 整例超时能把这个卡住的用例判失败。
 * 这是测试失败检测，不是产品路径的等待限制。
 */
class MediampOpeningCancellationTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 60_000)
    fun cancellingSurfaceBlockedOpeningReleasesCommandMutexAndAllowsNewInstance() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val factory = windowsMediampTestFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            val adapter = assertIs<DesktopMediampMediaPlayer>(player)
            try {
                val loadJob = launch {
                    player.load(
                        PlayerMedia(
                            id = "opening",
                            sources = listOf(
                                PlayerMediaSource(
                                    id = "s",
                                    uri = "av://lavfi:testsrc2=duration=30:size=320x180:rate=30",
                                ),
                            ),
                        ),
                        null,
                    )
                }

                // 显式证明已进入 Opening：上游状态信号，不是 sleep。
                withTimeout(60_000) {
                    adapter.mediamp.state.first { it.mediaStatus == MediaStatus.Opening }
                }
                // 此刻 load 仍挂在 Opening——它持有 commandMutex，尚未结束。
                assertTrue(loadJob.isActive, "load must still be suspended in Opening and hold commandMutex")

                // 真实取消 load job；load 的取消路径必须释放 commandMutex。
                // 用同预算 withTimeout 包裹：取消路径回归导致 join 卡住时在此直接失败，不留无限等待；
                // 它是显式诊断，不替代 JUnit 的整例超时兜底（见类 KDoc）。
                withTimeout(60_000) { loadJob.cancelAndJoin() }

                // release 与 load 同锁：取消后必须能拿到锁并完成，否则会在这里超时。
                val release = withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } }
                assertIs<PlayerResult.Success<Unit>>(release)
                assertEquals(PlayerState.Released, player.state.value)
            } finally {
                runCatching {
                    withTimeout(60_000) { withContext(Dispatchers.IO) { player.release() } }
                }
            }

            // 取消 + release 之后必须能新建实例：证明前一实例的锁与 native 状态没有卡住工厂。
            val second = withTimeout(60_000) { factory.createPlayer() }
            try {
                assertEquals(PlayerState.Idle, second.state.value)
            } finally {
                withContext(Dispatchers.IO) { second.release() }
            }
        }
    }
}
