package me.paxton.yanamix.danmaku.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSpan
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified

@Composable
fun DanmakuHost(
    state: DanmakuHostState,
    modifier: Modifier = Modifier,
) {
    if (!state.config.enabled) return

    val textMeasurer = rememberTextMeasurer()

    // 注入「按 BASE_FONT_SIZE 实测、不换行」的宽度测量器，供状态机推导几何与过期边界。
    LaunchedEffect(textMeasurer) {
        state.setWidthMeasurer { text ->
            measureSingleLine(textMeasurer, text, DanmakuHostState.BASE_FONT_SIZE).size.width.toFloat()
        }
    }

    LaunchedEffect(state) {
        while (true) {
            withFrameNanos { frameTimeNanos ->
                state.tick(frameTimeNanos)
            }
        }
    }

    Canvas(
        modifier = modifier.fillMaxSize(),
        onDraw = {
            state.setHostSize(size.width, size.height)
            drawDanmaku(state, textMeasurer)
        },
    )
}

private fun DrawScope.drawDanmaku(state: DanmakuHostState, textMeasurer: TextMeasurer) {
    val config = state.config
    val currentMs = state.estimatedPositionMs
    val hostWidth = size.width
    val displayHeight = state.displayHeightPx()
    val scaledFontSize = DanmakuHostState.BASE_FONT_SIZE * config.fontScale
    val trackHeight = state.trackHeightPx()
    val pxPerSec = state.rollingPxPerSec()

    // 快照避免迭代中并发修改（tick 在另一回调里增删 visibleDanmaku）。
    val snapshot = state.visibleDanmaku.toList()
    for (active in snapshot) {
        val danmaku = active.danmaku
        val measuredWidth = state.measuredWidth(danmaku)

        val x: Float
        val y: Float
        when (danmaku.location) {
            DanmakuLocation.ROLLING -> {
                val elapsedMs = currentMs - active.entryTimeMs
                if (elapsedMs < 0) continue // 偏移把入场推到未来：本帧尚未该出现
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
        if (x > hostWidth || x + measuredWidth < 0f) continue
        if (y < 0f || y + scaledFontSize > displayHeight) continue

        val textColor = if (config.enableColor) {
            Color(danmaku.color or 0xFF000000.toInt())
        } else {
            Color.White
        }

        val layout = measureSingleLine(textMeasurer, danmaku.displayText(config.convertToSimplified), scaledFontSize)
        val topLeft = Offset(x, y)

        // 先描边后填充：strokeWidth>0 时用黑色 stroke 包边（描边粗细可调），再绘彩色填充文本。
        if (config.strokeWidth > 0f) {
            drawText(
                textLayoutResult = layout,
                color = Color.Black.copy(alpha = config.opacity),
                topLeft = topLeft,
                drawStyle = Stroke(width = config.strokeWidth),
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

// 单行不换行测量：用极大宽度约束 + 不软换行，让弹幕进场时也保持一行（修复「先多行后变一行」）。
private fun measureSingleLine(measurer: TextMeasurer, text: String, fontSizePx: Float): TextLayoutResult =
    measurer.measure(
        text = text,
        style = TextStyle(fontSize = fontSizePx.sp),
        softWrap = false,
        maxLines = 1,
        constraints = Constraints(maxWidth = Int.MAX_VALUE, maxHeight = Int.MAX_VALUE),
    )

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
