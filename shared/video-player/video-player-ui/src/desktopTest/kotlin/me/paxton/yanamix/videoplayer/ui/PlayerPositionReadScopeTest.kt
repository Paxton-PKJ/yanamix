package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * [PlayerPositionReadScope] 的**纯 Compose Runtime** 验证（**无 Owner**、无 UI 场景 / 无 Canvas / 无 Skia /
 * 无原生窗口 / 不用 `runComposeUiTest`）。
 *
 * 要判别的性质：位置读取放在**哪一层组合作用域**。改动前 `VideoPlayerUi` 在组合期直接读 `position`，读点挂在
 * 播放器那一层；改动后父作用域只转发一个稳定 provider，读取落在 [PlayerPositionReadScope] 自己的作用域里。
 * 本夹具只判读点归属：位置**值改变**会使该读点所属 scope 失效，Surface 内容读作用域随之重跑。
 *
 * 装置：`Recomposer` + `BroadcastFrameClock`（`compose-runtime` 公共 API）+ **空操作 Applier**。本文件组合的
 * 只有状态读取与计数器，**不建立任何 UI 节点**，因此 Applier 无事可做、也不 measure/draw。帧由测试显式
 * `sendFrame` 推进；每推一次帧都 `Snapshot.sendApplyNotifications()`。
 *
 * 夹具与生产的对应关系（见 `PlayerUiPlaceholder.kt` / `DesktopPlayerSurfaceContent.kt`）：
 * - [PlayerScreen] ↔ `VideoPlayerUi`（持有 `MutableState<PlayerPosition>` 与稳定 provider）；
 * - [LegacySurfaceContent] ↔ 旧 `PlatformPlayerSurfaceContent(position = position, …)`（父读值再传）；
 * - [ScopedSurfaceContent] ↔ 现 `PlatformPlayerSurfaceContent(positionProvider = positionProvider, …)`；
 * - [VideoLayer] / [DanmakuLayer] ↔ ComposeCanvas 路径里与读取点**平级**的视频画布与弹幕层调用点；
 * - [OverlayLayer] ↔ `PlayerOverlayContent` 内可见控件条的 [PlayerPositionReadScope]（位置真正的消费者；真实组件的
 *   函数体执行计数见 `PlayerOverlayPositionReadTest`）。
 *
 * 口径边界：这里只测**这一层**的组合作用域归属与值传递，不测真实 `DanmakuHost` 是否重绘、不测帧率、
 * 不测 GPU/present、不测顿挫是否缓解。位置事件的真实到达频率由后端决定，本文件不作断言。
 */
class PlayerPositionReadScopeTest {

    // ------------------------------------------------------------------------------------------
    // 主断言：位置事件不得重跑父作用域（同一断言在两种口径上跑）
    // ------------------------------------------------------------------------------------------

    /**
     * 「位置变化只重跑读取点，不重跑父作用域」——同一夹具、同一断言口径：
     *
     * - [Placement.ParentReadsProvider]（改动前）：父计数增加 ⇒ **断言失败**（这就是红轮负对照）。
     * - [Placement.ScopedProvider]（本轮）：父计数不变、读取点重跑并拿到最新值 ⇒ 通过。
     */
    private fun assertPositionChangeDoesNotRecomposeParent(placement: Placement) {
        val harness = OwnerlessComposition()
        val probe = Probe(placement)
        try {
            harness.setContent { PlayerScreen(probe) }
            harness.frame(SettleFrames)
            val parentBaseline = probe.parentCompositions
            assertTrue(parentBaseline > 0, "前提失效：父作用域从未组合，计数无法判别")
            assertTrue(probe.overlayCompositions > 0, "前提失效：读取点从未组合")

            val first = PlayerPosition(1.seconds, 600.seconds)
            harness.setState(probe.positionState, first)
            harness.frame(SettleFrames)

            assertEquals(
                parentBaseline,
                probe.parentCompositions,
                "位置变化不得让父作用域重新执行（读取口径=$placement）",
            )
            assertTrue(
                probe.overlayCompositions > 1,
                "正对照失败：读取点没有重跑，则「父不重跑」可能只是位置根本没传到（读取口径=$placement）",
            )
            assertEquals(first, probe.overlaySeen, "读取点必须拿到最新位置（读取口径=$placement）")

            val second = PlayerPosition(2.seconds, 600.seconds)
            harness.setState(probe.positionState, second)
            harness.frame(SettleFrames)

            assertEquals(
                parentBaseline,
                probe.parentCompositions,
                "第二次位置变化同样不得让父作用域重新执行（读取口径=$placement）",
            )
            assertEquals(second, probe.overlaySeen, "读取点必须持续拿到最新位置（读取口径=$placement）")
            assertEquals(
                second,
                probe.positionState.value,
                "前提：状态确实被写成了新值——「不重跑」不得靠冻结位置达成",
            )
        } finally {
            harness.dispose()
        }
    }

