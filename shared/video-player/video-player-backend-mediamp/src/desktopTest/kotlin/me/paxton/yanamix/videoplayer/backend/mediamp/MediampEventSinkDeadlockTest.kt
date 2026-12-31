package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.DesktopComposeCanvasPlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 桌面 MediaMP 事件发射非挂起并发守护：
 *
 * 1. 慢收集器阻塞在首个事件时，超过 32 条事件（原 replay=32、无 extraBufferCapacity 会挂起）后，
 *    `play()`、`pause()`、`seek()` 与 `release()` 仍必须在有界时间内完成，且放行后收集器无损按序收到全部事件。
 * 2. 收集器在 `SurfaceChanged` 回调内重入调用 `player.play()`（持 `commandMutex`）时，超过 32 条事件后
 *    不得与 `eventSink` 发生 AB-BA 死锁，`play()`、`pause()`、`seek()` 与 `release()` 均正常返回。
 *
 * 无需图形会话（不调用 `load`），只需 Windows MediaMP runtime；`@Test(timeout)` 仅用于检测死锁失败。
 */
class MediampEventSinkDeadlockTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test(timeout = 60_000)
    fun commandsAndReleaseCompleteWhileCollectorStallsBeyond32Events() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val firstEventSeen = CompletableDeferred<Unit>()
            val releaseCollector = CompletableDeferred<Unit>()
            val received = CopyOnWriteArrayList<PlayerEvent>()
            val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                player.events.collect { event ->
                    received += event
                    if (received.size == 1) {
                        firstEventSeen.complete(Unit)
                        releaseCollector.await()
                    }
                }
            }

            try {
                // 连续发 40 条 SurfaceChanged（远超原 32 槽缓冲），每条都在 commandMutex 下发射事件。
                repeat(20) {
                    val bindResult = withTimeout(10_000) {
                        player.bindSurface(PlayerSurfaceRequest(DesktopComposeCanvasPlayerSurface()))
                    }
                    val handle = assertIs<PlayerResult.Success<*>>(bindResult).value
                    if (it == 0) {
                        withTimeout(10_000) { firstEventSeen.await() }
                    }
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(10_000) {
                            player.unbindSurface(handle as me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle)
                        },
                    )
                }

                // 慢收集器仍卡在第 1 条事件上：play / pause / seek / release 都不得被阻塞。
                assertIs<PlayerResult.Success<Unit>>(withTimeout(10_000) { player.play() })
                assertIs<PlayerResult.Success<Unit>>(withTimeout(10_000) { player.pause() })
                // 未装载媒体时 seek 走动作级失败，仍需获取 commandMutex 并立即返回。
                assertIs<PlayerResult.Failure>(withTimeout(10_000) { player.seek(PlayerPosition(3.seconds)) })
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(10_000) { withContext(Dispatchers.IO) { player.release() } },
                )

                // 放行收集器：验证全部 40 条 SurfaceChanged 无损送达。
                releaseCollector.complete(Unit)
                withTimeout(10_000) {
                    while (received.count { it is PlayerEvent.SurfaceChanged } < 40) {
                        kotlinx.coroutines.delay(10)
                    }
                }
                assertEquals(40, received.count { it is PlayerEvent.SurfaceChanged })
            } finally {
                releaseCollector.complete(Unit)
                collector.cancel()
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test(timeout = 60_000)
    fun reentrantPlayInsideEventCollectorNeverDeadlocksBeyond32Events() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            val reentrantPlayCalls = AtomicInteger(0)
            val collector = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                player.events.collect { event ->
                    if (event is PlayerEvent.SurfaceChanged && event.handle != null) {
                        // 故意在事件收集器中同步重入 player.play()，复现历史 AB-BA 死锁条件。
                        player.play()
                        reentrantPlayCalls.incrementAndGet()
                    }
                }
            }

            try {
                repeat(20) {
                    val bind = assertIs<PlayerResult.Success<me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle>>(
                        withTimeout(10_000) {
                            player.bindSurface(PlayerSurfaceRequest(DesktopComposeCanvasPlayerSurface()))
                        },
                    )
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(10_000) { player.unbindSurface(bind.value) },
                    )
                }

                assertIs<PlayerResult.Success<Unit>>(withTimeout(10_000) { player.play() })
                assertIs<PlayerResult.Success<Unit>>(withTimeout(10_000) { player.pause() })
                assertIs<PlayerResult.Failure>(withTimeout(10_000) { player.seek(PlayerPosition(1.seconds)) })
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(10_000) { withContext(Dispatchers.IO) { player.release() } },
                )

                withTimeout(10_000) {
                    while (reentrantPlayCalls.get() < 20) {
                        kotlinx.coroutines.delay(10)
                    }
                }
                assertTrue(reentrantPlayCalls.get() >= 20)
            } finally {
                collector.cancel()
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}
