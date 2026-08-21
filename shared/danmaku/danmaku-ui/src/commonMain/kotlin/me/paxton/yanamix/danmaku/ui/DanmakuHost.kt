package me.paxton.yanamix.danmaku.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSpan
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified

@Composable
fun DanmakuHost(
    state: DanmakuHostState,
    // 选中字体（null=平台默认）与粗体开关（ADR-0035）。变更影响字形宽度→属布局变更，需重测/重排，
    // 由调用方经 config.fontId/bold 触发 updateConfig 的 layoutAffecting 分支处理；此处仅透传到测量与绘制。
    fontFamily: FontFamily? = null,
    bold: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (!state.config.enabled) return

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    // 屏蔽词谓词由上层（feature/player）经 LaunchedEffect(blocklist) → state.setBlockPredicate(...) 直接注入到
    // state（不走本 composable 参数）：setBlockPredicate 是普通函数、非 composable，可在 LaunchedEffect 内调用；
    // 且 blocklist 是 collectAsState，在父组合作用域直接读取订阅更可靠（见 ADR-0036 §2 修订）。
    // 渲染缓存随播放会话存活（remember），跨帧复用 TextLayoutResult。ActiveDanmaku 自身缓存规范化
    // displayText；layout 使用结构化 style + 稳定文本两级 key，缓存命中路径不再为每条弹幕拼接临时 String key。
    // TextMeasurer 封装了 density、font resolver 与 layout direction；任一环境变化都必须开启新的布局缓存世代，
    // 否则绘制会复用旧像素布局，而状态机宽度测量已按新 measurer 清缓存，造成运动几何与字形边界不一致。
    val renderCache = remember(textMeasurer, fontFamily, bold) { DanmakuRenderCache() }

    // 注入「按 BASE_FONT_SIZE 实测、不换行、带选中字体与粗体」的宽度测量器，供状态机推导几何与过期边界。
    // key 含 fontFamily/bold：字体或粗体变更时重建测量器闭包，使后续 baseWidth 重测用新字形。
    // measureSingleLine 用 BASE_FONT_SIZE.sp 测，.sp 自带 ×density → 返回物理 px 宽度；状态机的预缩放坐标系 P
    // 的一个单位 = 缩放前 1 物理 px（scale(s) 才映射到最终物理），故 measuredWidth 直接用物理 px 宽即与 P 空间
    // 的 hostWidth(=size.width/s) 同口径，不再 ÷density。
    LaunchedEffect(textMeasurer, fontFamily, bold) {
        state.setWidthMeasurer { text ->
            measureSingleLine(textMeasurer, text, DanmakuHostState.BASE_FONT_SIZE, fontFamily, bold).size.width.toFloat()
        }
    }

    LaunchedEffect(state) {
        while (true) {
            withFrameNanos { frameTimeNanos ->
                // 提示横幅与普通弹幕同受弹幕时钟驱动、同在 tick 内推进与过期（暂停/加载时一并冻结），
                // 故无需独立时钟：入场时机领先最早弹幕、滚出左边缘后回收，见 DanmakuHostState.expireNotice。
                state.tick(frameTimeNanos)
            }
        }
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
            state.setHostSize(size.width / s, size.height / s, densityValue)
            scale(s, s, Offset.Zero) {
                drawDanmaku(state, textMeasurer, renderCache, fontFamily, bold, densityValue)
                // 「已装载 N 条弹幕」提示横幅：与弹幕同一 scale(s) 设计坐标系绘制，随窗口等比缩放。
                // 特殊样式（半透明圆角底 + 高亮描边文本，非普通弹幕样式），随弹幕时钟从右边缘滑入、领先最早弹幕、
                // 不占轨道、不受屏蔽/密度影响。
                drawNotice(state, textMeasurer, renderCache, fontFamily, bold, densityValue)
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
)

internal class DanmakuLayoutCache<T>(
    private val maxEntries: Int,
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
        val value = loader()
        entriesByStyle.getOrPut(style) { HashMap() }[text] = value
        entryCount++
        return value
    }
}

internal class DanmakuRenderCache {
    private val layoutCache = DanmakuLayoutCache<TextLayoutResult>(MAX_ENTRIES) {
        logCacheCleared("layout")
    }

    fun layout(
        measurer: TextMeasurer,
        displayText: String,
        style: DanmakuLayoutStyle,
        fontFamily: FontFamily?,
    ): TextLayoutResult {
        return layoutCache.getOrPut(style, displayText) {
            measureSingleLine(
                measurer = measurer,
                text = displayText,
                fontSizePx = Float.fromBits(style.fontSizeBits),
                fontFamily = fontFamily,
                bold = style.bold,
            )
        }
    }

    private fun logCacheCleared(which: String) {
        // 可观测：正常单集播放几乎不触发；频繁出现说明弹幕文本/字号组合超预期，可上调 MAX_ENTRIES。
        println("[Yanamix danmaku] render cache '$which' reached $MAX_ENTRIES entries, cleared to bound memory.")
    }

    private companion object {
        const val MAX_ENTRIES = 20000
    }
}

private fun DrawScope.drawDanmaku(
    state: DanmakuHostState,
    textMeasurer: TextMeasurer,
    cache: DanmakuRenderCache,
    fontFamily: FontFamily?,
    bold: Boolean,
    density: Float,
) {
    val config = state.config
    val currentMs = state.estimatedPositionFractionalMs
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

    // tick 与 draw 由同一帧时钟/快照线程串行执行，draw 内不修改列表；直接按索引读取，避免每帧复制全部引用。
    state.forEachVisibleDanmaku { active ->
        val danmaku = active.danmaku
        val displayText = active.displayText(config.convertToSimplified)
        val measuredWidth = state.measuredWidth(active)

        val x: Float
        val y: Float
        when (danmaku.location) {
            DanmakuLocation.ROLLING -> {
                val elapsedMs = (currentMs - active.entryTimeMs.toDouble()).toFloat()
                if (elapsedMs < 0) return@forEachVisibleDanmaku // 偏移把入场推到未来：本帧尚未该出现
                val travelled = pxPerSec * elapsedMs / 1000f
                x = hostWidth - travelled
                y = active.track * trackHeight
            }
            DanmakuLocation.TOP -> {
                x = (hostWidth - measuredWidth) / 2f
                y = active.track * trackHeight
            }
            DanmakuLocation.BOTTOM -> {
                x = (hostWidth - measuredWidth) / 2f
                y = displayHeight - (active.track + 1) * trackHeight
            }
        }

        // 横向裁剪只跳过完全离屏的；不再因偏小估算提前裁掉尾巴。
        if (x > hostWidth || x + measuredWidth < 0f) return@forEachVisibleDanmaku
        if (y < 0f || y + textHeightP > displayHeight) return@forEachVisibleDanmaku

        val textColor = if (config.enableColor) {
            Color(danmaku.color or 0xFF000000.toInt())
        } else {
            Color.White
        }

        val layout = cache.layout(
            textMeasurer,
            displayText,
            layoutStyle,
            fontFamily,
        )
        val topLeft = Offset(x, y)

        // 描边 ×density 走设计→物理与字高同口径，后被 scale(s) 随窗口缩放：跨 DPI 与跨窗口描边/字号比例恒定。
        if (config.strokeWidth > 0f) {
            drawText(
                textLayoutResult = layout,
                color = Color.Black.copy(alpha = config.opacity),
                topLeft = topLeft,
                drawStyle = Stroke(width = config.strokeWidth * density),
            )
        }
        drawText(
            textLayoutResult = layout,
            color = textColor.copy(alpha = config.opacity),
            topLeft = topLeft,
            drawStyle = Fill,
        )
    }
}

internal inline fun DanmakuHostState.forEachVisibleDanmaku(block: (ActiveDanmaku) -> Unit) {
    for (index in 0 until visibleDanmaku.size) {
        block(visibleDanmaku[index])
    }
}

// 「已装载 N 条弹幕」提示横幅：匹配成功后显示的特殊样式提示弹幕（需求）。
// 载入/滚动时机与普通弹幕一致（受弹幕时钟 estimatedPositionMs 驱动、暂停/加载时冻结），但入场时间明显领先
// 于最早一条弹幕（见 DanmakuHostState.showNotice），并同样从右边缘滑入、恒定像素速度左移。
// 与普通弹幕的区别：不入轨道、不受屏蔽词/密度/类型开关影响，样式为「半透明圆角底 + 高亮描边文本、字号略大」。
// 绘制在与弹幕同一 scale(s) 设计坐标系内，随窗口等比缩放；水平位移用 rollingPxPerSec 与弹幕同速。
private fun DrawScope.drawNotice(
    state: DanmakuHostState,
    textMeasurer: TextMeasurer,
    cache: DanmakuRenderCache,
    fontFamily: FontFamily?,
    bold: Boolean,
    density: Float,
) {
    val text = state.notice ?: return
    if (state.hostWidth <= 0f) return

    // 尚未到入场时间（弹幕时钟未追上领先后的入场点）：本帧不出现，避免 pop-in。
    val elapsedMs = (state.estimatedPositionFractionalMs - state.noticeEntryTimeMs.toDouble()).toFloat()
    if (elapsedMs < 0) return

    // 提示字号略大于基准弹幕（见 NOTICE_FONT_SCALE），使其在一众滚动弹幕中更醒目；仍用设计 .sp（自带 ×density），
    // 在 scale(s) 内随窗口缩放，与弹幕同口径。字号系数与状态机过期判定 noticeMeasuredWidth 共用同一常量。
    val designFontSize = DanmakuHostState.BASE_FONT_SIZE * DanmakuHostState.NOTICE_FONT_SCALE
    val layout = cache.layout(
        measurer = textMeasurer,
        displayText = text,
        style = DanmakuLayoutStyle(
            fontSizeBits = designFontSize.toRawBits(),
            fontId = state.config.fontId,
            bold = bold,
        ),
        fontFamily = fontFamily,
    )
    val textWidth = layout.size.width.toFloat()
    val textHeight = layout.size.height.toFloat()

    // 内边距（设计 dp，×density 与文本物理口径一致）。圆角底板尺寸 = 文本 + 左右/上下内边距。
    val padH = NOTICE_PADDING_H * density
    val padV = NOTICE_PADDING_V * density
    val bgWidth = textWidth + padH * 2f
    val bgHeight = textHeight + padV * 2f

    // 与滚动弹幕一致：入场瞬间左边缘在右边缘（hostWidth），随弹幕时钟以 rollingPxPerSec 匀速左移。
    val travelled = state.rollingPxPerSec() * elapsedMs / 1000f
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

    val textTopLeft = Offset(bgLeft + padH, bgTop + padV)
    // 描边 + 高亮填充：与普通弹幕相同的描边范式，颜色用主题高亮青色使提示区别于白色弹幕正文。
    drawText(
        textLayoutResult = layout,
        color = Color.Black,
        topLeft = textTopLeft,
        drawStyle = Stroke(width = NOTICE_STROKE * density),
    )
    drawText(
        textLayoutResult = layout,
        color = NOTICE_TEXT_COLOR,
        topLeft = textTopLeft,
        drawStyle = Fill,
    )
}

// 提示横幅样式常量（设计坐标系，×density 后与文本物理口径一致；随 scale(s) 整体缩放）。
// 均为一次性 UI 提示的呈现参数（非播放/加载链路阈值），不属「无依据兜底」。字号系数 NOTICE_FONT_SCALE 定义在
// DanmakuHostState（过期判定需同口径实测宽度），此处渲染共用之。
private const val NOTICE_PADDING_H = 16f
private const val NOTICE_PADDING_V = 8f
private const val NOTICE_TOP_MARGIN = 24f
private const val NOTICE_CORNER = 8f
private const val NOTICE_STROKE = 3f
private const val NOTICE_BG_ALPHA = 0.55f
private val NOTICE_TEXT_COLOR = Color(0xFF64E9FF)

// 单行不换行测量：用极大宽度约束 + 不软换行，让弹幕进场时也保持一行（修复「先多行后变一行」）。
// fontFamily 为 null 时走平台默认（FontFamily.Default，与历史行为一致）；bold 开启时 fontWeight=Bold
// （单 face 字体由平台合成伪粗）。字体/粗体变更经 DanmakuHostState.updateConfig 的 layoutAffecting 分支
// 触发重排，并经 renderCache 的 fontKey 区分缓存，保证宽度与绘制一致。
private fun measureSingleLine(
    measurer: TextMeasurer,
    text: String,
    fontSizePx: Float,
    fontFamily: FontFamily?,
    bold: Boolean,
): TextLayoutResult =
    measurer.measure(
        text = text,
        style = TextStyle(
            fontSize = fontSizePx.sp,
            fontFamily = fontFamily ?: FontFamily.Default,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        ),
        softWrap = false,
        maxLines = 1,
        constraints = Constraints(maxWidth = Int.MAX_VALUE, maxHeight = Int.MAX_VALUE),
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
