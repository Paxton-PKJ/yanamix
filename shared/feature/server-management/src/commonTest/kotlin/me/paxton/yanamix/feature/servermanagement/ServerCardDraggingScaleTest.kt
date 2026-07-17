package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerCardDraggingScaleTest {
    @Test
    fun listScaleClampsToKeepUltraWideCardInsideHorizontalPadding() {
        val viewportWidth = 3840f
        val horizontalPadding = 16f
        val cardWidth = viewportWidth - horizontalPadding * 2f
        val requestedScale = serverCardDraggingScale(ServerDisplayMode.List)
        val scale = serverListCardDraggingScale(
            requestedScale = requestedScale,
            cardWidth = cardWidth,
            horizontalPadding = horizontalPadding,
        )
        val horizontalOverhang = cardWidth * (scale - 1f) / 2f

        assertTrue(
            horizontalOverhang <= horizontalPadding + 0.001f,
            "列表拖拽缩放不应超过左右留白：overhang=$horizontalOverhang, padding=$horizontalPadding",
        )
        assertTrue(scale < requestedScale, "超宽列表应收紧请求缩放：scale=$scale, requested=$requestedScale")
    }

    @Test
    fun listKeepsSubtleRequestedScaleWhenHorizontalPaddingIsEnough() {
        val requestedScale = serverCardDraggingScale(ServerDisplayMode.List)

        assertEquals(
            requestedScale,
            serverListCardDraggingScale(
                requestedScale = requestedScale,
                cardWidth = 568f,
                horizontalPadding = 16f,
            ),
        )
    }

    @Test
    fun gridKeepsExistingStrongerDraggingScale() {
        assertEquals(1.08f, serverCardDraggingScale(ServerDisplayMode.Grid))
    }
}
