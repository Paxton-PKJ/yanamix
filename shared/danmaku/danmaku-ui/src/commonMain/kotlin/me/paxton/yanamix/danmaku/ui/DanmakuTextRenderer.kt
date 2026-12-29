package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText

/** Owns only final text drawing; layout, motion and visibility stay with the Host. */
internal interface DanmakuTextRenderer {
    fun beginFrame(scope: DrawScope) = Unit
    fun draw(scope: DrawScope, layout: TextLayoutResult, color: Color, topLeft: Offset, style: DrawStyle)
    /** Outline under fill at one position; a renderer may submit both passes as one draw. */
    fun drawOutlined(scope: DrawScope, outline: TextLayoutResult, outlineColor: Color, outlineStyle: DrawStyle,
        fill: TextLayoutResult, fillColor: Color, topLeft: Offset) {
        draw(scope, outline, outlineColor, topLeft, outlineStyle)
        draw(scope, fill, fillColor, topLeft, Fill)
    }
    fun endFrame() = Unit
    fun close() = Unit
    fun diagnosticSnapshot() = DanmakuTextRendererFrame("compose", 0L, 0L, 0L, 0, 0, 0L)
}

internal object ComposeDanmakuTextRenderer : DanmakuTextRenderer {
    override fun draw(scope: DrawScope, layout: TextLayoutResult, color: Color, topLeft: Offset, style: DrawStyle) {
        scope.drawText(layout, color = color, topLeft = topLeft, drawStyle = style)
    }
}

@Composable
internal expect fun rememberPlatformDanmakuTextRenderer(generation: Any, needsReadyRedraw: () -> Boolean): DanmakuTextRenderer
