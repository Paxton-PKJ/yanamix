package me.paxton.yanamix.appshell.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalWindowInfo
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.experiment.BlurExperiment
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry

/**
 * # 临时性能实验探针（缺陷 ④ 单变量 A/B/C 专用），**用完必须删除**
 *
 * 记录**每一次页面过渡期间的真实帧间隔**并在过渡结束时打一条日志（走应用内日志查看器，
 * 不依赖 stdout——真机跑打包版时 stdout 通常拿不到）。
 *
 * ## 为什么必须有它
 *
 * 缺陷 ④ 的前提是「过渡期成本随像素面积增长」，而这只能在**真机真 GPU**上量。
 * `runComposeUiTest` 是 headless 软件光栅化，会显著夸大 blur 成本，其绝对值不可用于判定
 * （见 `docs/fix-reports/stage-8-transition-frame-work.md`）。没有真机帧数据，A/B/C 只能靠肉眼，
 * 而肉眼分不出 48dp 与 24dp。
 *
 * ## 口径
 *
 * - 采样源是 [withFrameNanos]：拿到的是**实际送达的帧时间戳**，相邻差值即真实帧间隔，
 *   掉帧会直接表现为某个间隔是刷新周期的整数倍。这与「合成/绘制耗时」不同，正是「掉帧」本身。
 * - 采样窗口严格等于 [PageTransitionRegistry.running] 为真的区间——即 transition
 *   `[fraction > 0, settled]`，正是缺陷 B/④ 关心的区间，**不含**点击到动画启动那一次长帧（那属 C）。
 * - 汇总放在 `finally`：过渡结束时 `LaunchedEffect` 的协程被取消，`finally` 里的非挂起工作仍会执行，
 *   故不需要第二个 effect、也没有取消竞态。
 * - 只在实验开启（[BlurExperiment.active]）时采样：未设系统属性时本探针**完全不启动协程**，
 *   生产路径零影响。
 * - 同时打印本次运行的 blur 档位与已登记的离屏 layer 像素尺寸，使每条日志自带单变量标注。
 *
 * ## 用法
 *
 * ```
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=48"   # 档位 A
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=24"   # 档位 B
 * .\gradlew.bat :app:desktop:run "-Pyanamix.experiment.blurDp=0"    # 档位 C
 * ```
 *
 * 每档：大窗口下媒体库 → 详情 → 返回，各重复若干次，读应用内日志查看器里 tag
 * `TransitionFrameProbe` 的条目。
 */
@Composable
internal fun PageTransitionFrameProbe(
    pageTransitions: PageTransitionRegistry,
    appLogger: AppLogger?,
    routeLabel: String,
) {
    if (!BlurExperiment.active) return
    val running = pageTransitions.running
    val label = rememberUpdatedState(routeLabel)
    // 「上一个稳定路由」：只在没有过渡在跑时更新，故过渡期间它恒为**来源页**。
    //
    // 为什么必须有：`currentRoute` 在 backStack 变更那一刻就已指向目标页，早于动画启动。
    // 只记目标页的话，「从详情返回媒体库」与「从分区浏览返回媒体库」会被并进同一个 `Library` 桶，
    // 无法归因（首轮 A 档实测就吃了这个亏）。
    val previousRoute = remember { mutableStateOf(routeLabel) }
    if (!running) previousRoute.value = routeLabel
    // 窗口像素尺寸：判定「成本是否随面积增长」的自变量，必须逐样本记录而不是靠离屏 layer 尺寸反推
    // （后者只在毛玻璃真正组合出来时才有值）。
    val windowSize = LocalWindowInfo.current.containerSize
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val from = previousRoute.value
        val intervals = mutableListOf<Long>()
        try {
            var previous = withFrameNanos { it }
            // 过渡结束时 running 转假，本协程随 key 变化被取消。故循环体不自设帧数上限或超时——
            // 终止条件是真实动画状态，不是猜测的阈值。
            while (true) {
                val now = withFrameNanos { it }
                intervals += now - previous
                previous = now
            }
        } finally {
            report(
                intervals = intervals,
                appLogger = appLogger,
                fromRoute = from,
                toRoute = label.value,
                windowWidth = windowSize.width,
                windowHeight = windowSize.height,
            )
        }
    }
}

private fun report(
    intervals: List<Long>,
    appLogger: AppLogger?,
    fromRoute: String,
    toRoute: String,
    windowWidth: Int,
    windowHeight: Int,
) {
    if (intervals.size < MinSamplesToReport) return
    val sorted = intervals.sorted()
    val message = buildString {
        append("blur=").append(BlurExperiment.overrideDp?.let { "${it}dp" } ?: "生产默认")
        append(" 路由=").append(fromRoute).append("->").append(toRoute)
        append(" 窗口=").append(windowWidth).append("x").append(windowHeight)
        append(" 帧数=").append(intervals.size)
        append(" 间隔ms p50=").append(sorted.percentileMs(50))
        append(" p95=").append(sorted.percentileMs(95))
        append(" p99=").append(sorted.percentileMs(99))
        append(" worst=").append(sorted.last().ms())
        append(" 逐帧=").append(intervals.map { it.ms() })
        append(" 离屏layer=").append(BlurExperiment.layerSizeSummary())
    }
    appLogger?.log(
        level = LogLevel.Info,
        tag = "TransitionFrameProbe",
        message = message,
        context = LogContext(operation = "pageTransitionFrames"),
    )
    // 同时打到 stdout：本项目的 LogStorage 是 InMemoryLogStorage（无落盘），应用内日志查看器
    // 只能人工翻看、无法把数字取出来对比。经 `gradlew :app:desktop:run` 跑实验时 stdout 就在终端里，
    // 数据可直接复制。属临时探针的一部分，与探针一起删除。
    println("[TransitionFrameProbe] $message")
}

/** 少于该帧数不上报：过渡刚起步就被打断的样本没有统计意义。 */
private const val MinSamplesToReport = 4

private fun List<Long>.percentileMs(p: Int): Double = this[((size - 1) * p) / 100].ms()

private fun Long.ms(): Double = (this / 10_000).toDouble() / 100.0
