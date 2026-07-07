package me.paxton.yanamix.videoplayer.ui

internal enum class PlayerOverlayHitResult {
    Client,
    Transparent,
}

internal fun hitPlayerOverlayChrome(
    y: Int,
    height: Int,
    topBannerHeightPx: Int,
    bottomControlBarHeightPx: Int,
): PlayerOverlayHitResult = when {
    y <= topBannerHeightPx -> PlayerOverlayHitResult.Client
    y >= height - bottomControlBarHeightPx -> PlayerOverlayHitResult.Client
    else -> PlayerOverlayHitResult.Transparent
}

internal fun hitPlayerOverlayViewportChrome(
    x: Int,
    y: Int,
    viewportWidthPx: Int,
    viewportHeightPx: Int,
    topBannerHeightPx: Int,
    bottomControlBarHeightPx: Int,
): PlayerOverlayHitResult = when {
    x < 0 || y < 0 -> PlayerOverlayHitResult.Transparent
    x >= viewportWidthPx || y >= viewportHeightPx -> PlayerOverlayHitResult.Transparent
    else -> hitPlayerOverlayChrome(
        y = y,
        height = viewportHeightPx,
        topBannerHeightPx = topBannerHeightPx,
        bottomControlBarHeightPx = bottomControlBarHeightPx,
    )
}

internal data class PlayerOverlayPreallocatedSize(
    val widthPx: Int,
    val heightPx: Int,
) {
    val isUsable: Boolean = widthPx > 0 && heightPx > 0
    val areaPx: Long = widthPx.toLong() * heightPx.toLong()
}

internal data class PlayerOverlayWorkArea(
    val leftPx: Int,
    val topPx: Int,
    val widthPx: Int,
    val heightPx: Int,
) {
    val isUsable: Boolean = widthPx > 0 && heightPx > 0
    val areaPx: Long = widthPx.toLong() * heightPx.toLong()
}

internal enum class PlayerOverlayPreallocatedSizeSource {
    MonitorWorkArea,
    Fallback2k,
}

internal data class PlayerOverlayPreallocatedSizeResult(
    val size: PlayerOverlayPreallocatedSize,
    val source: PlayerOverlayPreallocatedSizeSource,
)

internal data class PlayerOverlayWindowRegion(
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
) {
    val isUsable: Boolean = rightPx > leftPx && bottomPx > topPx
    val widthPx: Int = rightPx - leftPx
    val heightPx: Int = bottomPx - topPx
}

internal data class PlayerOverlayOwnerClientSize(
    val widthPx: Int,
    val heightPx: Int,
) {
    val isUsable: Boolean = widthPx > 0 && heightPx > 0
}

internal data class PlayerOverlayResizeBorder(
    val widthPx: Int,
    val heightPx: Int,
)

internal fun largestMonitorWorkAreaSize(
    workAreas: Iterable<PlayerOverlayWorkArea>,
): PlayerOverlayPreallocatedSize? = workAreas
    .filter { it.isUsable }
    .maxWithOrNull(
        compareBy<PlayerOverlayWorkArea> { it.areaPx }
            .thenBy { it.widthPx }
            .thenBy { it.heightPx },
    )
    ?.let { workArea ->
        PlayerOverlayPreallocatedSize(
            widthPx = workArea.widthPx,
            heightPx = workArea.heightPx,
        )
    }

internal fun preallocatedOverlaySizeOrFallback(
    workAreas: Iterable<PlayerOverlayWorkArea>,
): PlayerOverlayPreallocatedSizeResult {
    val monitorSize = largestMonitorWorkAreaSize(workAreas)
    return if (monitorSize != null) {
        PlayerOverlayPreallocatedSizeResult(
            size = monitorSize,
            source = PlayerOverlayPreallocatedSizeSource.MonitorWorkArea,
        )
    } else {
        // User-requested fallback for the exceptional path where Win32 monitor
        // enumeration returns no usable work area. Normal success uses real monitor data.
        PlayerOverlayPreallocatedSizeResult(
            size = PlayerOverlayPreallocatedSize(
                widthPx = FALLBACK_PREALLOCATED_OVERLAY_WIDTH_PX,
                heightPx = FALLBACK_PREALLOCATED_OVERLAY_HEIGHT_PX,
            ),
            source = PlayerOverlayPreallocatedSizeSource.Fallback2k,
        )
    }
}

internal fun playerOverlayPreallocatedBounds(
    viewportBounds: PlayerContentBounds,
    preallocatedSize: PlayerOverlayPreallocatedSize,
): PlayerContentBounds? = if (viewportBounds.isUsable && preallocatedSize.isUsable) {
    PlayerContentBounds(
        leftPx = viewportBounds.leftPx,
        topPx = viewportBounds.topPx,
        widthPx = preallocatedSize.widthPx,
        heightPx = preallocatedSize.heightPx,
    )
} else {
    null
}

internal fun playerOverlayWindowRegion(
    viewportBounds: PlayerContentBounds,
    ownerClientSize: PlayerOverlayOwnerClientSize? = null,
    resizeBorder: PlayerOverlayResizeBorder = PlayerOverlayResizeBorder(widthPx = 0, heightPx = 0),
): PlayerOverlayWindowRegion? {
    if (!viewportBounds.isUsable) return null
    var leftPx = 0
    var topPx = 0
    var rightPx = viewportBounds.widthPx
    var bottomPx = viewportBounds.heightPx

    if (ownerClientSize?.isUsable == true) {
        val viewportRightInOwner = viewportBounds.leftPx + viewportBounds.widthPx
        val viewportBottomInOwner = viewportBounds.topPx + viewportBounds.heightPx

        if (resizeBorder.widthPx > 0) {
            if (viewportBounds.leftPx < resizeBorder.widthPx) {
                leftPx = resizeBorder.widthPx - viewportBounds.leftPx
            }
            val resizeRightStartPx = ownerClientSize.widthPx - resizeBorder.widthPx
            if (viewportRightInOwner > resizeRightStartPx) {
                rightPx = resizeRightStartPx - viewportBounds.leftPx
            }
        }
        if (resizeBorder.heightPx > 0) {
            if (viewportBounds.topPx < resizeBorder.heightPx) {
                topPx = resizeBorder.heightPx - viewportBounds.topPx
            }
            val resizeBottomStartPx = ownerClientSize.heightPx - resizeBorder.heightPx
            if (viewportBottomInOwner > resizeBottomStartPx) {
                bottomPx = resizeBottomStartPx - viewportBounds.topPx
            }
        }
    }

    return PlayerOverlayWindowRegion(
        leftPx = leftPx,
        topPx = topPx,
        rightPx = rightPx,
        bottomPx = bottomPx,
    ).takeIf { it.isUsable }
}

internal fun playerOverlayBoundsInOwnerClient(
    contentLeftPx: Int,
    contentTopPx: Int,
    ownerClientWidthPx: Int,
    ownerClientHeightPx: Int,
): PlayerContentBounds? {
    val widthPx = ownerClientWidthPx - contentLeftPx
    val heightPx = ownerClientHeightPx - contentTopPx
    return if (widthPx > 0 && heightPx > 0) {
        PlayerContentBounds(
            leftPx = contentLeftPx,
            topPx = contentTopPx,
            widthPx = widthPx,
            heightPx = heightPx,
        )
    } else {
        null
    }
}

internal const val FALLBACK_PREALLOCATED_OVERLAY_WIDTH_PX = 2560
internal const val FALLBACK_PREALLOCATED_OVERLAY_HEIGHT_PX = 1440
