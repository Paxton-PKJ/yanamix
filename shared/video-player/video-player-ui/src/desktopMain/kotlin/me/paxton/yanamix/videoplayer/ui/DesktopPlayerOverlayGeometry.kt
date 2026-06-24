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
