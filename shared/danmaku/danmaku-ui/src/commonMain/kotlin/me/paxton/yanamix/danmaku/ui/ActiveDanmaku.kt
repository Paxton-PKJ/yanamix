package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation

internal data class ActiveDanmaku(
    val danmaku: Danmaku,
    val track: Int,
    val entryTimeMs: Long,
    val durationMs: Long,
    val textWidth: Float,
) {
    val exitTimeMs: Long get() = entryTimeMs + durationMs
}