    @Test
    fun positionChangeDoesNotRecomposeTheParentScope() =
        assertPositionChangeDoesNotRecomposeParent(ProductionPlacement)

    /**
     * 敏感性负对照：**同一断言函数**在改动前的口径上必须失败。若它在旧口径上也通过，本文件的
     * 「父不重跑」就没有判别力（可能只是什么都没测到），故这条永久保留。
     */
    @Test
    fun negativeControlParentReadsProviderRecomposesOnPositionChange() {
        val harness = OwnerlessComposition()
        val probe = Probe(Placement.ParentReadsProvider)
        try {
            harness.setContent { PlayerScreen(probe) }
            harness.frame(SettleFrames)
            val parentBaseline = probe.parentCompositions
            val videoBaseline = probe.videoLayerInvocations
            val danmakuBaseline = probe.danmakuLayerInvocations
            val overlayBaseline = probe.overlayCompositions

            harness.setState(probe.positionState, PlayerPosition(1.seconds, 600.seconds))
            harness.frame(SettleFrames)

            println(
                "LAYER-COUNTERS placement=ParentReadsProvider " +
                    "parent=$parentBaseline→${probe.parentCompositions} " +
                    "video=$videoBaseline→${probe.videoLayerInvocations} " +
                    "danmaku=$danmakuBaseline→${probe.danmakuLayerInvocations} " +
                    "overlay=$overlayBaseline→${probe.overlayCompositions}",
            )
            assertTrue(
                probe.parentCompositions > parentBaseline,
                "负对照失败：旧口径下父作用域本应随位置重跑（parent=$parentBaseline→${probe.parentCompositions}）",
            )
            assertEquals(PlayerPosition(1.seconds, 600.seconds), probe.overlaySeen, "旧口径下位置同样必须到达读取点")
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 与读取点平级的层
    // ------------------------------------------------------------------------------------------

    /**
     * 与读取点**平级**的视频画布 / 弹幕层调用点（生产 ComposeCanvas 路径里它们是 `PlayerPositionReadScope`
     * 的兄弟节点）不得因位置事件被重新进入。计数同时打印到测试输出，作为本夹具的实测记录。
     *
     * **实测口径（不得越过）**：本用例**不具判别力**——`negativeControlParentReadsProviderRecomposesOnPositionChange`
     * 打印的旧口径计数同样是 `video=1→1 danmaku=1→1`，即在本 Compose 版本下这些**本夹具的**平级叶子组合体即便父作用域
     * 重跑也被编译器跳过（参数未变）。因此本用例只记录「本夹具平级叶子可跳过」这一事实，**不能**推广到真实
     * `DanmakuHost` / 生产 `VideoLayer`，也**不能**据此说「改动前弹幕层每帧都在重跑」。真正有判别力的计数器是**父作用域**那一个。
     */
    @Test
    fun siblingLayersAreNotReenteredByPositionEvents() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        try {
            harness.setContent { PlayerScreen(probe) }
            harness.setState(probe.positionState, PlayerPosition(1.seconds, 600.seconds))
            harness.frame(SettleFrames)
            val videoBaseline = probe.videoLayerInvocations
            val danmakuBaseline = probe.danmakuLayerInvocations
            val overlayBaseline = probe.overlayCompositions
            assertTrue(videoBaseline > 0, "前提失效：视频层从未组合")
            assertTrue(danmakuBaseline > 0, "前提失效：弹幕层从未组合")

            harness.setState(probe.positionState, PlayerPosition(2.seconds, 600.seconds))
            harness.frame(SettleFrames)

            println(
                "LAYER-COUNTERS placement=$ProductionPlacement " +
                    "video=$videoBaseline→${probe.videoLayerInvocations} " +
                    "danmaku=$danmakuBaseline→${probe.danmakuLayerInvocations} " +
                    "overlay=$overlayBaseline→${probe.overlayCompositions}",
            )
            assertEquals(videoBaseline, probe.videoLayerInvocations, "平级视频层不得因位置事件被重新进入")
            assertEquals(danmakuBaseline, probe.danmakuLayerInvocations, "平级弹幕层不得因位置事件被重新进入")
            assertTrue(probe.overlayCompositions > overlayBaseline, "读取点必须重跑（否则「平级层没重跑」可能只是位置没传到）")
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 相等位置：不得额外 invalidate
    // ------------------------------------------------------------------------------------------

    @Test
    fun equalPositionDoesNotInvalidateTheReader() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        try {
            val value = PlayerPosition(3.seconds, 600.seconds)
            harness.setContent { PlayerScreen(probe) }
            harness.setState(probe.positionState, value)
            harness.frame(SettleFrames)
            val parentBaseline = probe.parentCompositions
            val overlayBaseline = probe.overlayCompositions

            // PlayerPosition 是 data class；`mutableStateOf` 默认结构相等策略 ⇒ 相等赋值不应发出通知。
            harness.setState(probe.positionState, value.copy())
            harness.frame(SettleFrames)

            assertEquals(parentBaseline, probe.parentCompositions, "相等位置不得让父作用域重跑")
            assertEquals(
                overlayBaseline,
                probe.overlayCompositions,
                "相等位置不得让读取点重跑（否则等于把相等事件也当成一次重组）",
            )

            // 同一用例内的敏感性对照：真变了就必须传播，否则上面的「不重跑」没有判别力。
            harness.setState(probe.positionState, PlayerPosition(4.seconds, 600.seconds))
            harness.frame(SettleFrames)
            assertTrue(probe.overlayCompositions > overlayBaseline, "位置真变化时读取点必须重跑")
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // duration 与「Loading / 切集」式复位的**值传递**
    // ------------------------------------------------------------------------------------------

    @Test
    fun durationFromUnknownToKnownReachesTheReader() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        try {
            harness.setContent { PlayerScreen(probe) }
            harness.setState(probe.positionState, PlayerPosition(5.seconds, null))
            harness.frame(SettleFrames)
            assertEquals(null, probe.overlaySeen?.duration, "未知时长必须原样到达（不得伪造成零）")

            harness.setState(probe.positionState, PlayerPosition(5.seconds, 900.seconds))
            harness.frame(SettleFrames)
            assertEquals(900.seconds, probe.overlaySeen?.duration, "时长从未知到已知必须到达读取点")
        } finally {
            harness.dispose()
        }
    }

    /**
     * 「新一次装载把位置置零、随后给出新时长」只验证**值传递**：本夹具不构造任何真实
     * `PlayerEvent` / 原生装载生命周期，不得据此声称换集或 buffering 行为已验。
     */
    @Test
    fun resetToZeroWithANewDurationPropagatesAsAValue() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        try {
            harness.setContent { PlayerScreen(probe) }
            harness.setState(probe.positionState, PlayerPosition(120.seconds, 600.seconds))
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(120.seconds, 600.seconds), probe.overlaySeen)

            // 装载窗口：置零 + 新时长（旧时长先消失，随后被新集时长取代）。
            harness.setState(probe.positionState, PlayerPosition(Duration.ZERO, null))
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(Duration.ZERO, null), probe.overlaySeen)

            harness.setState(probe.positionState, PlayerPosition(Duration.ZERO, 1500.seconds))
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(Duration.ZERO, 1500.seconds), probe.overlaySeen)
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 控件隐藏 / 恢复
    // ------------------------------------------------------------------------------------------

    /**
     * 控件不组合期间位置**继续被写入**（本夹具直接写状态；生产由事件采集协程写），恢复组合时读取点拿到的是
     * 最新位置，而不是隐藏前的旧值，也不是零。
     */
    @Test
    fun hiddenControlsKeepTheStateLiveAndRestoreWithTheLatestPosition() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        try {
            harness.setContent { PlayerScreen(probe) }
            harness.setState(probe.positionState, PlayerPosition(10.seconds, 600.seconds))
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(10.seconds, 600.seconds), probe.overlaySeen)

            harness.setState(probe.showControls, false)
            harness.frame(SettleFrames)
            val hiddenBaseline = probe.overlayCompositions

            harness.setState(probe.positionState, PlayerPosition(40.seconds, 600.seconds))
            harness.frame(SettleFrames)
            assertEquals(hiddenBaseline, probe.overlayCompositions, "控件未组合时读取点不得重跑")
            assertEquals(
                PlayerPosition(40.seconds, 600.seconds),
                probe.positionState.value,
                "前提：控件隐藏不得让位置停止写入",
            )

            harness.setState(probe.showControls, true)
            harness.frame(SettleFrames)
            assertEquals(
                PlayerPosition(40.seconds, 600.seconds),
                probe.overlaySeen,
                "恢复组合时必须拿到隐藏期间的最新位置，而不是旧值或零",
            )
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 换 state 源
    // ------------------------------------------------------------------------------------------

    /** 换掉 provider 指向的 state 源后，旧源必须不再影响读取点（旧订阅不得残留）。 */
    @Test
    fun swappingTheStateSourceDetachesTheOldSource() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        val sourceA = mutableStateOf(PlayerPosition(1.seconds, 600.seconds))
        val sourceB = mutableStateOf(PlayerPosition(5.seconds, 900.seconds))
        try {
            probe.providerSource.value = { sourceA.value }
            harness.setContent { PlayerScreen(probe) }
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(1.seconds, 600.seconds), probe.overlaySeen, "初始源 A 的值必须到达")

            harness.setState(probe.providerSource, { sourceB.value })
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(5.seconds, 900.seconds), probe.overlaySeen, "换源后必须读新源")

