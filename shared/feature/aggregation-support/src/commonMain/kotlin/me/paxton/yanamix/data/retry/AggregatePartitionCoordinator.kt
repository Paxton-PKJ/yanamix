package me.paxton.yanamix.data.retry

import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay as coroutineDelay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.preserveItemsFrom
import me.paxton.yanamix.domain.aggregation.replacePartitionKeepingItems
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.retry.hasRetryableContentFailure
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 把一台服务器的 [Resource] 投影成该分区的 [PartitionStatus]（ADR-0066 §1 的四条判据）。
 *
 * - 从未成功加载过且没有失败 ⇒ [PartitionStatus.Loading]：这是「还没读到」，不是「读到空」。
 * - 有失败 ⇒ [PartitionStatus.Degraded]：有内容时 UI 渲染内容 + 轻提示，无内容时只有提示 +
 *   重试（决策 11：绝不清空已有内容）。
 * - 其余 ⇒ [PartitionStatus.Success]：**已加载且为空**落在这里，UI 显示真实空态，
 *   与上面的 Loading 明确区分。
 */
fun <T> Resource<List<T>>.toPartition(server: ServerProfile): ServerPartition<T> {
    val failure = lastFailure
    return ServerPartition(
        server = server,
        items = value ?: emptyList(),
        status = when {
            failure != null -> PartitionStatus.Degraded(failure)
            value == null && lastLoadedAt == null -> PartitionStatus.Loading
            else -> PartitionStatus.Success
        },
    )
}

/**
 * 聚合页多服务器分区加载与重试协调器（ADR-0054 / ADR-0066）。
 *
 * 统一承载聚合收藏、聚合历史与聚合搜索共用的 generation guard、活跃请求作废、
 * 响应式 [ServerResourceUpdate] 与一次性 [ServerPartitionUpdate] 流消费、
 * 自动/手动分区重试调度、以及页级手动刷新指示器 `revalidatingServers` 记账。
 *
 * 调用方（各 feature 的 StateHolder）仍拥有自身的 UI State 形状与领域查询上下文（如 tab、query/options），
 * 通过回调向协调器提供当前上下文判定与快照提交逻辑。与持有它的 StateHolder 一样，
 * 本对象由同一协程调度上下文串行访问。
 */
