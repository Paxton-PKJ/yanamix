package me.paxton.yanamix.appshell

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationState
import me.paxton.yanamix.data.sync.SyncAttention
import me.paxton.yanamix.data.sync.SyncQueueRow
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadge
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadgeSeverity

/**
 * 「壳层从队列快照里读什么」这一 seam 的**纯 Compose Runtime** 验证（**无 Owner**、无 UI 场景 / 无 Canvas /
 * 无 MaterialTheme / 无 Skia / 无原生窗口 / 不用 `runComposeUiTest`）。
 *
 * 要判别的性质：`AppShell` 原先 `collectAsState` **整份** [SyncQueueSnapshot]，任何一行字段变化都会让壳层
 * 组合体重跑；改成 [rememberSyncQueueShellUiState] 后只读 [SyncQueueShellUiState]（角标 + 失败 id 集合），
 * 于是「对壳层不可见的原始变化」不再触发重组，而「壳层真在乎的变化」仍然传播。
 *
 * 装置：`Recomposer` + `BroadcastFrameClock`（`compose-runtime` 公共 API）+ **空操作 Applier**。本文件组合的
 * 只有 `State` 读取与计数器，**不建立任何 UI 节点**，因此 Applier 无事可做、也不 measure/draw。帧由测试显式
 * `sendFrame` 推进；每推一次帧都 `Snapshot.sendApplyNotifications()`。
 *
 * 计数口径：把「消费者作用域被重新执行」的次数直接记在组合体里。该组合体 `read` 了状态，被 invalidate 才会
 * 再次执行 —— 这就是这一层的 commit 次数，不依赖任何第三方探针。
 *
 * 敏感性对照（否则「不重组」可能只是「什么都没测到」）：
 * [rawFullSnapshotConsumerRecomposesOnShellBlindChanges] 用**同一装置、同一夹具、同一断言口径**
 * 驱动**旧口径**（整快照 `collectAsState`），要求计数**必须增加**。
 */
class SyncQueueShellUiStateCompositionTest {

    // ------------------------------------------------------------------------------------------
    // 投影本身（纯函数）
    // ------------------------------------------------------------------------------------------

    @Test
    fun projectionCarriesBadgeAndFailedIdsFromTheSameSnapshot() {
        val projected = projectSyncQueueShellUiState(
            snapshot(
                rows = listOf(
                    queueRow(id = 7L, state = PendingOperationState.Failed, lastErrorKind = "http_500"),
                    queueRow(id = 9L, state = PendingOperationState.Failed, lastErrorKind = "http_500"),
                    queueRow(id = 11L, state = PendingOperationState.Pending),
                ),
                attention = SyncAttention.Failed,
                attentionCount = 2,
            ),
        )

        assertEquals(
            YanamixNavigationBadge(YanamixNavigationBadgeSeverity.Failure, 2),
            projected.badge,
            "角标仍由同一个 syncNavigationBadge 派生（Failed → Failure，数字取该档计数）",
        )
        assertEquals(setOf(7L, 9L), projected.failedIds, "失败集合 = state == Failed 的行 id（与原先内联口径逐字一致）")
    }

    @Test
    fun projectionOfNoneAttentionYieldsNoBadgeAndNoFailedIds() {
        val projected = projectSyncQueueShellUiState(
            snapshot(rows = listOf(queueRow(id = 1L, state = PendingOperationState.Pending)), attention = SyncAttention.None, attentionCount = 0),
        )

        assertNull(projected.badge, "正常排队不亮角标（ADR-0072 决策 D 的 ④ 态）")
        assertEquals(emptySet(), projected.failedIds)
    }

