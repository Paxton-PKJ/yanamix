package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku

/**
 * 一条正在显示的弹幕。只持有「身份 + 轨道 + 入场有效时间」；宽度/位置/过期都由 [DanmakuHostState]
 * 每帧按当前 config 实时计算（不把 fontScale 烤进存储），以支持样式即时生效与重排。
 *
 * [entryTimeMs] 是「有效入场时间 = playTimeMs + globalOffsetMs」。
 */
internal data class ActiveDanmaku(
    val danmaku: Danmaku,
    val track: Int,
    val entryTimeMs: Long,
)
