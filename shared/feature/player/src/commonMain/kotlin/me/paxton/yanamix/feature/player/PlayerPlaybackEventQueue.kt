package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.videoplayer.api.PlayerEvent

/**
 * 单个播放会话桥（[PlayerPlaybackEventBridge]）的有序上报队列。
 *
 * 将可能挂起于网络 IO（如 Emby HTTP 上报）的 [PlayerPlaybackEventBridge.onEvent] 从播放器事件采集循环中
 * 解耦：采集循环只做非挂起 [enqueue]，由本队列的单协程 worker 严格按 FIFO 顺序串行执行该会话的
 * Started / Progress / Completed 上报，保证同一会话内的上报顺序与无并发竞态。
 *
 * 换集或退出时调用 [cancelPending] / [close] 会立即关闭入队并取消在途与排队上报，等待 worker 退出后再
 * 执行 [PlayerPlaybackEventBridge.close]，避免与 [PlayerPlaybackEventBridge.onEvent] 并发读写桥内状态，
 * 也避免慢请求阻塞播放器原生释放。
 */
internal class PlayerPlaybackEventQueue(
    val bridge: PlayerPlaybackEventBridge,
    scope: CoroutineScope,
    private val onEventResult: (bridge: PlayerPlaybackEventBridge, event: PlayerEvent, result: DomainResult<Unit>) -> Unit = { _, _, _ -> },
) {
    private val channel = Channel<PlayerEvent>(Channel.UNLIMITED)
    private val closeMutex = Mutex()
    private var closed = false

    private val workerJob: Job = scope.launch {
        for (event in channel) {
            ensureActive()
            val result = bridge.onEvent(event)
            ensureActive()
            onEventResult(bridge, event, result)
        }
    }

    /** 非挂起入队；队列已关闭时静默忽略（不会抛异常，也不会阻塞事件采集循环）。 */
    fun enqueue(event: PlayerEvent) {
        channel.trySend(event)
    }

    /** 非阻塞停止接收新事件并取消在途/排队上报，供退出路径在 release() 前立即调用。 */
    fun cancelPending() {
        channel.close()
        workerJob.cancel()
    }

    /**
     * 幂等关闭：停止并等待 worker 退出（避免与 [PlayerPlaybackEventBridge.onEvent] 并发访问桥状态），
     * 然后执行 [PlayerPlaybackEventBridge.close]。
     */
    suspend fun close(): DomainResult<Unit> = closeMutex.withLock {
        if (closed) return@withLock DomainResult.Success(Unit)
        closed = true
        cancelPending()
        if (currentCoroutineContext()[Job] != workerJob) {
            workerJob.join()
        }
        bridge.close()
    }
}
