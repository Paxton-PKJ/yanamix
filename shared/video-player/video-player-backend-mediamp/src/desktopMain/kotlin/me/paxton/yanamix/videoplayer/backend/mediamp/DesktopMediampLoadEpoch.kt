package me.paxton.yanamix.videoplayer.backend.mediamp

/**
 * 桌面端 MediaMP 适配器的单调装载代际门（参照 `AndroidMediampMediaPlayerEpoch`）。
 *
 * `load()` / `selectSource()` 在 `mediamp.setMediaData(...)` 挂起期间不持有 `commandMutex`，使并发的
 * `pause()` / `stop()` / `release()` 与新装载可以立即介入。本门用单调递增代际号区分「当前有效装载」
 * 与「已被取代/中止的旧装载」：
 * - 所有写入都在持有 `commandMutex` 时完成；
 * - `@Volatile` 字段供 `Dispatchers.Default` 观察协程无锁读取当前是否处于装载窗口，避免旧布尔位在
 *   取消或竞态下卡死。
 */
internal class DesktopMediampLoadEpoch {
    private var counter = 0L

    @Volatile
    var current: Long? = null
        private set

    @Volatile
    var loading: Boolean = false
        private set

    @Volatile
    var released: Boolean = false
        private set

    fun begin(): Long {
        check(!released) { "Cannot begin a load epoch after release." }
        val next = ++counter
        current = next
        loading = true
        return next
    }

    fun owns(epoch: Long): Boolean = !released && current == epoch

    fun complete(epoch: Long): Boolean {
        if (!owns(epoch)) return false
        loading = false
        return true
    }

    fun invalidate() {
        current = null
        loading = false
    }

    fun invalidateIfCurrent(epoch: Long): Boolean {
        if (!owns(epoch)) return false
        invalidate()
        return true
    }

    fun release() {
        invalidate()
        released = true
    }
}
