package me.paxton.yanamix.appshell.navigation

import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.feature.library.LibrarySection
import me.paxton.yanamix.feature.library.LibraryScreen
import me.paxton.yanamix.feature.library.LibraryUiState
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationScaffold
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader
import me.paxton.yanamix.ui.foundation.transition.PageTransitionRegistry
import me.paxton.yanamix.ui.foundation.transition.Register

/**
 * 页面过渡**动画开始之后**每一帧还在做多少 UI 线程工作的量化探针（缺陷 B）。
 *
 * ## 口径（重要，决定这份数字能不能用）
 *
 * - `mainClock.autoAdvance = false`：虚拟时钟只按本测试的节拍前进，动画帧与测量帧一一对应。
 * - 每次 `advanceTimeByFrame()` 后紧跟一次 `waitForIdle()`，**计时覆盖这一对**。因此单帧数字的含义是
 *   「让这一动画帧彻底稳定所需的 UI 线程工作」，含该帧触发的主线程 effect，**不含**任何后台线程工作。
 * - 图片走 `failFastImageLoader`：不发网络请求，`AsyncMediaImage` 整棵组合树照常建立。因此帧内不会混入
 *   DNS / IO 等待——这正是上一轮用 `waitForIdle()` 直接量「组合成本」时把异步级联算进关键路径的错误来源。
 * - 时钟不前进时 `waitForIdle()` 可能重复渲染同一虚拟时刻，故同时记录**每帧的绘制遍数**：
 *   若某帧需要多遍才稳定，会在 draw 计数上直接暴露，不会被平均掉。
 * - 绝对毫秒跨机器不可比（JIT / GC / 无 GPU present 的 headless skiko）。**判读看计数与相对变化**，
 *   帧预算仅作参照：60Hz 16.67ms、165Hz 6.06ms。
 *
 * ## 测什么
 *
 * 「媒体库 → 另一页」的栈内 push，且**同时**发生毛玻璃退出（目标路由不在毛玻璃场景集合内，app-shell
 * 会立刻把图源置空，导航壳随之跑 220ms 整窗 alpha 淡出）——这正是掉帧最重的真实组合。
 * 计数落在页面内容根上：
 * - composition：条目内容 composable 每帧被调用几次
 * - measure：页面根节点每帧被测量几次
 * - draw：页面根节点每帧被绘制几次
 *
 * 本探针只打印、不断言阈值：它的用途是修复前后对比，而不是在 CI 里钉死一个机器相关的数字。
 */
@OptIn(ExperimentalTestApi::class)
class PageTransitionFrameCostProbeTest {

    @Test
    fun reportPerFrameWorkDuringStackPushWithFrostedFadeOut() = runComposeUiTest {
        report(label = "push：媒体库 → 子页（同时毛玻璃淡出）", pop = false, imagesSucceed = false)
    }

    @Test
    fun reportPerFrameWorkDuringStackPop() = runComposeUiTest {
        report(label = "pop：子页 → 媒体库（同时毛玻璃淡入）", pop = true, imagesSucceed = false)
    }

    /**
     * 异步级联口径的对照组（缺陷 B 的第 2 项）：目标页组合时会发出几十个图片请求，
     * 本变体让它们**全部成功**，于是结果在过渡窗口内陆续落地。
     *
     * 后台协程与网络本身不算问题；这一组要证明的是其**结果**是否在动画窗口内造成
     * snapshot 失效 / 重组 / 重测 / 重绘。若造成，计数会相对 fail-fast 组明显抬升；若不造成，两组应当一致。
     */
    @Test
    fun reportPerFrameWorkWhenImageResultsLandDuringTheTransition() = runComposeUiTest {
        report(label = "push + 图片全部成功（异步级联落在过渡窗口内）", pop = false, imagesSucceed = true)
    }

    private class Counters {
        var compositions = 0
        var measures = 0
        var draws = 0

        /**
         * 图片请求被 Interceptor 应答的次数。**在加载器线程上自增**，故必须原子。
         * 它是异步级联口径的对照量：只有它在过渡窗口内明显上升，才说明「图片结果确实落在窗口内」，
         * 上面三个计数是否随之上升才有意义——否则该变体是空跑，不能拿来下结论。
         */
        val imageResults = AtomicInteger(0)
    }

    private class FrameSample(
        val nanos: Long,
        val compositions: Int,
        val measures: Int,
        val draws: Int,
        val imageResults: Int,
    )

