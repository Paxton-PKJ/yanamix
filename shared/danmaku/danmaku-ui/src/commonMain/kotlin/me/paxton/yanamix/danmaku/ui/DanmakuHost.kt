package me.paxton.yanamix.danmaku.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSpan
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified
import me.paxton.yanamix.danmaku.api.warn
import me.paxton.yanamix.ui.foundation.theme.PlayerHudScrimColor
import me.paxton.yanamix.ui.foundation.theme.readableColorOnBackground
import androidx.compose.ui.graphics.compositeOver

@Composable
fun DanmakuHost(
    state: DanmakuHostState,
    // 选中字体（null=平台默认）与粗体开关（ADR-0035）。变更影响字形宽度：config 变化（fontId/bold）清状态机的
    // 宽度缓存，本 composable 的 LaunchedEffect 随 key 变化重注入 widthMeasurer，由 DanmakuHostState 按幸存
    // **原轨道**重登记占用（不重新分配轨道、不跳位）；此处仅透传到测量与绘制。
    fontFamily: FontFamily? = null,
    bold: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (!state.config.enabled) return

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fontResolver = LocalFontFamilyResolver.current
    val authorizedWidthResolver = LocalDanmakuWidthPreparationResolver.current
    val textDrawExperiment = LocalDanmakuTextDrawExperiment.current
    val diagnosticLogger = LocalDanmakuDiagnosticLogger.current

    // 临时诊断：默认关闭的原始帧探针（临时实验代码，见 DanmakuFrameTrace）。未设置
    // yanamix.experiment.danmakuTraceDir 时工厂返回 null——不创建探针、不新增协程/文件/时钟读/IO；
    // 显式空白/非法目录在平台工厂期显式报错。每实例一个 trace session，记录当时生效的运动模式名。
    // 生命周期 = 本 composable 组合期：打开播放页创建、退出播放页（卸载）时后台完整导出。
    val frameTrace = remember(state, diagnosticLogger) { openDanmakuFrameTrace(state.motionMode.name, diagnosticLogger) }
    DisposableEffect(frameTrace) {
        // 临时诊断：把**本** Host 的 trace 作为时间线 sink 挂到共享 state 上（探针关闭时为 null 短路）。
        // 退出组合期时**只摘除并关闭自己的这一个** trace，不触碰其他 composition 挂在同一 state 上的 sink；
        // 关闭后 state 已不再持有它，且它自身对关闭后的调用直接返回（关闭后不写）。
        frameTrace?.let { state.attachDiagnosticSink(it) }
        onDispose {
            frameTrace?.let { state.detachDiagnosticSink(it) }
            frameTrace?.close()
        }
    }

    // 临时帧探针：每个 Host/frameTrace 记忆**一个** plain 数字收集器（探针关闭时恒为 null），
    // **不在**每帧 onDraw 内分配对象。每帧 draw 开始前 reset，在原绘制遍历中就地写首条滚动弹幕的匿名代表位置，
    // recordDraw 复制其 primitive 字段。frameTrace 变更（新 session）时随 remember key 重建。
    val drawProbe = remember(frameTrace) { if (frameTrace != null) RollingDrawProbe() else null }

    // 屏蔽词谓词由上层（feature/player）经 LaunchedEffect(blocklist) → state.setBlockPredicate(...) 直接注入到
    // state（不走本 composable 参数）：setBlockPredicate 是普通函数、非 composable，可在 LaunchedEffect 内调用；
    // 且 blocklist 是 collectAsState，在父组合作用域直接读取订阅更可靠（见 ADR-0036 §2 修订）。
    // 渲染缓存跨帧复用 TextLayoutResult。ActiveDanmaku 自身缓存规范化 displayText；layout 使用结构化 style +
    // 稳定文本两级 key，缓存命中路径不再为每条弹幕拼接临时 String key。
    // 缓存世代由两类 key 共同界定：
    // - state/textMeasurer/fontFamily/bold/frameTrace：State 替换也必须结束原 renderer／预填请求的所有权；
    //   TextMeasurer 封装 density、font resolver 与 layout direction，
    //   任一环境变化都必须开启新世代，否则绘制会复用旧像素布局，而状态机宽度测量已按新 measurer 清缓存，
    //   造成运动几何与字形边界不一致；frameTrace 变更（新探针 session）也要换世代，否则 miss/clear 计数发到
    //   已关闭的 trace 实例。
    // - state.dataGeneration：**只**在装载新一批弹幕数据（repopulate）时递增，seek（同一份数据换位置）不变。
    //   故切集/重新匹配会释放上一批数据的布局缓存，而拖动进度条不会白丢缓存、也不会要求重测整集（清缓存是懒的：
    //   后续真正访问到的文本才重测）。
    val renderCache = remember(state, textMeasurer, fontFamily, bold, frameTrace, state.dataGeneration, textDrawExperiment, diagnosticLogger) {
        DanmakuRenderCache(
            // 仅在探针开启时计数（frameTrace 为 null 时短路为 null 检查）；命中缓存不计数，只记真实 loader 未命中。
            onLayoutMiss = { frameTrace?.onLayoutMiss(); textDrawExperiment?.layoutMissed() },
            onLayoutClear = { frameTrace?.onLayoutClear(); textDrawExperiment?.layoutCleared() },
            logger = diagnosticLogger,
        )
    }

    val textRenderer = rememberPlatformDanmakuTextRenderer(renderCache) { state.isPaused }
    val widthMeasurerOwner = remember(renderCache) { Any() }
    val widthPreparation = remember(renderCache, fontResolver, authorizedWidthResolver) { InitialWidthPreparationAttempt() }
    val rendererProbe = LocalDanmakuTextRendererProbe.current
    val liveRendererProbe by rememberUpdatedState(rendererProbe)
    DisposableEffect(textRenderer) {
        onDispose {
            textRenderer.close()
            liveRendererProbe?.onClosed(textRenderer.diagnosticSnapshot())
        }
    }

    // 注入「按 BASE_FONT_SIZE 实测、不换行、带选中字体与粗体」的宽度测量器，供状态机推导几何与过期边界。
    // key 含 state/frameTrace：闭包捕获了当前 trace session，session 变更（新 state 或新 frameTrace）时必须重建闭包，
    // 否则 measure 计数会经旧闭包发到已关闭的 trace 实例。key 仍含 fontFamily/bold：字体或粗体变更时重建测量器闭包，
    // 使后续 baseWidth 重测用新字形。
    // measureSingleLine 用 BASE_FONT_SIZE.sp 测，.sp 自带 ×density → 返回物理 px 宽度；状态机的预缩放坐标系 P
    // 的一个单位 = 缩放前 1 物理 px（scale(s) 才映射到最终物理），故 measuredWidth 直接用物理 px 宽即与 P 空间
    // 的 hostWidth(=size.width/s) 同口径，不再 ÷density。
    LaunchedEffect(state, frameTrace, textMeasurer, fontFamily, bold, textDrawExperiment, widthMeasurerOwner) {
        state.setWidthMeasurer(widthMeasurerOwner) { text ->
            // 真实文本测量调用计数（探针关闭时不计数）；渲染 layout 缓存命中不经此闭包。
            frameTrace?.onWidthMeasure()
            textDrawExperiment?.widthMeasured()
            measureSingleLine(textMeasurer, text, DanmakuHostState.BASE_FONT_SIZE, fontFamily, bold).size.width.toFloat()
        }
    }

    val frameSource = LocalDanmakuFrameSource.current
    LaunchedEffect(state, frameSource) {
        runDanmakuFrames(state, frameTrace, frameSource)
    }

    Canvas(
        modifier = modifier.fillMaxSize(),
        onDraw = {
            // 弹幕随窗口尺寸等比缩放（不调字号）。坐标系推演：
            // - scale(s) 把「预缩放空间 P」的坐标 c 映射到物理像素 c×s。要让 P 空间填满画布，P 的范围必须是
            //   [0, size.width/s] × [0, size.height/s]，故 hostWidth/Height(P) = size.{w,h}/s（**不是** /density）。
            // - s = hostHeightDp / 1080，hostHeightDp = size.height/density。代入得 hostHeight(P)=size.height/s
            //   =1080×density —— 与窗口大小无关的常量！纯尺寸 resize 下 P 空间高恒定 → 轨道数不变 → 不重排、
            //   不 rebook、缓存不失效，只有 s 平滑变。hostWidth(P)=1080×density×宽高比，只随窗口比例变。
            // - 字号：drawText 用 designFontSize.sp（=BASE×fontScale，自带 ×density），在 scale(s) 内再 ×s →
            //   最终物理字号 = BASE×fontScale×density×s。1080dp 窗口 s=1、density=1 时与历史完全一致（零回归）。
            //   fontScale（字号滑块）原封不动叠乘（正合「不调整字号」）。
            // - measuredWidth 用测量器返回的物理 px 宽（.sp 自带 density），恰为 P 空间宽（P×s=物理，文本物理宽
            //   =w_phys×s，故 P 宽=w_phys），与 hostWidth(P) 同口径 → 滚动弹幕入场 x=hostWidth 恰在右边缘。
            val densityValue = density.density
            val hostHeightDp = size.height / densityValue
            val s = if (hostHeightDp > 0f) hostHeightDp / DESIGN_HEIGHT_DP else 0f
            if (s <= 0f) return@Canvas
            // 临时帧探针：draw 开始前 reset 记忆收集器（**不**逐帧分配；探针关闭时 drawProbe 为 null，reset 被 null 短路）。
            // arrival = 进入 onDraw（含 setHostSize 等准备开销），start = 准备完成后、真正绘制前，end = 两段绘制之后。
            // 不新增独立计时器；探针关闭时以下全是 null 短路。
            val trace = frameTrace
            drawProbe?.reset()
            // 临时帧探针：回调检查点（默认关闭）——合法缩放已判定（s>0）、reset 之后、紧邻原 arrival 采样之前。
            // 这不是 onDraw 首条指令，而是原 prepare 边界（setHostSize 尚未执行）；只在会**追加 draw 行**的路径打点，
            // 故非法缩放提前 return 的分支不产生孤立点。plain 条件：关闭时不进入。
            if (trace != null && trace.checkpointsEnabled) {
                trace.recordCheckpoint(DanmakuCheckpointKind.DrawBeforePrepare)
            }
            val arrival = trace?.nowNanos()
            state.setHostSize(size.width / s, size.height / s, densityValue)
            val start = trace?.nowNanos()
            scale(s, s, Offset.Zero) {
                try {
                    textRenderer.beginFrame(this)
                    try {
                        val preparer = textRenderer as? DanmakuInitialWidthPreparer
                        if (preparer?.initialWidthPreparationEnabled == true &&
                            state.ownsWidthMeasurer(widthMeasurerOwner)) {
                            // The root authorizes only its standard resolver. Unknown/nested
                            // resolvers and selected font families keep the original path.
                            if (allowsIndependentInitialWidth(fontFamily, fontResolver, authorizedWidthResolver)) {
                                widthPreparation.prepare(state, widthMeasurerOwner, preparer,
                                    bold, densityValue, density.fontScale, layoutDirection)
                            }
                        }
                        drawDanmaku(state, textMeasurer, renderCache, fontFamily, bold, densityValue, s, drawProbe, textDrawExperiment, textRenderer)
                        // 提示横幅和普通弹幕共用相同文字路径；底板、时钟和轨道语义仍归Host。
                        drawNotice(state, textMeasurer, renderCache, fontFamily, bold, densityValue, textDrawExperiment, textRenderer)
                    } finally {
                        textRenderer.endFrame()
                        rendererProbe?.onFrame(textRenderer.diagnosticSnapshot())
                    }
                } catch (failure: Throwable) {
                    rendererProbe?.onFailure(failure)
                    throw failure
                }
            }
            val end = trace?.nowNanos()
            if (trace != null) {
                trace.recordDraw(
                    arrivalNanos = requireNotNull(arrival),
                    startNanos = requireNotNull(start),
                    endNanos = requireNotNull(end),
                    paused = state.isPaused,
                    motionPosMs = state.motionPosMs,
                    playbackSpeed = state.playbackSpeed,
                    danmakuSpeed = state.config.speed,
                    visibleCount = state.visibleDanmaku.size,
                    hostWidth = state.hostWidth,
                    hostHeight = state.hostHeight,
                    canvasWidth = size.width,
                    canvasHeight = size.height,
                    density = densityValue,
                    fontScale = state.config.fontScale,
                    strokeWidth = state.config.strokeWidth,
                    displayAreaRatio = state.config.displayAreaRatio,
                    globalOffsetMs = state.config.globalOffsetMs,
                    repEntryTimeMs = drawProbe?.entryTimeMs ?: 0L,
                    repTrack = drawProbe?.track ?: -1,
                    repXP = drawProbe?.xP ?: 0.0,
                    repXPhysical = drawProbe?.xPhysical ?: 0f,
                )
                // 临时帧探针：回调检查点（默认关闭）——紧接着 recordDraw 完成之后、关联刚追加的 draw 行。
                // plain 条件：关闭时不进入。不改绘制/几何顺序。
                if (trace.checkpointsEnabled) trace.recordCheckpoint(DanmakuCheckpointKind.DrawAfterRecord)
            }
        },
    )
}