    @Test
    fun snapshotsVersionAndProjectedVersionBuildTheSameNavigationItems() {
        listOf(null, SyncAttention.None, SyncAttention.Backlog, SyncAttention.Failed, SyncAttention.Blocked)
            .forEach { attention ->
                val snap = snapshot(
                    rows = listOf(queueRow(id = 3L, state = PendingOperationState.Failed, lastErrorKind = "http_500")),
                    attention = attention ?: SyncAttention.None,
                    attentionCount = if (attention == null || attention == SyncAttention.None) 0 else 2,
                )
                assertEquals(
                    appNavigationItems(activeTab = null, aggregationEnabled = true, syncSnapshot = snap),
                    appNavigationItemsWithSyncBadge(
                        activeTab = null,
                        aggregationEnabled = true,
                        syncBadge = syncNavigationBadge(snap),
                    ),
                    "投影入口与快照入口必须产出同一份导航项（$attention）：壳层换入口不得改变任何可见内容",
                )
            }
    }

    // ------------------------------------------------------------------------------------------
    // 消费协议：两种口径唯一的自变量
    // ------------------------------------------------------------------------------------------

    /** 壳层读取队列快照的两种协议。测试只在**同一个**断言函数里切换它。 */
    private enum class Consumption {
        /** 本轮之前 `AppShell` 的写法：直接 `collectAsState` 整份快照。 */
        RawFullSnapshot,

        /** 本轮之后的写法：生产投影 [rememberSyncQueueShellUiState]。 */
        ProjectedShellUiState,
    }