    private fun ComposeUiTest.report(label: String, pop: Boolean, imagesSucceed: Boolean) {
        val counters = Counters()
        val backStack = mutableStateListOf<String>(RootRoute)
        if (pop) backStack.add(ChildRoute)
        // 毛玻璃图源：与 app-shell 一致——只有媒体库（根路由）在毛玻璃场景集合内。
        var frostedUrl by mutableStateOf(if (pop) null else FrostedUrl)
        val registry = PageTransitionRegistry()
        val loader = if (imagesSucceed) {
            succeedingImageLoader(PlatformContext.INSTANCE, counters.imageResults)
        } else {
            failFastImageLoader(PlatformContext.INSTANCE, counters.imageResults)
        }

        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalImageLoader provides loader) {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    Surface(Modifier.fillMaxSize()) {
                        YanamixNavigationScaffold(
                            layout = YanamixNavigationLayout.Side,
                            items = emptyList(),
                            compactItems = emptyList(),
                            onItemSelected = {},
                            frostedBackdropUrl = frostedUrl,
                            pageTransitions = registry,
                        ) { padding ->
                            NavDisplay(
                                backStack = backStack,
                                onBack = { backStack.removeLastOrNull() },
                                entryProvider = { key ->
                                    NavEntry(key) { routeKey ->
                                        // 与 App.kt 的条目包装同构：条目内容就地登记自身过渡状态。
                                        val entryTransition = LocalNavAnimatedContentScope.current.transition
                                        registry.Register(
                                            entryTransition.isRunning ||
                                                entryTransition.currentState != entryTransition.targetState,
                                        )
                                        counters.compositions++
                                        InstrumentedPage(routeKey, counters, padding)
                                    }
                                },
                                transitionSpec = {
                                    slideInHorizontally(initialOffsetX = { it }) togetherWith
                                        slideOutHorizontally(targetOffsetX = { -it })
                                },
                                popTransitionSpec = {
                                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                                        slideOutHorizontally(targetOffsetX = { it })
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }

        // 稳定到静止：首屏组合、毛玻璃淡入、图片失败回落全部落定，之后的计数才只属于过渡本身。
        mainClock.advanceTimeBy(SettleMillis)
        waitForIdle()

        val samples = mutableListOf<FrameSample>()
        val gcBefore = gcSnapshot()
        if (pop) {
            backStack.removeLastOrNull()
            frostedUrl = FrostedUrl
        } else {
            backStack.add(ChildRoute)
            frostedUrl = null
        }

        repeat(MeasuredFrames) {
            val c0 = counters.compositions
            val m0 = counters.measures
            val d0 = counters.draws
            val i0 = counters.imageResults.get()
            val start = System.nanoTime()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            val elapsed = System.nanoTime() - start
            samples += FrameSample(
                nanos = elapsed,
                compositions = counters.compositions - c0,
                measures = counters.measures - m0,
                draws = counters.draws - d0,
                imageResults = counters.imageResults.get() - i0,
            )
        }

        val times = samples.map { it.nanos }.sorted()
        val gc = gcSnapshot() - gcBefore
        println(
            "[frame-cost] $label\n" +
                "[frame-cost]   帧耗时 p50=${times.percentile(50)}ms " +
                "p95=${times.percentile(95)}ms p99=${times.percentile(99)}ms " +
                "worst=${times.last().ms()}ms（参照 60Hz 16.67ms / 165Hz 6.06ms）\n" +
                "[frame-cost]   过渡窗口共 ${samples.size} 帧：" +
                "composition ${samples.sumOf { it.compositions }} 次、" +
                "measure ${samples.sumOf { it.measures }} 次、" +
                "draw ${samples.sumOf { it.draws }} 次、" +
                "图片结果 ${samples.sumOf { it.imageResults }} 个、" +
                "GC ${gc.count} 次/${gc.millis}ms\n" +
                "[frame-cost]   逐帧 composition=${samples.map { it.compositions }}\n" +
                "[frame-cost]   逐帧 measure=${samples.map { it.measures }}\n" +
                "[frame-cost]   逐帧 draw=${samples.map { it.draws }}\n" +
                "[frame-cost]   逐帧图片结果=${samples.map { it.imageResults }}\n" +
                "[frame-cost]   逐帧耗时(ms)=${samples.map { it.nanos.ms() }}",
        )
    }

    /** 在页面内容根节点上挂测量 / 绘制计数；只包在测试侧，不改生产代码路径。 */
    @Composable
    private fun InstrumentedPage(routeKey: String, counters: Counters, padding: PaddingValues) {
        Box(
            Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    counters.measures++
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .drawWithContent {
                    counters.draws++
                    drawContent()
                }
                .padding(padding),
        ) {
            LibraryScreen(
                state = if (routeKey == RootRoute) rootState else childState,
                server = server,
                categories = emptyList(),
                onRetry = {},
                onRefresh = {},
                onMediaClick = {},
                onWatchHistoryClick = { _, _ -> },
                onLibraryClick = {},
                onCategoryVisibleChange = { _, _ -> },
                onCategoryReorder = {},
            )
        }
    }

    private fun List<Long>.percentile(p: Int): Double = this[((size - 1) * p) / 100].ms()

    private fun Long.ms(): Double = (this / 10_000).toDouble() / 100.0

    /**
     * GC 累计次数与耗时。要求「必须证明异步结果在动画窗口内造成 allocation 或 GC」，故一并采样：
     * G1 的 STW 停顿若落在过渡帧上就是真实掉帧来源（JBR 只能用 G1，见既有归档）。
     * 注意本探针的图片是 1×1 纯色图、不做真实解码，因此**测不到真实位图解码的分配压力**；
     * 这里为 0 只能排除「本探针路径」，不能排除真机上的整图解码。
     */
    private class GcStat(val count: Long, val millis: Long) {
        operator fun minus(other: GcStat) = GcStat(count - other.count, millis - other.millis)
    }

    private fun gcSnapshot(): GcStat {
        val beans = ManagementFactory.getGarbageCollectorMXBeans()
        return GcStat(
            count = beans.sumOf { it.collectionCount.coerceAtLeast(0) },
            millis = beans.sumOf { it.collectionTime.coerceAtLeast(0) },
        )
    }

    private companion object {
        const val RootRoute = "library"
        const val ChildRoute = "child"
        const val FrostedUrl = "https://example.invalid/backdrop.jpg"

        /** 稳定期：毛玻璃 220ms + 背景 crossfade 480ms + 首屏 effect，留足余量。 */
        const val SettleMillis = 3_000L

        /**
         * 过渡窗口取 30 帧：App.kt 的栈内滑动约 300ms，毛玻璃淡出 220ms，
         * 在测试时钟默认 16ms 帧长下 30 帧≈480ms，完整覆盖两者并留出结束后的静止帧作对照。
         */
        const val MeasuredFrames = 30

        /** 瞬间失败的 ImageLoader：保留整棵图片组合树，但不发任何网络请求。 */
        fun failFastImageLoader(context: PlatformContext, served: AtomicInteger): ImageLoader =
            ImageLoader.Builder(context)
                .components {
                    add(
                        Interceptor { chain ->
                            served.incrementAndGet()
                            ErrorResult(
                                image = null,
                                request = chain.request,
                                throwable = IllegalStateException("probe: no network"),
                            )
                        },
                    )
                }
                .build()

        /**
         * 瞬间成功的 ImageLoader：同样不发网络请求，但返回一张 1×1 纯色图，
         * `dataSource = NETWORK` 使 Coil 认为「不是内存命中」，从而按生产请求里的 `crossfade(300ms)` 播放过渡。
         * 内存缓存禁用，保证每次组合都走一遍「请求 → 成功 → 过渡」的完整异步路径。
         */
        fun succeedingImageLoader(context: PlatformContext, served: AtomicInteger): ImageLoader =
            ImageLoader.Builder(context)
                .memoryCache(null)
                .diskCache(null)
                .components {
                    add(
                        Interceptor { chain ->
                            served.incrementAndGet()
                            SuccessResult(
                                image = ColorImage(color = 0xFF3366AA.toInt(), width = 1, height = 1),
                                request = chain.request,
                                dataSource = DataSource.NETWORK,
                            )
                        },
                    )
                }
                .build()

        val server = ServerProfile(
            id = ServerId("server-1"),
            name = "测试服务器",
            baseUrl = "http://localhost",
            loggedIn = true,
        )

        private fun images(seed: String) = listOf(
            MediaImage(url = "https://example.invalid/$seed-primary.jpg", kind = MediaImageKind.Primary),
            MediaImage(url = "https://example.invalid/$seed-backdrop.jpg", kind = MediaImageKind.Backdrop),
            MediaImage(url = "https://example.invalid/$seed-logo.png", kind = MediaImageKind.Logo),
        )

        private fun item(prefix: String, index: Int) = MediaItem(
            ref = MediaRef(ServerId("server-1"), MediaId("$prefix-$index")),
            title = "$prefix 条目 $index",
            type = MediaType.Movie,
            productionYear = 2020 + index % 5,
            genres = listOf("动作", "科幻"),
            communityRating = 7.5,
            images = images("$prefix-$index"),
        )

        private fun contentState(prefix: String) = LibraryUiState.Content(
            // 与推荐区上限一致（LibraryStateHolder 的 RecommendationMaxPages = 10）。
            latestItems = List(10) { item("$prefix-推荐", it) },
            watchHistoryItems = List(12) { item("$prefix-继续观看", it) },
            // 5 个分区 × 每区 15 条，与 LibraryStateHolder 的 browse limit = 15 一致。
            sections = List(5) { sectionIndex ->
                LibrarySection(
                    library = LibrarySummary(
                        id = LibraryId("$prefix-lib-$sectionIndex"),
                        serverId = ServerId("server-1"),
                        name = "媒体库 $sectionIndex",
                        images = images("$prefix-lib-$sectionIndex"),
                    ),
                    items = List(15) { item("$prefix-库$sectionIndex", it) },
                )
            },
        )

        val rootState = contentState("root")
        val childState = contentState("child")
    }
}