// 弹幕渲染缓存（ADR-0033 §12）：ActiveDanmaku 跨帧复用规范化 displayText，结构化 style + 文本 key
// 跨帧复用 TextLayoutResult。字号/字体/粗体变化自然进入新 style，繁简变化使用 ActiveDanmaku 的另一份文本缓存。
// 容量上限仅为长时间播放/高弹幕量下防内存无界增长（AGENTS：新增上限需有依据+可观测）：超限整体 clear 一次
// 并打日志。整体 clear 而非 LRU——LRU 每次访问要维护顺序、增热路径开销；整体 clear 是 O(1) 罕见事件，热路径
// 零成本，代价仅是那一帧重建可见弹幕的 layout（等价一次「全部弹幕首帧」，极罕见触发）。
// 上限 20000：单个 TextLayoutResult 约 5KB，20000 条 ≈ 100MB 上界；覆盖绝大多数单集已显示文本×字号组合。
internal data class DanmakuLayoutStyle(
    val fontSizeBits: Int,
    val fontId: String?,
    val bold: Boolean,
    val paintColor: Color = Color.Unspecified,
    val drawStyle: DrawStyle = Fill,
)

internal class DanmakuLayoutCache<T>(
    private val maxEntries: Int,
    private val onMiss: () -> Unit = {},
    private val onCleared: () -> Unit = {},
) {
    private val entriesByStyle = HashMap<DanmakuLayoutStyle, HashMap<String, T>>()
    private var entryCount = 0

    fun getOrPut(style: DanmakuLayoutStyle, text: String, loader: () -> T): T {
        entriesByStyle[style]?.get(text)?.let { return it }
        if (entryCount >= maxEntries) {
            entriesByStyle.clear()
            entryCount = 0
            onCleared()
        }
        // 真实 loader 未命中（缓存命中已在上面 return）；临时帧探针据此记 layout_miss，不把命中当未命中。
        onMiss()
        val value = loader()
        entriesByStyle.getOrPut(style) { HashMap() }[text] = value
        entryCount++
        return value
    }
}

