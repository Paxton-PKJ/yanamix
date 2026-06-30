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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSpan

@Composable
fun DanmakuHost(
    state: DanmakuHostState,
    modifier: Modifier = Modifier,
) {
    if (!state.config.enabled) return

    val textMeasurer = rememberTextMeasurer()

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
    val hostHeight = size.height
    val displayHeight = hostHeight * config.displayAreaRatio
    val scaledFontSize = DanmakuHostState.BASE_FONT_SIZE * config.fontScale
    val trackHeight = scaledFontSize + DanmakuHostState.TRACK_GAP

    for (active in state.visibleDanmaku) {
        val danmaku = active.danmaku
        val elapsed = currentMs - active.entryTimeMs
        val progress = (elapsed.toFloat() / active.durationMs).coerceIn(0f, 1f)

        val x: Float
        val y: Float

        when (danmaku.location) {
            DanmakuLocation.ROLLING -> {
                x = hostWidth - progress * (hostWidth + active.textWidth)
                y = active.track * trackHeight
            }
            DanmakuLocation.TOP -> {
                x = (hostWidth - active.textWidth) / 2f
                y = active.track * trackHeight
            }
            DanmakuLocation.BOTTOM -> {
                x = (hostWidth - active.textWidth) / 2f
                y = displayHeight - (active.track + 1) * trackHeight
            }
        }

        if (x > hostWidth || x + active.textWidth < 0) continue
        if (y < 0 || y > displayHeight) continue

        // 消费 richContent：Text / StyledRun 拼接直绘（Unicode emoji 字符自然渲染）；
        // DanmakuSpan.Emoji 图片渲染暂未实现（无 emoji 图片源，见弹幕 D7 follow-up），其 id 不计入文本。
        val displayText = danmaku.richContent.takeIf { it.isNotEmpty() }
            ?.joinToString(separator = "") { span ->
                when (span) {
                    is DanmakuSpan.Text -> span.content
                    is DanmakuSpan.StyledRun -> span.content
                    is DanmakuSpan.Emoji -> ""
                }
            }
            ?: danmaku.text

        val textColor = if (config.enableColor) {
            Color(danmaku.color or 0xFF000000.toInt())
        } else {
            Color.White
        }

        val style = TextStyle(
            fontSize = scaledFontSize.sp,
            color = textColor.copy(alpha = config.opacity),
            shadow = Shadow(
                color = Color.Black.copy(alpha = config.opacity * 0.8f),
                offset = Offset(1f, 1f),
                blurRadius = 2f,
            ),
        )

        drawText(
            textMeasurer = textMeasurer,
            text = displayText,
            style = style,
            topLeft = Offset(x, y),
        )
    }
}
