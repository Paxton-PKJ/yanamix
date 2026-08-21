package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified

/**
 * 一条正在显示的弹幕。持有「身份 + 轨道 + 入场有效时间」并缓存展开后的原文/简体文本；宽度、位置与过期
 * 仍由 [DanmakuHostState] 每帧按当前 config 计算（不把 fontScale 烤进存储），以支持样式即时生效。
 *
 * [entryTimeMs] 是「有效入场时间 = playTimeMs + globalOffsetMs」。
 */
internal class ActiveDanmaku(
    val danmaku: Danmaku,
    val track: Int,
    val entryTimeMs: Long,
    rawDisplayText: String = danmaku.displayText(),
    simplifiedDisplayText: String? = null,
) {
    private val rawDisplayText = rawDisplayText
    private var simplifiedDisplayText: String? = simplifiedDisplayText

    fun displayText(convertToSimplified: Boolean): String {
        if (!convertToSimplified) return rawDisplayText
        simplifiedDisplayText?.let { return it }
        return TraditionalToSimplified.convert(rawDisplayText).also { simplifiedDisplayText = it }
    }
}
