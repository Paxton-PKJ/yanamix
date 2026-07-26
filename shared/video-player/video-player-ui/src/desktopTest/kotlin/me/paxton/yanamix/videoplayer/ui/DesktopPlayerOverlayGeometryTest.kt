package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.ui.platform.computeOverlayExternalDelta
import me.paxton.yanamix.videoplayer.ui.platform.classifyOverlayResizeEdges
import me.paxton.yanamix.videoplayer.ui.platform.computeOwnerResizeRect
import me.paxton.yanamix.videoplayer.api.PlayerBufferingState

class DesktopPlayerOverlayGeometryTest {
    @Test
    fun composeCanvasMasksOnlyUntilCurrentMediaFirstFrame() {
        assertTrue(shouldMaskComposeCanvasFrame(hasRenderedFirstFrame = false))
        assertFalse(shouldMaskComposeCanvasFrame(hasRenderedFirstFrame = true))
    }

    @Test
    fun composeCanvasShowsLoadingBannerUntilCurrentMediaFirstFrame() {
        val idleBuffering = PlayerBufferingState(isBuffering = false)

        assertTrue(composeCanvasBufferingState(idleBuffering, hasRenderedFirstFrame = false).isBuffering)
        assertFalse(composeCanvasBufferingState(idleBuffering, hasRenderedFirstFrame = true).isBuffering)
    }

    @Test
    fun contentBoundsIsUsableWhenPositive() {
        val bounds = PlayerContentBounds(
            leftPx = 80,
            topPx = 0,
            widthPx = 1200,
            heightPx = 900,
        )
        assertTrue(bounds.isUsable)
    }

