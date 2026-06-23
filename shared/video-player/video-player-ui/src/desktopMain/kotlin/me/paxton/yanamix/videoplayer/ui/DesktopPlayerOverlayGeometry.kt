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