internal class DanmakuRenderCache(
    onLayoutMiss: () -> Unit = {},
    private val onLayoutClear: () -> Unit = {},
    private val logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
) {
    private val layoutCache = DanmakuLayoutCache<TextLayoutResult>(
        maxEntries = MAX_ENTRIES,
        onMiss = onLayoutMiss,
        onCleared = {
            onLayoutClear()
            logCacheCleared("layout")
        },
    )

    /**
     * [style] 是缓存键，其 paintColor 应为不透明色；透明度在绘制时传入，改透明度不换 layout、不重建图集。
     * [measureColor] 只用于首次测量时段落的初始画笔，使按当前透明度绘制时不需要再改一次段落颜色。
     */
    fun layout(
        measurer: TextMeasurer,
        displayText: String,
        style: DanmakuLayoutStyle,
        fontFamily: FontFamily?,
        measureColor: Color = style.paintColor,
    ): TextLayoutResult {
        return layoutCache.getOrPut(style, displayText) {
            measureSingleLine(
                measurer = measurer,
                text = displayText,
                fontSizePx = Float.fromBits(style.fontSizeBits),
                fontFamily = fontFamily,
                bold = style.bold,
                color = measureColor,
                drawStyle = style.drawStyle,
                // This cache owns mutable paragraphs for each paint variant. The
                // measurer LRU ignores paint-only inputs and could alias them again.
                skipCache = true,
            )
        }
    }

    fun layoutForPaint(
        measurer: TextMeasurer,
        displayText: String,
        style: DanmakuLayoutStyle,
        fontFamily: FontFamily?,
        color: Color,
        drawStyle: DrawStyle,
    ): TextLayoutResult =
        layout(measurer, displayText, style.copy(paintColor = color.copy(alpha = 1f), drawStyle = drawStyle), fontFamily, color)

    private fun logCacheCleared(which: String) {
        // 可观测：正常单集播放几乎不触发；频繁出现说明弹幕文本/字号组合超预期，可上调 MAX_ENTRIES。
        logger.warn(
            tag = "DanmakuHost",
            message = "Render cache '$which' reached $MAX_ENTRIES entries, cleared to bound memory.",
        )
    }

    private companion object {
        const val MAX_ENTRIES = 20000
    }
}