    @Test
    fun contentBoundsIsNotUsableWhenZeroSize() {
        assertFalse(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 0, heightPx = 900).isUsable,
        )
        assertFalse(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1200, heightPx = 0).isUsable,
        )
    }

    @Test
    fun ownerClientBoundsUseContentOffsetAndCurrentClientSize() {
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1200, heightPx = 900),
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 80,
                contentTopPx = 0,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
    }

    @Test
    fun ownerClientBoundsSupportCollapsedSidebarOffset() {
        assertEquals(
            PlayerContentBounds(leftPx = 24, topPx = 0, widthPx = 1256, heightPx = 900),
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 24,
                contentTopPx = 0,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
    }

    @Test
    fun ownerClientBoundsAreNullWhenClientIsSmallerThanContentOffset() {
        assertEquals(
            null,
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 1280,
                contentTopPx = 0,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
        assertEquals(
            null,
            playerOverlayBoundsInOwnerClient(
                contentLeftPx = 80,
                contentTopPx = 900,
                ownerClientWidthPx = 1280,
                ownerClientHeightPx = 900,
            ),
        )
    }

    @Test
    fun largestMonitorWorkAreaUsesSingleLargestArea() {
        assertEquals(
            PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440),
            largestMonitorWorkAreaSize(
                listOf(
                    PlayerOverlayWorkArea(leftPx = 0, topPx = 0, widthPx = 1920, heightPx = 1080),
                    PlayerOverlayWorkArea(leftPx = 1920, topPx = 0, widthPx = 2560, heightPx = 1440),
                    PlayerOverlayWorkArea(leftPx = -1080, topPx = 0, widthPx = 1080, heightPx = 1920),
                ),
            ),
        )
    }

    @Test
    fun preallocatedSizeFallsBackTo2kWhenNoWorkAreaIsUsable() {
        assertEquals(
            PlayerOverlayPreallocatedSizeResult(
                size = PlayerOverlayPreallocatedSize(
                    widthPx = FALLBACK_PREALLOCATED_OVERLAY_WIDTH_PX,
                    heightPx = FALLBACK_PREALLOCATED_OVERLAY_HEIGHT_PX,
                ),
                source = PlayerOverlayPreallocatedSizeSource.Fallback2k,
            ),
            preallocatedOverlaySizeOrFallback(
                listOf(
                    PlayerOverlayWorkArea(leftPx = 0, topPx = 0, widthPx = 0, heightPx = 1080),
                    PlayerOverlayWorkArea(leftPx = 0, topPx = 0, widthPx = 1920, heightPx = 0),
                ),
            ),
        )
    }

    @Test
    fun preallocatedBoundsKeepViewportAnchorAndPreallocatedSize() {
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 1200, heightPx = 800),
                preallocatedSize = PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440),
            ),
        )
    }

    @Test
    fun preallocatedBoundsDoNotChangeWhenViewportSizeChanges() {
        val preallocatedSize = PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440)
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1000, heightPx = 600),
                preallocatedSize = preallocatedSize,
            ),
        )
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1800, heightPx = 1000),
                preallocatedSize = preallocatedSize,
            ),
        )
    }

    @Test
    fun overlayWindowRegionUsesViewportInsteadOfPreallocatedCanvas() {
        val viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 1200, heightPx = 800)
        assertEquals(
            PlayerContentBounds(leftPx = 80, topPx = 12, widthPx = 2560, heightPx = 1440),
            playerOverlayPreallocatedBounds(
                viewportBounds = viewportBounds,
                preallocatedSize = PlayerOverlayPreallocatedSize(widthPx = 2560, heightPx = 1440),
            ),
        )
        assertEquals(
            PlayerOverlayWindowRegion(leftPx = 0, topPx = 0, rightPx = 1200, bottomPx = 800),
            playerOverlayWindowRegion(viewportBounds),
        )
    }

    @Test
    fun overlayWindowRegionExcludesOwnerResizeBorders() {
        assertEquals(
            PlayerOverlayWindowRegion(leftPx = 8, topPx = 6, rightPx = 1192, bottomPx = 894),
            playerOverlayWindowRegion(
                viewportBounds = PlayerContentBounds(leftPx = 0, topPx = 0, widthPx = 1200, heightPx = 900),
                ownerClientSize = PlayerOverlayOwnerClientSize(widthPx = 1200, heightPx = 900),
                resizeBorder = PlayerOverlayResizeBorder(widthPx = 8, heightPx = 6),
            ),
        )
    }

    @Test
    fun overlayWindowRegionExcludesOnlyTouchedOwnerResizeBorders() {
        assertEquals(
            PlayerOverlayWindowRegion(leftPx = 0, topPx = 6, rightPx = 1192, bottomPx = 894),
            playerOverlayWindowRegion(
                viewportBounds = PlayerContentBounds(leftPx = 80, topPx = 0, widthPx = 1200, heightPx = 900),
                ownerClientSize = PlayerOverlayOwnerClientSize(widthPx = 1280, heightPx = 900),
                resizeBorder = PlayerOverlayResizeBorder(widthPx = 8, heightPx = 6),
            ),
        )
    }

    @Test
    fun overlayMenuPositionUsesViewportHeightInsteadOfPreallocatedCanvas() {
        val anchorBounds = IntRect(
            offset = IntOffset(x = 960, y = 740),
            size = IntSize(width = 48, height = 48),
        )

        assertEquals(
            40,
            playerOverlayMenuVerticalPosition(
                anchorBounds = anchorBounds,
                visibleWindowHeight = 800,
                menuHeight = 760,
            ),
        )

        assertEquals(
            680,
            playerOverlayMenuVerticalPosition(
                anchorBounds = anchorBounds,
                visibleWindowHeight = 1440,
                menuHeight = 760,
            ),
        )
    }

    @Test
    fun overlayMenuPositionStaysInsideViewportWidth() {
        val anchorBounds = IntRect(
            offset = IntOffset(x = 1150, y = 740),
            size = IntSize(width = 48, height = 48),
        )

        assertEquals(
            900,
            playerOverlayMenuHorizontalPosition(
                anchorBounds = anchorBounds,
                visibleWindowWidth = 1200,
                menuWidth = 300,
                layoutDirection = LayoutDirection.Ltr,
            ),
        )
    }

    @Test
    fun overlayMenuPositionUsesEmbeddedViewportOrigin() {
        val origin = IntOffset(x = 80, y = 64)
        val anchorBounds = IntRect(
            offset = IntOffset(x = 1230, y = 804),
            size = IntSize(width = 48, height = 48),
        )

        assertEquals(
            980,
            playerOverlayMenuHorizontalPosition(
                anchorBounds = anchorBounds,
                visibleWindowWidth = 1200,
                menuWidth = 300,
                layoutDirection = LayoutDirection.Ltr,
                visibleWindowLeft = origin.x,
            ),
        )
        assertEquals(
            104,
            playerOverlayMenuVerticalPosition(
                anchorBounds = anchorBounds,
                visibleWindowHeight = 800,
                menuHeight = 760,
                visibleWindowTop = origin.y,
            ),
        )
    }

    @Test
    fun fullViewportPopupUsesOriginOnlyAfterViewportIsMeasured() {
        val origin = IntOffset(x = 80, y = 64)

        assertEquals(
            origin,
            playerOverlayViewportOrigin(
                windowOrigin = origin,
                overlayViewportSize = IntSize(width = 1200, height = 800),
            ),
        )
        assertEquals(
            IntOffset.Zero,
            playerOverlayViewportOrigin(
                windowOrigin = origin,
                overlayViewportSize = IntSize.Zero,
            ),
        )
    }

    @Test
    fun overlayMiddleAreaIsTransparentToOwnerWindow() {
        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayChrome(
                y = 300,
                height = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun overlayControlAreasRemainClientHitTargets() {
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayChrome(
                y = 60,
                height = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayChrome(
                y = 760,
                height = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun overlayViewportOutsideAreaIsTransparent() {
        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayViewportChrome(
                x = 1300,
                y = 760,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayViewportChrome(
                x = 400,
                y = 940,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun overlayViewportControlAreasRemainClientHitTargets() {
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayViewportChrome(
                x = 400,
                y = 60,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayViewportChrome(
                x = 400,
                y = 760,
                viewportWidthPx = 1200,
                viewportHeightPx = 900,
                topBannerHeightPx = 80,
                bottomControlBarHeightPx = 200,
            ),
        )
    }

    @Test
    fun hitTestClassifiesChromeVsPassthrough() {
        // WM_NCHITTEST 几何：控件区(顶/底栏)→Client(HTCLIENT)、中部空白→Transparent(HTTRANSPARENT)。
        val viewportW = 1600
        val viewportH = 900
        val topBanner = 80
        val bottomBar = 200

        assertEquals(
            PlayerOverlayHitResult.Transparent,
            hitPlayerOverlayViewportChrome(
                x = viewportW / 2, y = viewportH / 2,
                viewportWidthPx = viewportW, viewportHeightPx = viewportH,
                topBannerHeightPx = topBanner, bottomControlBarHeightPx = bottomBar,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayViewportChrome(
                x = viewportW / 2, y = topBanner / 2,
                viewportWidthPx = viewportW, viewportHeightPx = viewportH,
                topBannerHeightPx = topBanner, bottomControlBarHeightPx = bottomBar,
            ),
        )
        assertEquals(
            PlayerOverlayHitResult.Client,
            hitPlayerOverlayViewportChrome(
                x = viewportW / 2, y = viewportH - bottomBar / 2,
                viewportWidthPx = viewportW, viewportHeightPx = viewportH,
                topBannerHeightPx = topBanner, bottomControlBarHeightPx = bottomBar,
            ),
        )
    }

    @Test
    fun externalMoveDeltaIsFrameRelative() {
        // ADR-0034 v3: 帧间 delta = overlay 新 rect − 上一帧 rect（区间内每帧更新上一帧）。移动帧只有位置分量。
        val d = computeOverlayExternalDelta(
            hasMove = true, hasSize = false,
            newX = 150, newY = 220, newW = 800, newH = 600,
            prevX = 100, prevY = 200, prevW = 800, prevH = 600,
            fullscreen = false,
        )
        assertFalse(d.pin)
        assertEquals(50, d.dx)
        assertEquals(20, d.dy)
        assertEquals(0, d.dw)
        assertEquals(0, d.dh)
        assertTrue(d.hasDelta)
    }

    @Test
    fun externalResizeDeltaHasSizeComponent() {
        val d = computeOverlayExternalDelta(
            hasMove = true, hasSize = true,
            newX = 90, newY = 200, newW = 900, newH = 640,
            prevX = 100, prevY = 200, prevW = 800, prevH = 600,
            fullscreen = false,
        )
        assertFalse(d.pin)
        assertEquals(-10, d.dx)
        assertEquals(0, d.dy)
        assertEquals(100, d.dw)
        assertEquals(40, d.dh)
        assertTrue(d.hasDelta)
    }

    @Test
    fun noChangeYieldsZeroDelta() {
        val d = computeOverlayExternalDelta(
            hasMove = true, hasSize = true,
            newX = 100, newY = 200, newW = 800, newH = 600,
            prevX = 100, prevY = 200, prevW = 800, prevH = 600,
            fullscreen = false,
        )
        assertFalse(d.hasDelta)
    }

    @Test
    fun fullscreenPinsAndYieldsNoDelta() {
        val d = computeOverlayExternalDelta(
            hasMove = true, hasSize = true,
            newX = 300, newY = 300, newW = 500, newH = 400,
            prevX = 0, prevY = 0, prevW = 1920, prevH = 1080,
            fullscreen = true,
        )
        assertTrue(d.pin)
        assertFalse(d.hasDelta)
    }

    @Test
    fun resizeEdgesUseVisibleViewportNotCanvas() {
        // ADR-0034 v6: 缩放边按光标相对**可见视频区**的 3×3 分区判定（不按 overlay 大画布）。
        // 可见区 screen rect = (100,100,1200,900)。光标在右侧中间高度 → 只拉右边，不是斜向。
        val edges = classifyOverlayResizeEdges(
            cursorX = 100 + 1150, cursorY = 100 + 450,
            viewLeft = 100, viewTop = 100, viewW = 1200, viewH = 900,
        )
        assertTrue(edges.right)
        assertFalse(edges.left)
        assertFalse(edges.top)
        assertFalse(edges.bottom)
        assertTrue(edges.any)
    }

    @Test
    fun resizeEdgesCornerGivesTwoAxes() {
        val edges = classifyOverlayResizeEdges(
            cursorX = 100 + 1150, cursorY = 100 + 850,
            viewLeft = 100, viewTop = 100, viewW = 1200, viewH = 900,
        )
        assertTrue(edges.right)
        assertTrue(edges.bottom)
        assertFalse(edges.left)
        assertFalse(edges.top)
    }

    @Test
    fun resizeEdgesCenterYieldsNoEdge() {
        val edges = classifyOverlayResizeEdges(
            cursorX = 100 + 600, cursorY = 100 + 450,
            viewLeft = 100, viewTop = 100, viewW = 1200, viewH = 900,
        )
        assertFalse(edges.any)
    }

    @Test
    fun ownerResizeRightEdgeUsesCursorDeltaOneToOne() {
        // 右边：只改宽，1:1 光标位移；主窗口起点 (0,0,1000,800)，光标右移 50 → 宽 1050。
        val r = computeOwnerResizeRect(
            edges = me.paxton.yanamix.videoplayer.ui.platform.OverlayResizeEdges(
                left = false, right = true, top = false, bottom = false,
            ),
            cursorDx = 50, cursorDy = 999,
            ownerX = 0, ownerY = 0, ownerW = 1000, ownerH = 800,
        )
        assertEquals(0, r.x)
        assertEquals(0, r.y)
        assertEquals(1050, r.w)
        assertEquals(800, r.h)
    }

    @Test
    fun ownerResizeLeftTopEdgeMovesOriginAndShrinks() {
        // 左上角：挪 x/y 并反向改宽高；光标右下移 (30,20) → x+30 w-30, y+20 h-20。
        val r = computeOwnerResizeRect(
            edges = me.paxton.yanamix.videoplayer.ui.platform.OverlayResizeEdges(
                left = true, right = false, top = true, bottom = false,
            ),
            cursorDx = 30, cursorDy = 20,
            ownerX = 100, ownerY = 200, ownerW = 1000, ownerH = 800,
        )
        assertEquals(130, r.x)
        assertEquals(220, r.y)
        assertEquals(970, r.w)
        assertEquals(780, r.h)
    }
}