            harness.setState(sourceA, PlayerPosition(2.seconds, 600.seconds))
            harness.frame(SettleFrames)
            assertEquals(
                PlayerPosition(5.seconds, 900.seconds),
                probe.overlaySeen,
                "已脱离的旧源不得再影响读取点",
            )

            harness.setState(sourceB, PlayerPosition(3.seconds, 900.seconds))
            harness.frame(SettleFrames)
            assertEquals(PlayerPosition(3.seconds, 900.seconds), probe.overlaySeen, "新源必须继续生效")
        } finally {
            harness.dispose()
        }
    }

    // ------------------------------------------------------------------------------------------
    // 释放
    // ------------------------------------------------------------------------------------------

    /** 组合释放后，位置写入不得再驱动任何作用域，也不得抛异常（纯 Runtime 资源随 dispose 取消）。 */
    @Test
    fun disposedCompositionStopsObservingPositionChanges() {
        val harness = OwnerlessComposition()
        val probe = Probe(ProductionPlacement)
        harness.setContent { PlayerScreen(probe) }
        harness.setState(probe.positionState, PlayerPosition(1.seconds, 600.seconds))
        harness.frame(SettleFrames)
        val overlayBaseline = probe.overlayCompositions
        val parentBaseline = probe.parentCompositions

        harness.dispose()

        harness.setState(probe.positionState, PlayerPosition(9.seconds, 600.seconds))
        harness.frame(SettleFrames)

        assertEquals(overlayBaseline, probe.overlayCompositions, "释放后读取点不得再重跑")
        assertEquals(parentBaseline, probe.parentCompositions, "释放后父作用域不得再重跑")
    }

    private companion object {
        /**
         * 红绿轮的**唯一**自变量：把它换成 [Placement.ParentReadsProvider] 即复现改动前的读取口径
         * （[positionChangeDoesNotRecomposeTheParentScope] 随之失败），换回 [Placement.ScopedProvider] 即绿。
         * 断言、夹具、帧推进方式都不随它变化。
         */
        val ProductionPlacement = Placement.ScopedProvider

        /** 帧步长 16 ms；[SettleFrames] 帧足够让 recomposer / applier 全部落定。 */
        const val SettleFrames = 8
    }
}