/**
 * 临时帧探针：一帧内**首条正在绘制的滚动弹幕**的匿名代表位置，由 [drawDanmaku] 在原绘制遍历中就地写入。
 * 只含数字（入场时间/轨道/P 空间 x/物理 x），不含任何文本/id/来源。由 [DanmakuHost] 按 frameTrace **记忆一个**
 * （探针关闭时为 null），**不**逐帧分配；每帧 draw 前 [reset]，故无滚动弹幕绘制时读回默认 0/-1/0/0（与逐帧新建同义）。
 */
internal class RollingDrawProbe {
    var captured = false
    var entryTimeMs = 0L
    var track = -1
    var xP = 0.0
    var xPhysical = 0f

    /** 每帧 draw 开始前清为「未捕获」与默认代表值；供原绘制遍历写本帧首条滚动弹幕的匿名位置。 */
    fun reset() {
        captured = false
        entryTimeMs = 0L
        track = -1
        xP = 0.0
        xPhysical = 0f
    }
}

internal fun DrawScope.drawDanmaku(
    state: DanmakuHostState,
    textMeasurer: TextMeasurer,
    cache: DanmakuRenderCache,
    fontFamily: FontFamily?,
    bold: Boolean,
    density: Float,
    // 临时帧探针参数：scaleFactor = 当前 P→物理 缩放（s），probe = 按 frameTrace 记忆的首条滚动弹幕匿名代表位置
    // 收集器（关闭时为 null，不逐帧分配）。
    scaleFactor: Float,
    probe: RollingDrawProbe?,
    experiment: DanmakuTextDrawExperiment? = null,
    renderer: DanmakuTextRenderer = ComposeDanmakuTextRenderer,
) {
    val config = state.config
    // 消费当前模式的运动时钟（[DanmakuHostState.motionPosMs]）：与 tick 的发射/过期同源。精确模式为亚毫秒
    // Double；legacy 模式为整毫秒 Long 转 Double（几何在 rollingTravelPx 内走 Float 分支）。
    val currentMs = state.motionPosMs
    // hostWidth/designHeight 来自状态机的设计坐标系（设计 dp），displayHeightPx 亦为设计 dp。
    val hostWidth = state.hostWidth
    val displayHeight = state.displayHeightPx()
    // 文本在 P 空间的高度（用于 y 裁剪）= BASE×fontScale×density：drawText 用 .sp 测得物理高
    // BASE×fontScale×density，在 scale(s) 内该物理高即其 P 空间占位，故与 trackHeight/displayHeight
    // 同为 P 空间「×density」口径。漏 ×density 会低估文本高、y 裁剪偏松（HiDPI 下略微放行越界行）。
    val textHeightP = DanmakuHostState.BASE_FONT_SIZE * config.fontScale * density
    // 传给 layout 缓存的字号仍是设计 .sp 值（BASE×fontScale），drawText 自带 ×density、不在此处预乘。
    val designFontSize = DanmakuHostState.BASE_FONT_SIZE * config.fontScale
    val layoutStyle = DanmakuLayoutStyle(
        fontSizeBits = designFontSize.toRawBits(),
        fontId = config.fontId,
        bold = bold,
    )
    val trackHeight = state.trackHeightPx()
    val pxPerSec = state.rollingPxPerSec()
    val highContrast = config.highContrastBackdrop
    val effectiveOpacity = if (highContrast) {
        maxOf(config.opacity, DanmakuConfig.HIGH_CONTRAST_MIN_OPACITY)
    } else {
        config.opacity
    }
    val effectiveStrokeWidth = if (highContrast) {
        maxOf(config.strokeWidth, DanmakuConfig.HIGH_CONTRAST_MIN_STROKE_WIDTH)
    } else {
        config.strokeWidth
    }
    // 描边 ×density 走设计→物理与字高同口径，后被 scale(s) 随窗口缩放：跨 DPI 与跨窗口描边/字号比例恒定。
    // 描边宽度、颜色与其 layout 样式只取决于本帧配置和 density，在遍历外构造一次，缓存键与逐条构造时相等。
    val outlineStroke = if (effectiveStrokeWidth > 0f) Stroke(width = effectiveStrokeWidth * density) else null
    val outlineColor = Color.Black.copy(alpha = effectiveOpacity)
    // 键用不透明黑；透明度只在绘制时随 outlineColor 传入。
    val outlineStyle = outlineStroke?.let { layoutStyle.copy(paintColor = Color.Black, drawStyle = it) }
    val highContrastBackingColor = PlayerHudScrimColor
    val highContrastRefBg = highContrastBackingColor.compositeOver(Color.White)
    val highContrastPadH = HIGH_CONTRAST_PADDING_H * density
    val highContrastPadV = HIGH_CONTRAST_PADDING_V * density
    val highContrastCorner = CornerRadius(HIGH_CONTRAST_CORNER * density)

    // tick 与 draw 由同一帧时钟/快照线程串行执行，draw 内不修改列表；直接按索引读取，避免每帧复制全部引用。
    state.forEachVisibleDanmaku { active ->
        val danmaku = active.danmaku
        val displayText = active.displayText(config.convertToSimplified)
        val measuredWidth = state.measuredWidth(active)

        val x: Float
        val y: Float
        when (danmaku.location) {
            DanmakuLocation.ROLLING -> {
                val elapsedMs = currentMs - active.entryTimeMs
                if (elapsedMs < 0) return@forEachVisibleDanmaku // 偏移把入场推到未来：本帧尚未该出现
                // 与 tick 过期回收共用同一几何函数（rollingTravelPx），绘制位置与回收边界不因取整分叉。
                x = hostWidth - state.rollingTravelPx(active.entryTimeMs, currentMs, pxPerSec)
                y = active.track * trackHeight
            }
            DanmakuLocation.TOP -> {
                // 固定弹幕只在可见区间 [entry, entry+dwell) 内绘制：发射含 EMIT_LOOK_AHEAD_MS 前视，固定弹幕可在
                // entry 前 ~50ms 即被投入可见集合，若不过此门限会提前显示、尾端相邻项短暂重叠。与状态机的过期/
                // 轨道占用共用同一寿命 helper（DanmakuHostState.isFixedDanmakuVisible），两侧判据不分叉。
                if (!state.isFixedDanmakuVisible(active.entryTimeMs, currentMs)) return@forEachVisibleDanmaku
                x = (hostWidth - measuredWidth) / 2f
                y = active.track * trackHeight
            }
            DanmakuLocation.BOTTOM -> {
                if (!state.isFixedDanmakuVisible(active.entryTimeMs, currentMs)) return@forEachVisibleDanmaku
                x = (hostWidth - measuredWidth) / 2f
                y = displayHeight - (active.track + 1) * trackHeight
            }
        }

        // 横向裁剪只跳过完全离屏的；不再因偏小估算提前裁掉尾巴。
        if (x > hostWidth || x + measuredWidth < 0f) return@forEachVisibleDanmaku
        if (y < 0f || y + textHeightP > displayHeight) return@forEachVisibleDanmaku

        // 临时帧探针：在原绘制遍历中就地捕获首条**确会被绘制**的滚动弹幕匿名代表位置（不入 CSV 的文本/id/来源）。
        // probe 为按 frameTrace 记忆的收集器（探针关闭时为 null）；不复制、不二次遍历可见集合，关闭时只有一次 null 检查。
        if (experiment?.drawText != false && probe != null && !probe.captured && danmaku.location == DanmakuLocation.ROLLING) {
            probe.captured = true
            probe.entryTimeMs = active.entryTimeMs
            probe.track = active.track
            probe.xP = x.toDouble()
            probe.xPhysical = x * scaleFactor
        }

        val rawTextColor = if (config.enableColor) {
            Color(danmaku.color or 0xFF000000.toInt())
        } else {
            Color.White
        }
        val textColor = if (highContrast) {
            readableColorOnBackground(rawTextColor, highContrastRefBg)
        } else {
            rawTextColor
        }

        experiment?.regularRun()
        experiment?.layoutRequested(outline = false)
        val fillColor = textColor.copy(alpha = effectiveOpacity)
        val layout = cache.layoutForPaint(
            textMeasurer,
            displayText,
            layoutStyle,
            fontFamily,
            fillColor,
            Fill,
        )
        val topLeft = Offset(x, y)

        if (highContrast && experiment?.drawText != false) {
            drawRoundRect(
                color = highContrastBackingColor,
                topLeft = Offset(x - highContrastPadH, y - highContrastPadV),
                size = Size(
                    width = layout.size.width + highContrastPadH * 2f,
                    height = layout.size.height + highContrastPadV * 2f,
                ),
                cornerRadius = highContrastCorner,
            )
        }

        if (outlineStroke != null && outlineStyle != null) {
            experiment?.layoutRequested(outline = true)
            val outline = cache.layout(textMeasurer, displayText, outlineStyle, fontFamily, outlineColor)
            // 描边在下、正文在上，同一位置交给 renderer 一次提交（atlas 合成单次绘制）。
            if (experiment?.drawText != false) renderer.drawOutlined(this, outline, outlineColor, outlineStroke, layout, fillColor, topLeft)
            experiment?.textPass(outline = true)
        } else if (experiment?.drawText != false) {
            renderer.draw(this, layout, fillColor, topLeft, Fill)
        }
        experiment?.textPass(outline = false)
    }
}