    private fun OwnerlessComposition.composeConsumer(
        consumption: Consumption,
        source: () -> Flow<SyncQueueSnapshot>?,
        onSnapshot: (SyncQueueSnapshot?) -> Unit,
        onShellState: (SyncQueueShellUiState?) -> Unit,
        onComposition: () -> Unit,
    ) = setContent {
        when (consumption) {
            Consumption.RawFullSnapshot -> {
                val raw = source()?.collectAsState(initial = null)?.value
                onComposition()
                onSnapshot(raw)
            }

            Consumption.ProjectedShellUiState -> {
                val state = rememberSyncQueueShellUiState(source())
                onComposition()
                onShellState(state.value)
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // 生命周期：Pending → InFlight → 行消失
    // ------------------------------------------------------------------------------------------

    /**
     * 「成功生命周期不重组壳层消费者」——**同一断言**在两种消费协议上跑：
     *
     * - 旧口径（整快照）：三次快照值互不相等 ⇒ 计数增加 ⇒ **断言失败**（这就是本轮的红轮负对照）。
     * - 新口径（投影）：三次都投影成 `badge = null / failedIds = {}` ⇒ 计数不变 ⇒ 通过。
     */
    private fun assertSuccessLifecycleDoesNotRecomposeShellConsumer(consumption: Consumption) {
        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(consumption, { source.observed }, {}, {}, { compositions++ })
            harness.frame(SettleFrames)

            assertTrue(source.push(pendingSnapshot(id = 21L)), "推入失败：源缓冲已满")
            harness.frame(SettleFrames)
            val baseline = compositions
            assertTrue(baseline > 0, "前提失效：消费者从未组合，计数无法判别")

            assertTrue(source.push(inFlightSnapshot(id = 21L)), "推入失败")
            harness.frame(SettleFrames)
            assertEquals(
                baseline,
                compositions,
                "Pending→InFlight：角标与失败集合都没变，壳层消费者不得重新执行（消费协议=$consumption）",
            )

            assertTrue(source.push(emptyQueueSnapshot()), "推入失败")
            harness.frame(SettleFrames)
            assertEquals(
                baseline,
                compositions,
                "行被删除（队列空）：角标与失败集合都没变，壳层消费者不得重新执行（消费协议=$consumption）",
            )
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun successLifecycleDoesNotRecomposeTheShellConsumer() =
        assertSuccessLifecycleDoesNotRecomposeShellConsumer(Consumption.ProjectedShellUiState)

    // ------------------------------------------------------------------------------------------
    // 「对壳层不可见」的原始变化
    // ------------------------------------------------------------------------------------------

    /** 同一失败档位下，只改标题 / attemptCount / 新增一行 Pending：原始快照变了、壳层可见投影没变。 */
    private fun shellBlindPair(): Pair<SyncQueueSnapshot, SyncQueueSnapshot> = snapshot(
        rows = listOf(queueRow(id = 7L, state = PendingOperationState.Failed, title = "旧标题", attemptCount = 1, lastErrorKind = "http_500")),
        attention = SyncAttention.Failed,
        attentionCount = 1,
    ) to snapshot(
        rows = listOf(
            queueRow(id = 7L, state = PendingOperationState.Failed, title = "新标题", attemptCount = 4, lastErrorKind = "http_500"),
            queueRow(id = 11L, state = PendingOperationState.Pending, title = "又一条"),
        ),
        attention = SyncAttention.Failed,
        attentionCount = 1,
    )

    @Test
    fun shellBlindRawFieldChangesDoNotRecomposeTheProjectedConsumer() {
        val (before, after) = shellBlindPair()
        assertEquals(
            projectSyncQueueShellUiState(before),
            projectSyncQueueShellUiState(after),
            "前提：这一对快照的壳层投影**必须**相等（否则本用例测的是别的东西）",
        )
        assertTrue(before != after, "前提：这一对快照作为原始值**必须**不等（否则原始变化本来就不传播）")

        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(Consumption.ProjectedShellUiState, { source.observed }, {}, {}, { compositions++ })
            assertTrue(source.push(before))
            harness.frame(SettleFrames)
            val baseline = compositions

            assertTrue(source.push(after))
            harness.frame(SettleFrames)

            assertEquals(baseline, compositions, "标题 / attemptCount / 新行都不进壳层投影，消费者不得重新执行")
        } finally {
            harness.dispose()
        }
    }

    /** 敏感性对照：同样的两个快照在**旧口径**下必须让消费者重新执行，否则上面的「不重组」就没有判别力。 */
    @Test
    fun rawFullSnapshotConsumerRecomposesOnShellBlindChanges() {
        val (before, after) = shellBlindPair()

        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(Consumption.RawFullSnapshot, { source.observed }, {}, {}, { compositions++ })
            assertTrue(source.push(before))
            harness.frame(SettleFrames)
            val baseline = compositions
            assertTrue(baseline > 0, "前提失效：整快照消费者从未组合")

            assertTrue(source.push(after))
            harness.frame(SettleFrames)

            assertTrue(
                compositions > baseline,
                "对照失败：整快照口径对原始变化不敏感，则本文件的「投影不传播」不构成证据",
            )
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 「壳层真在乎」的变化必须传播
    // ------------------------------------------------------------------------------------------

    @Test
    fun badgeChangeRecomposesTheProjectedConsumer() {
        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(Consumption.ProjectedShellUiState, { source.observed }, {}, {}, { compositions++ })
            assertTrue(source.push(emptyQueueSnapshot()))
            harness.frame(SettleFrames)
            val baseline = compositions

            assertTrue(source.push(failedSnapshot(ids = listOf(1L, 2L))))
            harness.frame(SettleFrames)
            assertEquals(baseline + 1, compositions, "None → Failed(2)：角标出现，壳层必须重新执行")

            assertTrue(source.push(failedSnapshot(ids = listOf(1L, 2L, 3L))))
            harness.frame(SettleFrames)
            assertEquals(baseline + 2, compositions, "Failed(2) → Failed(3)：同一档位但数字变了，仍必须传播")
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun failedIdsSwapWithUnchangedBadgeCountRecomposesTheProjectedConsumer() {
        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(Consumption.ProjectedShellUiState, { source.observed }, {}, {}, { compositions++ })
            assertTrue(source.push(failedSnapshot(ids = listOf(1L))))
            harness.frame(SettleFrames)
            val baseline = compositions

            // 同一档位、同一计数（Failure/1），但失败行 id 换了人：失败提示依赖 id 集合，必须传播。
            assertTrue(source.push(failedSnapshot(ids = listOf(2L))))
            harness.frame(SettleFrames)

            assertEquals(
                baseline + 1,
                compositions,
                "角标数字相同但失败 id 集合被替换：壳层（失败提示去重）必须看见",
            )
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun failedIdsClearedThenReappearingRecomposesTheProjectedConsumer() {
        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(Consumption.ProjectedShellUiState, { source.observed }, {}, {}, { compositions++ })
            assertTrue(source.push(failedSnapshot(ids = listOf(5L))))
            harness.frame(SettleFrames)
            val baseline = compositions

            assertTrue(source.push(emptyQueueSnapshot()))
            harness.frame(SettleFrames)
            assertEquals(baseline + 1, compositions, "失败行被清掉：角标熄灭 + 集合变空，必须传播")

            assertTrue(source.push(failedSnapshot(ids = listOf(5L))))
            harness.frame(SettleFrames)
            assertEquals(baseline + 2, compositions, "同一 id 再次失败：集合从空回来，必须传播（不得因历史 id 相同被去重掉）")
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun newlyFailedDiffOnProjectedFailedIdsAnnouncesOnlyNewRows() {
        val first = projectSyncQueueShellUiState(failedSnapshot(ids = listOf(1L, 2L)))
        assertEquals(
            setOf(1L, 2L),
            newlyFailed(announced = emptySet(), current = first.failedIds),
            "首批失败行都应提示一次",
        )

        // 原始快照确实变了（标题变了），但投影出的失败集合没变。
        val rearrangedSnapshot = failedSnapshot(ids = listOf(1L, 2L), titlePrefix = "再次重组")
        assertTrue(
            rearrangedSnapshot != failedSnapshot(ids = listOf(1L, 2L)),
            "前提：这一对快照作为原始值必须不等，否则「反复重组」没被真正构造出来",
        )
        val rearranged = projectSyncQueueShellUiState(rearrangedSnapshot)
        assertEquals(first.failedIds, rearranged.failedIds, "原始变化不进投影")
        assertEquals(
            emptySet(),
            newlyFailed(announced = first.failedIds, current = rearranged.failedIds),
            "同一集合下反复重组不得重复提示（零时间窗、按 id 集合去重）",
        )

        val grown = projectSyncQueueShellUiState(failedSnapshot(ids = listOf(1L, 2L, 3L)))
        assertEquals(
            setOf(3L),
            newlyFailed(announced = rearranged.failedIds, current = grown.failedIds),
            "差集只报新出现的 id",
        )

        val cleared = projectSyncQueueShellUiState(emptyQueueSnapshot())
        assertEquals(
            emptySet(),
            newlyFailed(announced = grown.failedIds, current = cleared.failedIds),
            "行被清掉、集合变小，也不得再提示（差集只朝「新增」一个方向）",
        )
    }

    // ------------------------------------------------------------------------------------------
    // 订阅生命周期与「未读到」态
    // ------------------------------------------------------------------------------------------

    @Test
    fun firstEmissionIsTheOnlyThingThatMovesTheShellStateOffNull() {
        val source = QueueSource()
        val harness = OwnerlessComposition()
        var latest: SyncQueueShellUiState? = null
        try {
            harness.composeConsumer(Consumption.ProjectedShellUiState, { source.observed }, {}, { latest = it }, {})
            harness.frame(SettleFrames)

            assertNull(latest, "observer 的 `replay = 1` 首次发射之前没有值 ⇒ 壳层态必须是「未读到」，不得伪造成空队列")
            assertEquals(1, source.subscribers, "有源时必须挂且只挂一条订阅")

            assertTrue(source.push(emptyQueueSnapshot()))
            harness.frame(SettleFrames)

            val settled = assertNotNull(latest, "首次发射后必须是「读到且为空」，与「未读到」区分开")
            assertNull(settled.badge, "空队列的 attention 是 None ⇒ 不亮角标")
            assertEquals(emptySet(), settled.failedIds)
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun everyEmittedSnapshotIsConsumedByTheRemainingSubscriber() {
        val source = QueueSource()
        val harness = OwnerlessComposition()
        var compositions = 0
        try {
            harness.composeConsumer(Consumption.ProjectedShellUiState, { source.observed }, {}, {}, { compositions++ })
            harness.frame(SettleFrames)
            val baseline = compositions

            val emissions = listOf(
                emptyQueueSnapshot(),
                pendingSnapshot(id = 31L),
                inFlightSnapshot(id = 31L),
                emptyQueueSnapshot(),
                failedSnapshot(ids = listOf(31L)),
            )
            emissions.forEach { snap ->
                assertTrue(source.push(snap), "推入失败：源未被消费或缓冲已满")
                harness.frame(SettleFrames)
            }

            assertEquals(emissions.size, source.consumed, "每一次发射都必须被仍在的订阅消费（「不传播」不得靠停止订阅达成）")
            assertEquals(1, source.subscribers, "订阅数必须保持 1（不得为减少更新而重订阅或退订）")
            assertEquals(
                baseline + 2,
                compositions,
                "这一串里只有首帧（null → 读到）与最后一次 Failed 改变了壳层可见投影，中间四次都不该动组合",
            )
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun nullSourceAttachesNoSubscriberAndSwitchingRebindsCleanly() {
        val sourceA = QueueSource()
        val sourceB = QueueSource()
        val sourceState = mutableStateOf<Flow<SyncQueueSnapshot>?>(null)
        val harness = OwnerlessComposition()
        var latest: SyncQueueShellUiState? = null
        try {
            harness.setContent {
                val from = sourceState.value
                val state = rememberSyncQueueShellUiState(from)
                latest = state.value
            }
            harness.frame(SettleFrames)

            assertNull(latest, "无源 ⇒ 壳层态为「未读到」")
            assertEquals(0, sourceA.subscribers, "无源时不得建立任何订阅")

            harness.setState(sourceState, sourceA.observed)
            harness.frame(SettleFrames)
            assertEquals(1, sourceA.subscribers, "换到源 A 后应建立唯一订阅")

            assertTrue(sourceA.push(failedSnapshot(ids = listOf(4L))))
            harness.frame(SettleFrames)
            assertEquals(setOf(4L), latest?.failedIds, "源 A 的快照必须到达壳层")

            harness.setState(sourceState, sourceB.observed)
            harness.frame(SettleFrames)
            assertEquals(0, sourceA.subscribers, "换源必须取消旧源订阅（不得留下第二条管线）")
            assertEquals(1, sourceB.subscribers, "新源获得唯一订阅")

            assertTrue(sourceA.push(failedSnapshot(ids = listOf(8L))))
            harness.frame(SettleFrames)
            assertEquals(setOf(4L), latest?.failedIds, "已取消的旧源不得再影响壳层态")

            assertTrue(sourceB.push(failedSnapshot(ids = listOf(8L))))
            harness.frame(SettleFrames)
            assertEquals(setOf(8L), latest?.failedIds, "新源的快照必须到达壳层")

            harness.setState(sourceState, null)
            harness.frame(SettleFrames)
            assertNull(latest, "换回无源 ⇒ 回到「未读到」")
            assertEquals(0, sourceB.subscribers, "换回无源必须取消新源订阅")
        } finally {
            harness.dispose()
        }
    }

    private companion object {
        /** 帧步长 16 ms；[SettleFrames] 帧足够让 emitter / recomposer / applier 全部落定。 */
        const val FrameStepNanos = 16_000_000L
        const val SettleFrames = 8
    }
}

// ----------------------------------------------------------------------------------------------
// 夹具
// ----------------------------------------------------------------------------------------------

/** 队列发射源：`replay = 1` 与本仓 `SyncQueueObserver.shareIn(Eagerly, replay = 1)` 同形。 */
private class QueueSource {
    private val upstream = MutableSharedFlow<SyncQueueSnapshot>(replay = 1)

    var consumed = 0
        private set

    val observed: Flow<SyncQueueSnapshot> = upstream.onEach { consumed++ }

    fun push(snapshot: SyncQueueSnapshot): Boolean = upstream.tryEmit(snapshot)

    val subscribers: Int get() = upstream.subscriptionCount.value
}

/** 只维护一棵「运行时插入了什么」的空账；本文件不组合 UI 节点，故所有回调都是空实现。 */
private object NoOpApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit

    override fun insertBottomUp(index: Int, instance: Unit) = Unit

    override fun remove(index: Int, count: Int) = Unit

    override fun move(from: Int, to: Int, count: Int) = Unit

    override fun onClear() = Unit
}

/**
 * 无 Owner 的纯 Compose Runtime 组合装置：`Recomposer` + `BroadcastFrameClock` + 空操作 Applier。
 *
 * 全部跑在 `Dispatchers.Unconfined`：`sendFrame` 就地恢复 recomposer 的帧等待，故测试线程即可逐帧推进
 * 重组与 effect；被测流也就在推入的那一瞬间被消费。
 */
private class OwnerlessComposition {
    private val clock = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob() + clock)
    private val recomposer = Recomposer(scope.coroutineContext)
    private val composition: Composition
    private val pump: Job
    private var frameNanos = 0L

    init {
        composition = Composition(NoOpApplier, recomposer)
        pump = scope.launch { recomposer.runRecomposeAndApplyChanges() }
    }

    fun setContent(content: @Composable () -> Unit) {
        composition.setContent(content)
        Snapshot.sendApplyNotifications()
    }

    fun <T> setState(state: MutableState<T>, value: T) {
        state.value = value
        Snapshot.sendApplyNotifications()
    }

    fun frame(count: Int = 1) {
        repeat(count) {
            frameNanos += FrameStepNanos
            clock.sendFrame(frameNanos)
            Snapshot.sendApplyNotifications()
        }
    }

    fun dispose() {
        composition.dispose()
        recomposer.cancel()
        pump.cancel()
        scope.cancel()
    }

    private companion object {
        const val FrameStepNanos = 16_000_000L
    }
}

private fun queueRow(
    id: Long,
    state: PendingOperationState,
    title: String = "条目 $id",
    attemptCount: Long = 0,
    lastErrorKind: String? = null,
): SyncQueueRow = SyncQueueRow(
    id = id,
    serverId = "srv",
    userId = "user",
    entityId = "ent-$id",
    kind = PendingOperationKind.SetProgress,
    state = state,
    attemptCount = attemptCount,
    nextAttemptAtEpochMs = null,
    lastErrorKind = lastErrorKind,
    createdAtEpochMs = 1_700_000_000_000L + id,
    title = title,
    type = "Episode",
    seriesTitle = "剧集",
    seasonNumber = 1,
    episodeNumber = id,
)

private fun snapshot(
    rows: List<SyncQueueRow>,
    attention: SyncAttention,
    attentionCount: Int,
): SyncQueueSnapshot = SyncQueueSnapshot(
    rows = rows,
    pendingCount = rows.count { it.state == PendingOperationState.Pending },
    inFlightCount = rows.count { it.state == PendingOperationState.InFlight },
    failedCount = rows.count { it.state == PendingOperationState.Failed },
    blockedServerIds = emptySet(),
    isOnline = true,
    attention = attention,
    attentionCount = attentionCount,
)

private fun emptyQueueSnapshot(): SyncQueueSnapshot =
    snapshot(rows = emptyList(), attention = SyncAttention.None, attentionCount = 0)

private fun pendingSnapshot(id: Long): SyncQueueSnapshot =
    snapshot(rows = listOf(queueRow(id = id, state = PendingOperationState.Pending)), attention = SyncAttention.None, attentionCount = 0)

private fun inFlightSnapshot(id: Long): SyncQueueSnapshot =
    snapshot(rows = listOf(queueRow(id = id, state = PendingOperationState.InFlight)), attention = SyncAttention.None, attentionCount = 0)

private fun failedSnapshot(ids: List<Long>, titlePrefix: String = "条目"): SyncQueueSnapshot = snapshot(
    rows = ids.map { id -> queueRow(id = id, state = PendingOperationState.Failed, title = "$titlePrefix $id", lastErrorKind = "http_500") },
    attention = SyncAttention.Failed,
    attentionCount = ids.size,
)
