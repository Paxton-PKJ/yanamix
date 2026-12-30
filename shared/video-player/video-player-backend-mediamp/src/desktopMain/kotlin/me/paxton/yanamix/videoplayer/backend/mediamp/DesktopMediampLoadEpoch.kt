package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlinx.coroutines.Job

/**
 * 桌面端 MediaMP 适配器的单调装载代际门（参照 `AndroidMediampMediaPlayerEpoch`）。
 *
 * `load()` / `selectSource()` 在 `mediamp.setMediaData(...)` 挂起期间不持有 `commandMutex`，使并发的
 * `pause()` / `stop()` / `release()` 与新装载可以立即介入。本门用单调递增代际号区分「当前有效会话/装载」
 * 与「已被取代/中止的旧装载」：
 * - 所有写入都在持有 `commandMutex` 时完成；
 * - 每次 `begin()` / `invalidate()` / `release()` 会立即取消上一代际的在途 `openJob`（非阻塞，不 `join`），
 *   防止已被取代的旧装载在延迟调度后继续触发底层 `mediamp.setMediaData(...)` 覆盖新会话；
 * - `@Volatile` 字段供 `Dispatchers.Default` 观察协程无锁校验代际归属（[owns] / [ownsActive]），
 *   确保旧会话的状态、事件、位置、缓冲与外挂字幕回调无法跨越会话边界或 `stop()` / `release()`。
 */
internal class DesktopMediampLoadEpoch {
    private var counter = 0L
    private var activeOpenJob: Job? = null

    @Volatile
    var current: Long? = null
        private set

    @Volatile
    var loading: Boolean = false
        private set

    @Volatile
    var released: Boolean = false
        private set

    fun begin(openJob: Job? = null): Long {
        check(!released) { "Cannot begin a load epoch after release." }
        activeOpenJob?.cancel()
        val next = ++counter
        current = next
        loading = true
        activeOpenJob = openJob
        return next
    }

    fun owns(epoch: Long): Boolean = !released && current == epoch

    /** 仅当 [epoch] 为当前已提交（非装载中、未释放）的有效会话时返回 true。 */
    fun ownsActive(epoch: Long): Boolean = !released && !loading && current == epoch

    fun hasActiveSession(): Boolean = !released && !loading && current != null

    fun complete(epoch: Long): Boolean {
        if (!owns(epoch)) return false
        loading = false
        activeOpenJob = null
        return true
    }

    fun invalidate() {
        val previousOpen = activeOpenJob
        activeOpenJob = null
        current = null
        loading = false
        previousOpen?.cancel()
    }

    fun invalidateIfCurrent(epoch: Long): Boolean {
        if (!owns(epoch)) return false
        invalidate()
        return true
    }

    fun release() {
        released = true
        invalidate()
    }
}