internal inline fun DanmakuHostState.forEachVisibleDanmaku(block: (ActiveDanmaku) -> Unit) {
    for (index in 0 until visibleDanmaku.size) {
        block(visibleDanmaku[index])
    }
}

// 「已装载 N 条弹幕」提示横幅：匹配成功后显示的特殊样式提示弹幕（需求）。
// 载入/滚动时机与普通弹幕一致（受当前模式弹幕时钟 DanmakuHostState.motionPosMs 驱动、暂停/加载时冻结），但入场时间明显领先
// 于最早一条弹幕（见 DanmakuHostState.showNotice），并同样从右边缘滑入、恒定像素速度左移。
// 与普通弹幕的区别：不入轨道、不受屏蔽词/密度/类型开关影响，样式为「半透明圆角底 + 高亮描边文本、字号略大」。
// 绘制在与弹幕同一 scale(s) 设计坐标系内，随窗口等比缩放；水平位移用 rollingPxPerSec 与弹幕同速。
internal fun DrawScope.drawNotice(
    state: DanmakuHostState,
    textMeasurer: TextMeasurer,
    cache: DanmakuRenderCache,
    fontFamily: FontFamily?,
    bold: Boolean,
    density: Float,
    experiment: DanmakuTextDrawExperiment? = null,
    renderer: DanmakuTextRenderer = ComposeDanmakuTextRenderer,
) {
    val text = state.notice ?: return
    if (state.hostWidth <= 0f) return

    // 尚未到入场时间（弹幕时钟未追上领先后的入场点）：本帧不出现，避免 pop-in。
    val elapsedMs = state.motionPosMs - state.noticeEntryTimeMs
    if (elapsedMs < 0) return

    // 提示字号略大于基准弹幕（见 NOTICE_FONT_SCALE），使其在一众滚动弹幕中更醒目；仍用设计 .sp（自带 ×density），
    // 在 scale(s) 内随窗口缩放，与弹幕同口径。字号系数与状态机过期判定 noticeMeasuredWidth 共用同一常量。
    val designFontSize = DanmakuHostState.BASE_FONT_SIZE * DanmakuHostState.NOTICE_FONT_SCALE
    val noticeStyle = DanmakuLayoutStyle(designFontSize.toRawBits(), state.config.fontId, bold)
    experiment?.noticeRun()
    experiment?.layoutRequested(outline = false)
    val layout = cache.layoutForPaint(
        measurer = textMeasurer,
        displayText = text,
        style = noticeStyle,
        fontFamily = fontFamily,
        color = NOTICE_TEXT_COLOR,
        drawStyle = Fill,
    )
    val textWidth = layout.size.width.toFloat()
    val textHeight = layout.size.height.toFloat()

    // 内边距（设计 dp，×density 与文本物理口径一致）。圆角底板尺寸 = 文本 + 左右/上下内边距。
    val padH = NOTICE_PADDING_H * density
    val padV = NOTICE_PADDING_V * density
    val bgWidth = textWidth + padH * 2f
    val bgHeight = textHeight + padV * 2f

    // 与滚动弹幕一致：入场瞬间左边缘在右边缘（hostWidth），随弹幕时钟以 rollingPxPerSec 匀速左移。
    // 位移走与普通滚动弹幕/过期回收共用的 rollingTravelPx（精确时钟口径一致）。
    val travelled = state.rollingTravelPx(state.noticeEntryTimeMs, state.motionPosMs, state.rollingPxPerSec())
    val bgLeft = state.hostWidth - travelled
    // 顶部一段边距（设计 dp，×density），使其位于最上方、领先且醒目；不占轨道，允许与首行弹幕短暂交叠。
    val bgTop = NOTICE_TOP_MARGIN * density
    val corner = CornerRadius(NOTICE_CORNER * density)

    // 半透明深色圆角底板（区别于普通弹幕的无底板样式）。
    drawRoundRect(
        color = Color.Black.copy(alpha = NOTICE_BG_ALPHA),
        topLeft = Offset(bgLeft, bgTop),
        size = Size(bgWidth, bgHeight),
        cornerRadius = corner,
    )
    experiment?.noticeBackground()

    val textTopLeft = Offset(bgLeft + padH, bgTop + padV)
    val stroke = Stroke(width = NOTICE_STROKE * density)
    experiment?.layoutRequested(outline = true)
    val outline = cache.layoutForPaint(textMeasurer, text, noticeStyle, fontFamily, Color.Black, stroke)
    // 描边 + 高亮填充：与普通弹幕相同的描边范式，颜色用主题高亮青色使提示区别于白色弹幕正文。
    if (experiment?.drawText != false) renderer.drawOutlined(this, outline, Color.Black, stroke, layout, NOTICE_TEXT_COLOR, textTopLeft)
    experiment?.textPass(outline = true)
    experiment?.textPass(outline = false)
}