class AggregatePartitionCoordinator<T, K>(
    private val scope: CoroutineScope,
    private val retryDelay: (suspend (Duration) -> Unit)? = null,
) {
    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private val partitionRetries = PartitionRetryTracker<K>()

    // 页级手动刷新 isRefreshing 的归属（ADR-0043）：它表示「用户那次刷新还没拿到答复」，与数据层
    // Resource.isRevalidating 是两个轴，不得合并（ADR-0066 §2）。
    //
    // 按服务器记账而非「首次发射即清」：响应式路径的第一条发射来自本地缓存、几乎与订阅同时到达，
    // 沿用旧写法会让刷新指示器一闪而过。清除完全由各分区自己的终态驱动，不是超时也不是次数限制。
    private val revalidatingServers = mutableSetOf<String>()
    private var userRefreshActive = false

    val currentGeneration: Long
        get() = loadGeneration

    /**
     * 订阅基于 [Resource] 的响应式聚合流（用于聚合收藏、聚合历史）。
     */
    fun observeResourceStream(
        cachePolicy: CachePolicy,
        preservePartitions: List<ServerPartition<T>>? = null,
        isCurrent: () -> Boolean = { true },
        retryKey: (ServerProfile) -> K,
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
        onFailure: (DomainError) -> Unit,
        fetchPartition: suspend (ServerProfile) -> ServerPartition<T>,
        stream: () -> Flow<DomainResult<ServerResourceUpdate<T>>>,
    ): Long {
        val generation = invalidateActiveRequests()
        userRefreshActive = preservePartitions != null
        loadJob = scope.launch {
            stream().collect { result ->
                if (!isCurrentRequest(generation, isCurrent)) return@collect
                when (result) {
                    is DomainResult.Failure -> {
                        userRefreshActive = false
                        onFailure(result.error)
                    }
                    is DomainResult.Success -> when (val update = result.value) {
                        is ServerResourceUpdate.Initialized -> {
                            // 骨架先按「本地还没读到」建立；手动刷新时沿用旧内容，
                            // 避免刷新过程中已在屏幕上的内容消失。
                            revalidatingServers += update.servers.map { it.id.value }
                            val skeleton = ServerPartitioned(
                                update.servers.map { server ->
                                    ServerPartition(
                                        server = server,
                                        items = emptyList<T>(),
                                        status = PartitionStatus.Loading,
                                    )
                                },
                            )
                            val snapshot = if (preservePartitions == null) {
                                skeleton
                            } else {
                                skeleton.preserveItemsFrom(preservePartitions)
                            }
                            onSnapshot(snapshot, isUserRefreshStillPending())
                        }
                        is ServerResourceUpdate.Updated -> handleResourceUpdate(
                            generation = generation,
                            cachePolicy = cachePolicy,
                            server = update.server,
                            resource = update.resource,
                            key = retryKey(update.server),
                            isCurrent = isCurrent,
                            currentPartitions = currentPartitions,
                            onSnapshot = onSnapshot,
                            fetchPartition = { fetchPartition(update.server) },
                        )
                    }
                }
            }
        }
        return generation
    }

    /**
     * 订阅直接产出 [ServerPartition] 的一次性渐进聚合流（用于聚合搜索）。
     */
    fun observePartitionStream(
        preservePartitions: List<ServerPartition<T>>? = null,
        isCurrent: () -> Boolean = { true },
        retryKey: (ServerProfile) -> K,
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
        onFailure: (DomainError) -> Unit,
        fetchPartition: suspend (ServerProfile) -> ServerPartition<T>,
        stream: () -> Flow<DomainResult<ServerPartitionUpdate<T>>>,
    ): Long {
        val generation = invalidateActiveRequests()
        loadJob = scope.launch {
            stream().collect { result ->
                if (!isCurrentRequest(generation, isCurrent)) return@collect
                when (result) {
                    is DomainResult.Failure -> onFailure(result.error)
                    is DomainResult.Success -> when (val update = result.value) {
                        is ServerPartitionUpdate.Initialized -> {
                            val snapshot = if (preservePartitions == null) {
                                update.value
                            } else {
                                update.value.preserveItemsFrom(preservePartitions)
                            }
                            onSnapshot(snapshot, false)
                        }
                        is ServerPartitionUpdate.Updated -> handlePartitionUpdate(
                            generation = generation,
                            partition = update.partition,
                            key = retryKey(update.partition.server),
                            isCurrent = isCurrent,
                            currentPartitions = currentPartitions,
                            onSnapshot = onSnapshot,
                            fetchPartition = { fetchPartition(update.partition.server) },
                        )
                    }
                }
            }
        }
        return generation
    }

    /**
     * 手动单分区刷新 / 重试：首次请求立即执行（`initialFailureCount = 0`），
     * 调用方应以 `CachePolicy.ForceRefresh` 执行 [fetchPartition]（ADR-0054）。
     */
    fun retryPartition(
        server: ServerProfile,
        key: K,
        isCurrent: () -> Boolean = { true },
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
        fetchPartition: suspend () -> ServerPartition<T>,
    ) {
        val existing = currentPartitions()?.firstOrNull { it.server.id == server.id } ?: return
        val generation = loadGeneration
        val retryToken = partitionRetries.begin(key)
        replacePartitionIfCurrent(
            generation = generation,
            partition = existing.copy(status = PartitionStatus.Loading),
            isCurrent = isCurrent,
            currentPartitions = currentPartitions,
            onSnapshot = onSnapshot,
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = executeRetry(
                initialFailureCount = 0,
                fetchPartition = fetchPartition,
            )
            if (partitionRetries.isCurrent(key, retryToken)) {
                replacePartitionIfCurrent(
                    generation = generation,
                    partition = result,
                    isCurrent = isCurrent,
                    currentPartitions = currentPartitions,
                    onSnapshot = onSnapshot,
                )
            }
            partitionRetries.finish(key, retryToken)
        }
        partitionRetries.attach(key, job)
        job.start()
    }

    fun handleResourceUpdate(
        generation: Long,
        cachePolicy: CachePolicy,
        server: ServerProfile,
        resource: Resource<List<T>>,
        key: K,
        isCurrent: () -> Boolean = { true },
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
        fetchPartition: suspend () -> ServerPartition<T>,
    ) {
        if (!isCurrentRequest(generation, isCurrent)) return
        if (!resource.isRevalidating) revalidatingServers -= server.id.value
        val partition = resource.toPartition(server)
        if (shouldAutoRetry(partition, resource, cachePolicy, key)) {
            replacePartitionIfCurrent(
                generation = generation,
                partition = partition.copy(status = PartitionStatus.Loading),
                isCurrent = isCurrent,
                currentPartitions = currentPartitions,
                onSnapshot = onSnapshot,
            )
            launchAutomaticPartitionRetry(
                generation = generation,
                key = key,
                isCurrent = isCurrent,
                currentPartitions = currentPartitions,
                onSnapshot = onSnapshot,
                fetchPartition = fetchPartition,
            )
        } else {
            replacePartitionIfCurrent(
                generation = generation,
                partition = partition,
                isCurrent = isCurrent,
                currentPartitions = currentPartitions,
                onSnapshot = onSnapshot,
            )
        }
    }

    fun handlePartitionUpdate(
        generation: Long,
        partition: ServerPartition<T>,
        key: K,
        isCurrent: () -> Boolean = { true },
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
        fetchPartition: suspend () -> ServerPartition<T>,
    ) {
        if (!isCurrentRequest(generation, isCurrent)) return
        if (partition.hasRetryableContentFailure() && !partitionRetries.contains(key)) {
            replacePartitionIfCurrent(
                generation = generation,
                partition = partition.copy(status = PartitionStatus.Loading),
                isCurrent = isCurrent,
                currentPartitions = currentPartitions,
                onSnapshot = onSnapshot,
            )
            launchAutomaticPartitionRetry(
                generation = generation,
                key = key,
                isCurrent = isCurrent,
                currentPartitions = currentPartitions,
                onSnapshot = onSnapshot,
                fetchPartition = fetchPartition,
            )
        } else {
            replacePartitionIfCurrent(
                generation = generation,
                partition = partition,
                isCurrent = isCurrent,
                currentPartitions = currentPartitions,
                onSnapshot = onSnapshot,
            )
        }
    }

    /**
     * 自动分区重试的触发判据。**它控制发不发网络请求**，因此这里刻意写全，不让它随
     * `Resource` 的字段语义漂移（ADR-0066 §2 保留 [PartitionStatus] 的直接原因）。
     *
     * [hasRetryableContentFailure] 单独用是**不够**的：响应式路径下「本地有陈旧内容 + 后台重新校验
     * 失败」也会带着 `lastFailure` 发出来，而迁移前这种情况根本不重试（陈旧命中返回 `Success`，
     * 后台刷新失败只记日志）。只靠 `Degraded` 判断等于把触发条件放宽。
     *
     * 于是显式收敛为「迁移前那次 suspend 读会返回 Failure」的两种情形，一个不多、一个不少：
     * - [Resource.value] 为 null：本地没有内容，对应旧的未命中回源失败；
     * - `cachePolicy == ForceRefresh`：holder 明确要服务器真值，旧路径直接跳过缓存回源，
     *   失败即 Failure（即便本地有陈旧内容）。
     *
     * 另外要求 `!isRevalidating`：还在重新校验中的失败不是终态答复，等它自己走完。
     * 同一重试键已有重试链在跑时不再另起一条——自然收敛，不是次数上限。
     */
    fun shouldAutoRetry(
        partition: ServerPartition<T>,
        resource: Resource<List<T>>,
        cachePolicy: CachePolicy,
        key: K,
    ): Boolean {
        if (!partition.hasRetryableContentFailure()) return false
        if (resource.isRevalidating) return false
        if (partitionRetries.contains(key)) return false
        return resource.value == null || cachePolicy == CachePolicy.ForceRefresh
    }

    /**
     * 页级手动刷新指示器是否仍应亮着：只在用户确实发起过刷新、且本代号下还有服务器在重新校验时。
     * 一旦全部分区到达终态就清——由数据自己驱动，不设时限。
     */
    fun isUserRefreshStillPending(): Boolean {
        if (!userRefreshActive) return false
        if (revalidatingServers.isNotEmpty()) return true
        userRefreshActive = false
        return false
    }

    fun launchAutomaticPartitionRetry(
        generation: Long,
        key: K,
        isCurrent: () -> Boolean = { true },
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
        fetchPartition: suspend () -> ServerPartition<T>,
    ) {
        val retryToken = partitionRetries.begin(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // 自动重试同样走 ForceRefresh：本分区刚失败过，要的是服务器真值而不是本地快照（ADR-0054）。
            val result = executeRetry(
                initialFailureCount = 1,
                fetchPartition = fetchPartition,
            )
            if (partitionRetries.isCurrent(key, retryToken)) {
                replacePartitionIfCurrent(
                    generation = generation,
                    partition = result,
                    isCurrent = isCurrent,
                    currentPartitions = currentPartitions,
                    onSnapshot = onSnapshot,
                )
            }
            partitionRetries.finish(key, retryToken)
        }
        partitionRetries.attach(key, job)
        job.start()
    }

    fun replacePartitionIfCurrent(
        generation: Long,
        partition: ServerPartition<T>,
        isCurrent: () -> Boolean = { true },
        currentPartitions: () -> List<ServerPartition<T>>?,
        onSnapshot: (snapshot: ServerPartitioned<T>, isRefreshing: Boolean) -> Unit,
    ) {
        if (!isCurrentRequest(generation, isCurrent)) return
        val existing = currentPartitions() ?: return
        val snapshot = ServerPartitioned(existing).replacePartitionKeepingItems(partition)
        onSnapshot(snapshot, isUserRefreshStillPending())
    }

    fun invalidateActiveRequests(): Long {
        loadGeneration++
        loadJob?.cancel()
        loadJob = null
        partitionRetries.cancelAll()
        // 新意图会重建全部订阅，旧代号的重新校验记账一并作废，否则上一次的残留会让刷新指示器不落。
        revalidatingServers.clear()
        userRefreshActive = false
        return loadGeneration
    }

    private suspend fun executeRetry(
        initialFailureCount: Int,
        fetchPartition: suspend () -> ServerPartition<T>,
    ): ServerPartition<T> = retryContentLoad(
        initialFailureCount = initialFailureCount,
        isRetryableFailure = { it.hasRetryableContentFailure() },
        delay = { duration ->
            val customDelay = retryDelay
            if (customDelay != null) {
                customDelay(duration)
            } else {
                coroutineDelay(duration)
            }
        },
        load = fetchPartition,
    )

    private fun isCurrentRequest(generation: Long, isCurrent: () -> Boolean): Boolean =
        generation == loadGeneration && isCurrent()
}
