package me.paxton.yanamix.appshell.image

import kotlin.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 图片日志树的**新建时机**：把「同一页面 + 同一服务器 + 同一类型」的图片请求切成一批一批，每批各成一棵
 * 日志树（ADR-0048 决策 24）。
 *
 * 为什么必须有这个东西：原先分组 traceId 是 `(页面, 服务器, 类型)` 的**纯身份函数**、不含任何时间成分，
 * 于是整个应用运行期内该组合只有一个节点，离开页面再回来生成的键完全相同、新一批图片被追加进上次那个
 * 节点。更糟的是 `buildOperationNode` 用 `entries.minOf { timestamp }` 作节点排序时间、顶层又按时间倒序，
 * 故该节点被永久钉在**首次出现**的时刻、随新日志到来不断下沉；此后所有新图片请求都进了一个沉到列表底部
 * 的旧节点——在实时追加视图里等于看不见。（拦截器原注释「离开页面即产生新 traceId，旧节点自然封口」
 * 是错的：键里没有任何随离开而变的东西。）
 *
 * 批次边界由两个机制叠加决定（用户选定的组合方案）：
 *
 * 1. **访问令牌**（[LocalImagePageVisit]，硬边界）：每次进入页面即换新令牌，因而离开后立刻回来也开新树。
 *    它已并入调用方传来的 `groupKey`，本类不感知其含义。
 * 2. **在途计数 + 空闲间隔**（软边界，本类职责）：只要该组还有请求在途就绝不开新批；全部完成后若静默
 *    超过 [idleGapMs]，下一个请求开新批。
 *
 * 在途计数是主力，它使阈值取值不敏感：滚动中连续加载总有请求在途 → 始终一批；长下载（可能持续数秒）
 * 也不会因「耗时超过阈值」被误切成两批——只按「全部完成后的静默时长」判断，这是单看时间戳做不到的。
 *
 * 线程安全：Coil 从多个协程并发调用拦截器，故全部状态由 [mutex] 保护（拦截器本身是 suspend，可挂起加锁）。
 */
internal class ImageLogBatchTracker(
    /**
     * 全部请求完成后，静默多久算「下一波」。
     *
     * **新增阈值的依据**（AGENTS 要求逐条说明）：
     * - 依据一：一波图片加载是**亚秒级**并发涌入。ADR-0049 已实测记录「一次页面加载会并发数十个图片
     *   请求 → 上百条日志在数百毫秒内涌入」（那是 150ms 刷新合并窗口的依据）。1 秒静默远大于波内间隔。
     * - 依据二：本阈值只在「全部完成后再等多久才算新一波」这一点上起作用——在途计数已挡住波内切分，
     *   故取值不敏感，1s 上下浮动不改变观感。
     * - 影响范围：**只决定日志分组粒度**。不丢日志、不截断内容、不让任何请求失败、不改变图片加载行为；
     *   取值偏小只是分得更细，偏大只是合得更粗，两端都不产生错误信息。
     * - 可调整：构造参数（测试注入固定时钟与自定义间隔），非埋在函数体里的字面量。
     */
    private val idleGapMs: Long = DefaultIdleGapMs,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private val states = mutableMapOf<String, GroupState>()

    /**
     * 全局单调批次号。
     *
     * 为什么不是「每组各自从 0 计数」：那样一来 [pruneIdle] 清掉空闲组之后，该组的下一批会重新从 0 开始、
     * 与它自己早先那个 0 号批次撞键，日志遂被合回同一棵树——正是本类要消除的问题。全局单调号使清理
     * 完全安全，也因此不需要给 [states] 设任何条数上限。
     */
    private var nextBatchId: Long = 0L

    /** 请求进入：返回它所属的批次号。必须与 [endRequest] 成对调用。 */
    suspend fun beginRequest(groupKey: String): Long = mutex.withLock {
        val now = nowMs()
        val existing = states[groupKey]
        val batchId = if (existing != null && !existing.isIdle(now, idleGapMs)) {
            existing.inFlight += 1
            existing.lastActivityAt = now
            existing.batchId
        } else {
            nextBatchId += 1
            states[groupKey] = GroupState(
                batchId = nextBatchId,
                inFlight = 1,
                lastActivityAt = now,
            )
            nextBatchId
        }
        pruneIdle(now, keep = groupKey)
        batchId
    }

    /**
     * 请求离开（成功 / 失败 / 取消都必须调用）。
     *
     * 调用方须放在 `finally` 里：取消若不释放在途计数，该组的计数永远回不到 0，此后**再也不会开新批**，
     * 退化成本类要修的那个原始缺陷。而取消在图片链路上是高频的（滚动离屏、关选集抽屉、切集）。
     */
    suspend fun endRequest(groupKey: String) {
        mutex.withLock {
            val state = states[groupKey] ?: return@withLock
            if (state.inFlight > 0) state.inFlight -= 1
            state.lastActivityAt = nowMs()
        }
    }

    /**
     * 清掉已空闲的组：它们下次请求必然开新批，留着只占内存。
     *
     * 由此 [states] 只保留「最近一个空闲窗口内活跃过的组」，规模自然有界——不需要人为条数上限。
     * 保留当前组（[keep]）：它刚在本次调用里被写入，清掉会让紧随其后的请求再开一批。
     */
    private fun pruneIdle(now: Long, keep: String) {
        if (states.size <= 1) return
        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != keep && entry.value.isIdle(now, idleGapMs)) iterator.remove()
        }
    }

    private class GroupState(
        val batchId: Long,
        var inFlight: Int,
        var lastActivityAt: Long,
    ) {
        /** 空闲 = 无请求在途 **且** 静默已超过间隔。两个条件缺一不可，见类文档。 */
        fun isIdle(now: Long, idleGapMs: Long): Boolean =
            inFlight == 0 && now - lastActivityAt > idleGapMs
    }

    internal companion object {
        const val DefaultIdleGapMs: Long = 1_000L
    }
}