// ----------------------------------------------------------------------------------------------
// 夹具
// ----------------------------------------------------------------------------------------------

/** 位置读取的两种口径——本文件唯一的自变量。 */
private enum class Placement {
    /** 改动前：父作用域直接读位置，再把值当参数交给平台内容（等价于 `position = position`）。 */
    ParentReadsProvider,

    /** 本轮：父作用域只转发 provider，读取发生在 [PlayerPositionReadScope] 的独立作用域里。 */
    ScopedProvider,
}

/** 记录「哪一层组合体被重新执行」的简化计数夹具：全部字段都是可变 `var`，不能推广到完整生产 UI 树的可跳过性。 */
private class Probe(val placement: Placement) {
    val positionState = mutableStateOf(PlayerPosition(Duration.ZERO, null))

    /** provider 源：替换它即「换 state 源」。 */
    val providerSource = mutableStateOf<() -> PlayerPosition>({ positionState.value })

    /** 控件显示/隐藏 fixture 标志。 */
    val showControls = mutableStateOf(true)

    var parentCompositions = 0
    var videoLayerInvocations = 0
    var danmakuLayerInvocations = 0
    var overlayCompositions = 0
    var overlaySeen: PlayerPosition? = null
}

@Composable
private fun PlayerScreen(probe: Probe) {
    // 生产里父作用域持有的是稳定 provider 引用（`remember { { position } }`）；本夹具把它放在 state 里，
    // 只为「换源」用例能在组合期更新它。
    val provider = probe.providerSource.value
    when (probe.placement) {
        Placement.ParentReadsProvider -> {
            val current = provider()
            probe.parentCompositions++
            LegacySurfaceContent(probe, current)
        }

        Placement.ScopedProvider -> {
            probe.parentCompositions++
            ScopedSurfaceContent(probe, provider)
        }
    }
}

