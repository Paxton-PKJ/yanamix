package me.paxton.yanamix.videoplayer.backend.mediamp

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.openani.mediamp.mpv.MPVHandle

/**
 * 画面增强（Anime4K）**真实媒体接线**的运行回归：普通视频、纯音频、Quality 三档。
 *
 * ## 这条链路读的是编码尺寸，不是显示尺寸
 *
 * 适配器 `mediamp.mediaProperties.collectLatest` 里由 mpv 属性 **`video-params/w,h`**（mpv 的**编码**
 * 宽高）驱动 `setVideoEnhancementVideoSize`。曾经尝试过改用上游 `MediaProperties.videoWidth/videoHeight`
 * （= mpv `dwidth/dheight`，带 SAR 的**显示**尺寸）来驱动增强判断，但该实验在真实 SAR 片源上把
 * 增强的 effective 从 Off 变成 Performance（1024×576 显示 vs 720×576 编码），并被主审判定为生产接线
 * 不可靠而**整体撤回**（实验源码与反例见树外 `source-e-experiment`）。本类只回归**保留下来**的编码尺寸
 * 路径，**不**声称已适配显示尺寸 / SAR / 旋转——那些属未交付、未满足的事实。
 *
 * ## 本类证明什么、不证明什么
 *
 * - 用真实片源驱动完整链路：`setMediaData` → mpv `video-params/w,h` → `MediaProperties` 发射 → collector
 *   → `setVideoEnhancementVideoSize` → 控制器 `needsUpscale` → 真实 `glsl-shaders` 属性；
 * - 判定依据是 **mpv 自身属性** `glsl-shaders`（不是命令回执），并在状态机线程上读取以排在
 *   append/remove 命令之后；
 * - 等待由 [MpvLogSink] 的非阻塞 [CompletableDeferred] 信号驱动（沿用 [WindowsMediampSmokeTest] 模式），
 *   不用 sleep 等初始化；
 * - shader 数量只证明**接线**（Performance=1 / Quality=6 / Off=0），**不认证画质 / HDR / 字幕**。
 *
 * ## 素材（本轮自建，ffmpeg 生成；不读用户媒体）
 *
 * 由环境变量 [FIXTURES_ENV] 指向的目录提供两个文件：
 * - `standard-16x9.mp4`：编码 1280x720 的普通视频；
 * - `audio-only.m4a`：纯音频，无视频流 → 视频尺寸不可用（null）。
 *
 * 缺变量、缺目录或缺任一文件时用 JUnit `Assume` 显式跳过，不把「未验」记成通过。
 *
 * ## viewport 口径（重要）
 *
 * 增强判断的 viewport 是**控制器输入**：本类用 `setVideoEnhancementViewport` 显式注入，这是**人工测试
 * 输入，不是屏幕实测**。生产里该值来自 `DesktopPlayerSurfaceContent` 的 Compose 布局约束。窗口本身只
 * 提供真实 redrawer（尺寸不参与判定），其物理尺寸仅作上下文记录。
 *
 * `@Test(timeout)` 是**测试终止预算**（无 UI 进程须有限时退出），按每段真实 open 的既有 60s 口径叠加，
 * 不是产品限制。
 */
class MediampVideoEnhancementRuntimeTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    /**
     * 普通视频：编码 1280×720 的片源在「应关」viewport 下无 shader；放大到「应开」viewport 后挂上 1 个
     * Performance shader；缩回后撤销为 0。切换与撤销都由诊断信号驱动，不用固定等待。
     */
    @Test(timeout = 240_000)
    fun standardVideoDrivesUpscaleActivationAndRevocation() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixtures = requireFixtures()
        runBlocking {
            val diagnostics = EnhancementDiagnostics()
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    logSink = diagnostics,
                ).createPlayer()
            }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                val support = assertIs<VideoEnhancementSupport>(adapter)
                val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                withMediampTestSurfaceWindow(player) { window ->
                    val metrics = windowMetrics(window)
                    println(
                        "[video-enhancement] windowAwtLogical=${metrics.logicalWidth}x${metrics.logicalHeight} " +
                            "defaultTransformScale=${metrics.scaleX}x${metrics.scaleY} " +
                            "windowPhysicalPixels=${metrics.physicalWidth}x${metrics.physicalHeight} " +
                            "(width/height are AWT logical sizes; physical pixels are logical x measured " +
                            "defaultTransform; the window only provides a real redrawer — the enhancement " +
                            "viewport below is a manual controller test input, not a screen measurement)",
                    )
                    support.setVideoEnhancementMode(VideoEnhancementMode.Performance)
                    runEncodingSizeScenario(adapter, support, handle, diagnostics, fixtures)
                    support.setVideoEnhancementMode(VideoEnhancementMode.Off)
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }
        }
    }

    /**
     * 视频→纯音频的撤销与不串值：先在「应开」viewport 激活（真实 shader 已挂上），再换纯音频片源——
     * 视频尺寸变为不可用，增强必须撤销（shader 数归零），且不得把上一集的视频尺寸带进音频。
     */
    @Test(timeout = 240_000)
    fun audioOnlyLoadRevokesEnhancementWithoutInheritingPreviousVideoSize() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixtures = requireFixtures()
        runBlocking {
            val diagnostics = EnhancementDiagnostics()
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    logSink = diagnostics,
                ).createPlayer()
            }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                val support = assertIs<VideoEnhancementSupport>(adapter)
                val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                withMediampTestSurfaceWindow(player) { _ ->
                    // 请求 Performance，viewport 取一个对 1280x720 会放大的尺寸。
                    support.setVideoEnhancementMode(VideoEnhancementMode.Performance)
                    support.setVideoEnhancementViewport(1920, 1080)

                    // 1) 普通片源：装载后编码尺寸 1280x720，控制器据尺寸放大，挂上 1 个 shader。
                    val videoSizeSignal = diagnostics.arm { line ->
                        line.startsWith("trigger=video ") && diagnosticField(line, "video") == "1280x720"
                    }
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(60_000) { player.load(videoMedia(fixtures, "standard-16x9.mp4"), null) },
                    )
                    videoSizeSignal.await("the standard clip to push its 1280x720 encoded size")
                    awaitShaderCount(
                        handle,
                        adapter,
                        1,
                        "Performance mode must append exactly one shader once 1280x720 is known at 1920x1080",
                    )

                    // 2) 换纯音频：视频尺寸不可用 → 撤销，且 video=nullxnull（不带入上一集维度）。
                    val audioSizeSignal = diagnostics.arm { line ->
                        line.startsWith("trigger=video ") && diagnosticField(line, "video") == "nullxnull"
                    }
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(60_000) { player.load(audioMedia(fixtures), null) },
                    )
                    audioSizeSignal.await("the audio-only load to push an unavailable video size")
                    assertEquals(null, adapter.mediamp.mediaProperties.value?.videoWidth)
                    assertEquals(null, adapter.mediamp.mediaProperties.value?.videoHeight)
                    awaitShaderCount(
                        handle,
                        adapter,
                        0,
                        "audio-only media has no video size; the previous video's enhancement must be revoked",
                    )
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }
        }
    }

    /**
     * Quality（6 级 Anime4K 链）的真实属性与撤销核验。
     *
     * 与 Performance 用例同构，但断言 Quality 挂的是**完整 6 个** shader，
     * 缩回非放大 viewport 后全部撤销为 0。判定依据仍是 mpv 自身 `glsl-shaders` 属性（不是命令回执），
     * 经 [shaderCount] 读取——属性不可读即断言失败，不把 null 当 0。6 个 shader 只证明**接线**
     * （模式生效且可撤销），**不认证画质**。
     */
    @Test(timeout = 240_000)
    fun qualityModeAttachesSixShadersAndRevokesAtNonUpscalingViewport() {
        assumeTrue("MediaMP Windows runtime and a real graphics session are required", isWindows)
        assumeGraphicsEnvironment()
        val fixtures = requireFixtures()
        runBlocking {
            val diagnostics = EnhancementDiagnostics()
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    logSink = diagnostics,
                ).createPlayer()
            }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                val support = assertIs<VideoEnhancementSupport>(adapter)
                val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                withMediampTestSurfaceWindow(player) { _ ->
                    // 先设「应关」viewport、装载、等尺寸到位（含若干次调度器往返让 load 后的瞬时
                    // mediaProperties 复位先落定），再切到放大档看 Quality 挂载。
                    support.setVideoEnhancementViewport(640, 360)
                    support.setVideoEnhancementMode(VideoEnhancementMode.Quality)
                    val videoSizeSignal = diagnostics.arm { line ->
                        line.startsWith("trigger=video ") && diagnosticField(line, "video") == "1280x720"
                    }
                    assertIs<PlayerResult.Success<Unit>>(
                        withTimeout(60_000) { player.load(videoMedia(fixtures, "standard-16x9.mp4"), null) },
                    )
                    videoSizeSignal.await("the standard clip to push its 1280x720 encoded size")
                    awaitShaderCount(
                        handle,
                        adapter,
                        0,
                        "at the non-upscaling viewport 640x360 no Quality shader may be attached",
                    )

                    val activateSignal = diagnostics.arm { line ->
                        line.startsWith("trigger=viewport ") &&
                            diagnosticField(line, "effective") == "Quality" &&
                            diagnosticField(line, "video") == "1280x720"
                    }
                    support.setVideoEnhancementViewport(1920, 1080)
                    activateSignal.await("Quality to activate at 1920x1080 for 1280x720")
                    awaitShaderCount(
                        handle,
                        adapter,
                        6,
                        "Quality must append exactly six Anime4K shaders (the full quality chain)",
                    )

                    val revokeSignal = diagnostics.arm { line ->
                        line.startsWith("trigger=viewport ") &&
                            diagnosticField(line, "effective") == "Off" &&
                            diagnosticField(line, "video") == "1280x720"
                    }
                    support.setVideoEnhancementViewport(640, 360)
                    revokeSignal.await("Quality to revoke at 640x360 for 1280x720")
                    awaitShaderCount(
                        handle,
                        adapter,
                        0,
                        "shrinking below the upscale threshold must revoke all six Quality shaders",
                    )
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }
        }
    }

    // ------------------------------------------------------------------ scenario runner

    /**
     * 单场景：编码 1280×720 的普通片源在「应关」viewport 装载（并核对 mpv `video-params/w,h` 实测编码
     * 尺寸），放大到「应开」viewport 激活 1 个 Performance shader，再缩回「应关」viewport 撤销。
     */
    private suspend fun runEncodingSizeScenario(
        adapter: DesktopMediampMediaPlayer,
        support: VideoEnhancementSupport,
        handle: MPVHandle,
        diagnostics: EnhancementDiagnostics,
        fixtures: Path,
    ) {
        val encodedToken = "1280x720"
        support.setVideoEnhancementViewport(640, 360)

        val videoSizeSignal = diagnostics.arm { line ->
            line.startsWith("trigger=video ") && diagnosticField(line, "video") == encodedToken
        }
        assertIs<PlayerResult.Success<Unit>>(
            withTimeout(60_000) { adapter.load(videoMedia(fixtures, "standard-16x9.mp4"), null) },
        )
        videoSizeSignal.await("the standard clip to push its encoded size $encodedToken")

        // 保留路径的输入就是 mpv 编码尺寸：这里读真实属性作旁证（不是控制器收到的回执）。
        val encoded = encodingVideoSize(handle, adapter)
        println("[video-enhancement] media=standard-16x9 mpvVideoParams=$encoded (retained encoding-size path)")
        assertEquals(1280, encoded?.first, "mpv video-params/w (coded width) of the standard clip")
        assertEquals(720, encoded?.second, "mpv video-params/h (coded height) of the standard clip")

        // 应关 viewport：无 shader。
        awaitShaderCount(
            handle,
            adapter,
            0,
            "enhancement must be OFF at the non-upscaling viewport 640x360",
        )

        // 放大到应开 viewport：effective=Performance 且真实属性出现 1 个 shader。
        val activateSignal = diagnostics.arm { line ->
            line.startsWith("trigger=viewport ") &&
                diagnosticField(line, "effective") == "Performance" &&
                diagnosticField(line, "video") == encodedToken
        }
        support.setVideoEnhancementViewport(1920, 1080)
        activateSignal.await("Performance to activate at 1920x1080")
        awaitShaderCount(
            handle,
            adapter,
            1,
            "Performance must append exactly one shader at the upscaling viewport 1920x1080",
        )

        // 缩回应关 viewport：撤销，属性清空。
        val revokeSignal = diagnostics.arm { line ->
            line.startsWith("trigger=viewport ") &&
                diagnosticField(line, "effective") == "Off" &&
                diagnosticField(line, "video") == encodedToken
        }
        support.setVideoEnhancementViewport(640, 360)
        revokeSignal.await("Performance to revoke at 640x360")
        awaitShaderCount(
            handle,
            adapter,
            0,
            "shrinking back below the upscale threshold must revoke the shader",
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun videoMedia(fixtures: Path, fileName: String): PlayerMedia = PlayerMedia(
        id = fileName,
        sources = listOf(PlayerMediaSource(id = fileName, uri = fixtures.resolve(fileName).toUri().toString())),
    )

    private fun audioMedia(fixtures: Path): PlayerMedia = PlayerMedia(
        id = "audio-only",
        sources = listOf(
            PlayerMediaSource(id = "audio-only", uri = fixtures.resolve("audio-only.m4a").toUri().toString()),
        ),
    )

    /**
     * 读 mpv `video-params/w,h` 的实测编码尺寸（在状态机线程上读）。这是保留路径的输入来源旁证。
     */
    private suspend fun encodingVideoSize(
        handle: MPVHandle,
        adapter: DesktopMediampMediaPlayer,
    ): Pair<Int, Int>? = withContext(adapter.mediamp.mainDispatcher) {
        val width = handle.getPropertyString("video-params/w")?.toIntOrNull()
        val height = handle.getPropertyString("video-params/h")?.toIntOrNull()
        if (width != null && height != null) width to height else null
    }

    /**
     * 读 mpv 自身的 `glsl-shaders` 属性并数 Anime4K 条目。在状态机线程上读，保证排在 append/remove 命令
     * 之后；这是「是否真的挂上」的判据（命令回执不算）。
     *
     * **列表分隔符**：该属性在此接口下返回的是**以 `;` 分隔**的一行字符串（实测六个条目为一行，
     * `a.glsl;b.glsl;...f.glsl`；**无 shader 时为空串**）。早期实现只按 `\n` 切分，会把整行当成 1 个
     * 条目——那使「Performance==1」恰好看上去通过，却**永远数不出 2 个以上**，是本用例加 Quality 时才
     * 暴露的真实计数缺陷。这里同时按 `;` 与 `\n` 切分，兼容两种分隔。
     *
     * **属性不可读（null）必须显式失败**：`raw.orEmpty()` 会把「读不到属性」伪装成 0 个 shader，
     * 使「撤销后 0 个」这类断言在读取失败时也假通过。空属性（`""`，无 shader）与 `null`（不可读）是
     * 两种语义，前者计 0、后者断言失败。
     */
    private suspend fun shaderCount(handle: MPVHandle, adapter: DesktopMediampMediaPlayer): Int {
        val raw = kotlin.test.assertNotNull(
            withContext(adapter.mediamp.mainDispatcher) { handle.getPropertyString("glsl-shaders") },
            "mpv glsl-shaders must be readable; null means the property read failed, not 'no shaders'",
        )
        return raw.split(';', '\n').count { it.isNotBlank() && it.contains("Anime4K") }
    }

    /**
     * 等待 `glsl-shaders` 收敛到 [expected]。
     *
     * 追加/移除由 `enhancementCommandScope` 上的命令异步执行，其**诊断行在真正改属性之前**就发出（见
     * [MpvVideoEnhancementController.applyIfReady]：先 `diagnostic(state)` 再 append/remove）。因此「看到
     * 触发诊断行」不等于「属性已改完」，直接读计数会与在途命令竞争（全量并发跑时暴露）。这里以**真实
     * 属性**的收敛为同步条件：轮询到期望值即返回，超时则带上最后一次真实读数失败——不放过一直不收敛的
     * 错误状态，也不用固定 sleep 掩盖。
     */
    private suspend fun awaitShaderCount(
        handle: MPVHandle,
        adapter: DesktopMediampMediaPlayer,
        expected: Int,
        description: String,
        budgetMs: Long = 20_000,
    ): Int {
        val deadline = System.currentTimeMillis() + budgetMs
        var last = -1
        while (System.currentTimeMillis() < deadline) {
            last = shaderCount(handle, adapter)
            if (last == expected) return last
            delay(100)
        }
        assertEquals(expected, last, "glsl-shaders did not converge within ${budgetMs}ms: $description")
        return last
    }

    private fun requireFixtures(): Path {
        val raw = System.getenv(FIXTURES_ENV)
        assumeTrue("$FIXTURES_ENV must point to the display-size fixture directory", !raw.isNullOrBlank())
        val dir = Path.of(raw!!)
        assumeTrue("$FIXTURES_ENV must point to an existing directory: $dir", Files.isDirectory(dir))
        listOf(
            "standard-16x9.mp4",
            "audio-only.m4a",
        ).forEach { name ->
            assumeTrue("$FIXTURES_ENV must contain $name", Files.isRegularFile(dir.resolve(name)))
        }
        return dir
    }

    private companion object {
        const val FIXTURES_ENV = "YANAMIX_MEDIAMP_DISPLAY_SIZE_FIXTURES"
    }
}

/** 从 `trigger=video requested=Performance effective=Off video=1280x720 viewport=640x360` 取字段。 */
internal fun diagnosticField(line: String, key: String): String? =
    line.split(' ').firstOrNull { it.startsWith("$key=") }?.substringAfter('=')

/**
 * 收集增强控制器的诊断行并支持「先注册、后触发」的等待（沿用 [WindowsMediampSmokeTest] 的非阻塞模式）。
 *
 * [write] 在 mpv 日志回调线程/状态机线程上被调用，实现**绝不阻塞**：只做字符串匹配、往并发列表追加、
 * 完成匹配的 [CompletableDeferred]。等待方在**触发动作之前**用 [arm] 注册谓词，因此不存在「行先到、
 * 注册在后」的丢失窗口；[ArmedLine.await] 用测试终止预算（[withTimeout]）而不是 sleep。
 */
internal class EnhancementDiagnostics : MpvLogSink {
    private val lines = CopyOnWriteArrayList<String>()
    private val waiters = CopyOnWriteArrayList<Waiter>()

    private class Waiter(val predicate: (String) -> Boolean, val deferred: CompletableDeferred<Unit>)

    override fun beginSession(label: String?) = Unit

    override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
        if (prefix != "yanamix/anime4k") return
        lines.add(line)
        waiters.forEach { waiter ->
            if (waiter.predicate(line)) waiter.deferred.complete(Unit)
        }
    }

    /** 已观察到的诊断行（失败诊断用）。 */
    val seen: List<String> get() = lines.toList()

    /** 注册一个「未来的诊断行」等待者；须在触发动作**之前**调用。 */
    fun arm(predicate: (String) -> Boolean): ArmedLine {
        val deferred = CompletableDeferred<Unit>()
        waiters.add(Waiter(predicate, deferred))
        return ArmedLine(deferred, this)
    }
}

/** [EnhancementDiagnostics.arm] 的句柄：只暴露等待能力，超时附完整已观察诊断行。 */
internal class ArmedLine internal constructor(
    private val deferred: CompletableDeferred<Unit>,
    private val diagnostics: EnhancementDiagnostics,
) {
    suspend fun await(description: String, timeoutMillis: Long = 60_000) {
        try {
            withTimeout(timeoutMillis) { deferred.await() }
        } catch (timeout: TimeoutCancellationException) {
            throw AssertionError(
                "timed out after ${timeoutMillis}ms waiting for $description; " +
                    "anime4k lines=${diagnostics.seen}",
                timeout,
            )
        }
    }
}
