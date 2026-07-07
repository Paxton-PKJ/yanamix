package me.paxton.yanamix.videoplayer.ui

internal data class PlayerContentBounds(
    val leftPx: Int,
    val topPx: Int,
    val widthPx: Int,
    val heightPx: Int,
) {
    val isUsable: Boolean = widthPx > 0 && heightPx > 0
}
