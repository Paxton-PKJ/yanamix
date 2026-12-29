package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * release 顺序（work 2676d3de 第 3 项）：`mediamp.close()` 之后不得再访问 handle。修复前 release 先 close、再在
 * 状态机线程上 restore 增强属性（写 handle），最后才 `scope.cancel()`（不等待），缓冲采样等观察协程在 close 之后
 * 仍可能读 handle。修复后 release 返回时观察协程与增强命令都已结束，Released 只由 release 自己发出一次。
 *
 * 无需 surface；`@Test(timeout)` 只用于测试失败检测，沿用本模块 native 测试的 60s 预算。
 */
class MediampReleaseOrderTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 60_000)
    fun releaseStopsBackgroundWorkBeforeReturningAndPublishesReleasedOnce() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val adapter = assertIs<DesktopMediampMediaPlayer>(player)
            val stateEvents = async(start = CoroutineStart.UNDISPATCHED) {
                player.events
                    .filterIsInstance<PlayerEvent.StateChanged>()
                    .takeWhile { it.to != PlayerState.Released }
                    .toList()
            }

            assertIs<PlayerResult.Success<Unit>>(withContext(Dispatchers.IO) { player.release() })

            assertTrue(adapter.backgroundWorkStoppedForTest(), "release 返回时观察协程与增强命令必须已结束")
            assertEquals(PlayerState.Released, player.state.value)
            // takeWhile 在首个 Released 处结束：之前不得已经出现过 Released（观察协程不再并发发出）。
            withTimeout(10_000) { stateEvents.await() }
                .forEach { assertTrue(it.from != PlayerState.Released, "Released 之后不得再有状态转移: $it") }
        }
    }
}