// 提示横幅样式常量（设计坐标系，×density 后与文本物理口径一致；随 scale(s) 整体缩放）。
// 均为一次性 UI 提示的呈现参数（非播放/加载链路阈值），不属「无依据兜底」。字号系数 NOTICE_FONT_SCALE 定义在
// DanmakuHostState（过期判定需同口径实测宽度），此处渲染共用之。
private const val NOTICE_PADDING_H = 16f
private const val NOTICE_PADDING_V = 8f
private const val NOTICE_TOP_MARGIN = 24f
private const val NOTICE_CORNER = 8f
private const val NOTICE_STROKE = 3f
private const val NOTICE_BG_ALPHA = 0.74f
private val NOTICE_TEXT_COLOR = Color(0xFF64E9FF)

private const val HIGH_CONTRAST_PADDING_H = 6f
private const val HIGH_CONTRAST_PADDING_V = 2f
private const val HIGH_CONTRAST_CORNER = 6f

// 单行不换行测量：用极大宽度约束 + 不软换行，让弹幕进场时也保持一行（修复「先多行后变一行」）。
// fontFamily 为 null 时走平台默认（FontFamily.Default，与历史行为一致）；bold 开启时 fontWeight=Bold
// （单 face 字体由平台合成伪粗）。字体/粗体变更：DanmakuHostState.updateConfig 清宽度缓存，DanmakuHost 的
// LaunchedEffect(key 含 fontFamily/bold) 以**新字形闭包**重注入 widthMeasurer 并按幸存原轨道重登记占用；
// renderCache 的 layout key 含 fontId/bold，保证测量口径与绘制字形一致（不重排、不换轨）。
internal fun measureSingleLine(
    measurer: TextMeasurer,
    text: String,
    fontSizePx: Float,
    fontFamily: FontFamily?,
    bold: Boolean,
    color: Color = Color.Unspecified,
    drawStyle: DrawStyle? = null,
    skipCache: Boolean = false,
): TextLayoutResult =
    measurer.measure(
        text = text,
        style = TextStyle(
            fontSize = fontSizePx.sp,
            fontFamily = fontFamily ?: FontFamily.Default,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            color = color,
            drawStyle = drawStyle,
        ),
        softWrap = false,
        maxLines = 1,
        constraints = Constraints(maxWidth = Int.MAX_VALUE, maxHeight = Int.MAX_VALUE),
        skipCache = skipCache,
    )

// 设计参考高度（dp）：scale = hostHeightDp / 此值。1080dp 窗口 → s=1 → density=1 时与历史完全一致；
// 窗口更小弹幕按比例更小、更大更大。状态机几何跑在此设计高度坐标系，onDraw 用 scale 映射回物理 px。
private const val DESIGN_HEIGHT_DP = 1080f

internal fun Danmaku.displayText(convertToSimplified: Boolean = false): String {
    val raw = richContent.takeIf { it.isNotEmpty() }
        ?.joinToString(separator = "") { span ->
            when (span) {
                is DanmakuSpan.Text -> span.content
                is DanmakuSpan.StyledRun -> span.content
                is DanmakuSpan.Emoji -> ""
            }
        }
        ?: text
    return if (convertToSimplified) TraditionalToSimplified.convert(raw) else raw
}