/** 改动前的平台内容：形参是位置**值**。 */
@Composable
private fun LegacySurfaceContent(probe: Probe, position: PlayerPosition) {
    VideoLayer(probe)
    DanmakuLayer(probe)
    if (probe.showControls.value) {
        OverlayLayer(probe, position)
    }
}

/** 本轮的平台内容：形参是位置 **provider**，读取包在独立作用域里。 */
@Composable
private fun ScopedSurfaceContent(probe: Probe, positionProvider: () -> PlayerPosition) {
    VideoLayer(probe)
    DanmakuLayer(probe)
    if (probe.showControls.value) {
        PlayerPositionReadScope(positionProvider) { currentPosition ->
            OverlayLayer(probe, currentPosition)
        }
    }
}

/** 与读取点平级的视频画布调用点（不读位置）。 */
@Composable
private fun VideoLayer(probe: Probe) {
    probe.videoLayerInvocations++
}

/** 与读取点平级的弹幕层调用点（不读位置）。 */
@Composable
private fun DanmakuLayer(probe: Probe) {
    probe.danmakuLayerInvocations++
}

/** 位置真正的消费者（对应 `PlayerOverlayContent`）。 */
@Composable
private fun OverlayLayer(probe: Probe, position: PlayerPosition) {
    probe.overlayCompositions++
    probe.overlaySeen = position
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
 * 全部跑在 `Dispatchers.Unconfined`：`sendFrame` 就地恢复 recomposer 的帧等待，故测试线程即可逐帧推进重组。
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

    fun frame(count: Int) {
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
