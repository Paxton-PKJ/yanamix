package me.paxton.yanamix.videoplayer.ui

internal data class PlayerOverlayScreenBounds(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val sourceHwnd: Long,
) {
    val isUsable: Boolean = width > 0 && height > 0 && sourceHwnd != 0L
}

internal fun latestUsableOverlayBounds(bounds: PlayerOverlayScreenBounds?): PlayerOverlayScreenBounds? =
    bounds?.takeIf { it.isUsable }
