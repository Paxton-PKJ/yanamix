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
import me.paxton.yanamix.ui.foundation.experiment.CardRenderExperiment
import me.paxton.yanamix.ui.foundation.experiment.ContentExperiment
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry

internal val PageTransitionFrameProbeEnabled: Boolean
    get() = BlurExperiment.active || ContentExperiment.enabled || CardRenderExperiment.enabled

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
 * - **两个指标分开量，不再互相解释**：
 *   - 缺陷 B（动画期持续掉帧）：采样窗口严格等于 [PageTransitionRegistry.running] 为真的区间，
 *     即 transition `[fraction > 0, settled]`。
 *   - 缺陷 C（启动前单次 latency）：另起一个不依赖 registry 的量，见下方
 *     `preAnimationFrameNanos` 处的说明——量的是「承担了目标页冷组合的那一帧」的时长。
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
    /**
     * 外观设置里三个影响过渡成本的开关，逐条记进样本。
     *
     * 为什么必需：这三个开关任一被切换后，同一台机器同一条路径的数据会落在完全不同的量级上，
     * 而日志里此前只有 blur 档位。2026-08-24 那轮真机数据正因此**无法归因**——两批样本之间
     * 边界清楚（中途去了外观设置页），但没有任何字段能说明哪一批开着取色。
     * 与 `hero图源` 分支注记同一个理由：**只在特定数据/配置下才成立的结论，必须让样本自带标注**。
     */
    frostedPageBackgroundEnabled: Boolean,
    libraryCoverColorEnabled: Boolean,
    detailCoverColorEnabled: Boolean,
    /**
     * 媒体图片尺寸档位（`MediaImageQuality`，2× / 1.5× / 1× 显示框，ADR-0030 v1.11）。
     *
     * 为什么也必须记：它直接决定每张图的纹理面积，而纹理面积是 C2 的成因之一。
     * 2026-08-24 的档位对照轮里因为没记它，只能从「中途去了媒体库设置页」的路由痕迹推断分界，
     * 却无法知道用户切到了哪一档——而结论强度恰好取决于是 2×→1× 还是 2×→1.5×。
     * **这是同一类疏漏的第三次**（前两次是三个外观开关、hero 图源分支），故一并补上。
     */
    mediaImageQualityLabel: String,
    libraryBrowseContext: LibraryBrowseProbeContext?,
) {
    // 任一实验开启即采样。必须列全所有实验开关：某一档只传它自己的属性时，若这里漏了它，
    // 那一轮探针根本不启动（`solidContent` 曾因此需要额外传一个假 blur 覆盖）。
    if (!PageTransitionFrameProbeEnabled) return
    BlurExperiment.reportNote("毛玻璃", if (frostedPageBackgroundEnabled) "开" else "关")
    BlurExperiment.reportNote("媒体库取色", if (libraryCoverColorEnabled) "开" else "关")
    BlurExperiment.reportNote("详情取色", if (detailCoverColorEnabled) "开" else "关")
    BlurExperiment.reportNote("图片档位", mediaImageQualityLabel)
    val running = pageTransitions.running
    val label = rememberUpdatedState(routeLabel)
    val latestLibraryBrowseContext = rememberUpdatedState(libraryBrowseContext)
    // 「上一个稳定路由」：只在没有过渡在跑时更新，故过渡期间它恒为**来源页**。
    //
    // 为什么必须有：`currentRoute` 在 backStack 变更那一刻就已指向目标页，早于动画启动。
    // 只记目标页的话，「从详情返回媒体库」与「从分区浏览返回媒体库」会被并进同一个 `Library` 桶，
    // 无法归因（首轮 A 档实测就吃了这个亏）。
    // 不能写成「running 为假时记下当前路由」：`PageTransitionRegistry` 经 `DisposableEffect` 登记，
    // 比组合**晚一帧**，所以路由已经变成目标页的那一帧 running 仍是假，来源页会被当场覆盖掉
    // （首轮实测因此打出 `Details->Details` 这种目标页重复两次的标签）。
    // 改为在 `LaunchedEffect(routeLabel)` 里换位：该 effect 只在路由真的变了时才跑，此刻数组里存的还是旧值。
    // 用普通数组而非快照状态：它只服务日志，不该参与重组。
    val routePair = remember { arrayOf(routeLabel, routeLabel) }
    // 窗口像素尺寸：判定「成本是否随面积增长」的自变量，必须逐样本记录而不是靠离屏 layer 尺寸反推
    // （后者只在毛玻璃真正组合出来时才有值）。
    val windowSize = LocalWindowInfo.current.containerSize

    // ── 动画启动前那一次长帧（缺陷 C 的症状本身）──
    //
    // 为什么要量两次 withFrameNanos 之间、而不是「路由变更 → 下一帧」：
    // Compose 的帧回调（withFrameNanos）在**一帧的开头**触发，早于该帧的重组 / 测量 / 布局 / 绘制。
    // 按 Nav3 字节码，路由变更的当帧（N）只构造 NavEntry、目标页不组合；目标页在帧 N+1 才首次组合，
    // 而 animateTo 挂起在 waitForCompositionAfterTargetStateChange() 等它完成，动画首帧随后才跑。
    // 所以「帧 N+1 起点 → 帧 N+2 起点」这一段的时长，正好等于**承担了目标页冷组合的那一帧**的耗时。
    // 若只量到帧 N+1 起点，测到的是调度延迟，恰好把要测的开销漏在后面。
    //
    // 本量与下面的动画期采样相互独立：它不依赖 PageTransitionRegistry（后者经 DisposableEffect 登记、
    // 比组合晚一帧，用来定位启动前那一帧会系统性偏移）。
    val preAnimationFrameNanos = remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(routeLabel) {
        routePair[0] = routePair[1]
        routePair[1] = routeLabel
        withFrameNanos { }
        val frameStart = System.nanoTime()
        withFrameNanos { }
        preAnimationFrameNanos.value = System.nanoTime() - frameStart
    }

    // 同一条路径「第几次」走：首次进入某页要付冷数据 + 网络 + 首次解码 + 首次组合的代价，与热态完全
    // 不是一个量级（2026-08-24 实测：首次进入分区浏览 47.44ms/5 帧，随后各次 7.8–13.2ms/29–48 帧）。
    // 归档的七档 blur 实验没有区分这两者，各档拿到多少次冷进入不受控，档间比较因此可疑。
    // 记进样本后，分析时可直接按次序剔除冷样本。
    val visitCounts = remember { mutableMapOf<String, Int>() }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val from = routePair[0]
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
            val pair = "$from->${label.value}"
            val visit = (visitCounts[pair] ?: 0) + 1
            visitCounts[pair] = visit
            report(
                intervals = intervals,
                appLogger = appLogger,
                fromRoute = from,
                toRoute = label.value,
                windowWidth = windowSize.width,
                windowHeight = windowSize.height,
                preAnimationFrameNanos = preAnimationFrameNanos.value,
                visit = visit,
                libraryBrowseContext = latestLibraryBrowseContext.value,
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
    preAnimationFrameNanos: Long?,
    visit: Int,
    libraryBrowseContext: LibraryBrowseProbeContext?,
) {
    if (intervals.size < MinSamplesToReport) return
    // C1 / C2 / B 三段分开列，禁止互相掩盖（台账 §一之二）。
    //
    // 为什么必须把动画第 1 帧单独摘出来：它承担目标页的**首次绘制**（组合/布局在启动前那一帧，见
    // 台账 §三 2），实测 52–86ms，而其后各帧贴预算。作为 ~35 个样本里的一个离群值，它让中位数
    // 几乎不动、掉帧率只 +1/35 —— 于是「动画期指标看起来快达标、用户却仍觉得启动卡」持续了两轮。
    // 分布统计从此只统计第 2 帧起，第 1 帧以 `首绘帧ms` 单列。
    val firstFrame = intervals.first()
    val steady = intervals.drop(1)
    val sorted = steady.sorted()
    val message = buildString {
        append("blur[").append(BlurExperiment.describe()).append("]")
        if (ContentExperiment.enabled) append(" 纯色内容=").append(ContentExperiment.describe())
        if (CardRenderExperiment.enabled) append(" 卡片[").append(CardRenderExperiment.describe()).append("]")
        append(" 路由=").append(fromRoute).append("->").append(toRoute)
        append(formatLibraryBrowseProbeContext(fromRoute, toRoute, libraryBrowseContext))
        append(" 第").append(visit).append("次")
        append(" 窗口=").append(windowWidth).append("x").append(windowHeight)
        // C1：目标页首次组合/布局。C2：目标页首次绘制。两者相加才是用户感知到的那一下停顿。
        append(" C1启动前ms=").append(preAnimationFrameNanos?.ms() ?: "n/a")
        append(" C2首绘帧ms=").append(firstFrame.ms())
        append(" C1+C2ms=").append(((preAnimationFrameNanos ?: 0L) + firstFrame).ms())
        append(" 动画期帧数=").append(intervals.size)
        append(" 第2帧起 p50=").append(sorted.percentileMs(50))
        append(" p95=").append(sorted.percentileMs(95))
        append(" p99=").append(sorted.percentileMs(99))
        append(" worst=").append(sorted.last().ms())
        append(" 逐帧=").append(intervals.map { it.ms() })
        append(" 离屏layer=").append(BlurExperiment.layerSizeSummary())
        append(" 分支=").append(BlurExperiment.noteSummary())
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
private const val LibraryBrowseRouteLabel = "LibraryBrowse"

internal data class LibraryBrowseProbeContext(
    val libraryName: String,
    val itemCount: Int?,
)

internal fun formatLibraryBrowseProbeContext(
    fromRoute: String,
    toRoute: String,
    context: LibraryBrowseProbeContext?,
): String = if (fromRoute == LibraryBrowseRouteLabel || toRoute == LibraryBrowseRouteLabel) {
    " 库=${context?.libraryName ?: "n/a"} 条目数=${context?.itemCount ?: "n/a"}"
} else {
    ""
}

private fun List<Long>.percentileMs(p: Int): Double = this[((size - 1) * p) / 100].ms()

private fun Long.ms(): Double = (this / 10_000).toDouble() / 100.0
