package me.paxton.yanamix.danmaku.source.dandanplay

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuRichTextParser
import kotlin.math.max

internal object DandanplayCommentMapper {

    fun toDanmaku(comment: DandanplayComment, shiftMs: Long = 0): Danmaku? {
        val parts = comment.p.split(",")
        if (parts.size < 3) return null

        val timeSeconds = parts[0].toDoubleOrNull() ?: return null
        val mode = parts[1].toIntOrNull() ?: return null
        val color = parts[2].toIntOrNull() ?: 0xFFFFFF

        val location = when (mode) {
            1 -> DanmakuLocation.ROLLING
            4 -> DanmakuLocation.BOTTOM
            5 -> DanmakuLocation.TOP
            else -> DanmakuLocation.ROLLING
        }

        val playTimeMs = max(0L, (timeSeconds * 1000).toLong() + shiftMs)

        return Danmaku(
            id = "dandanplay-${comment.cid}",
            providerId = DandanplayProvider.PROVIDER_ID,
            playTimeMs = playTimeMs,
            color = color,
            text = comment.m,
            location = location,
            richContent = DanmakuRichTextParser.parse(comment.m),
        )
    }

    fun toDanmakuList(comments: List<DandanplayComment>, shiftMs: Long = 0): List<Danmaku> {
        return comments.mapNotNull { toDanmaku(it, shiftMs) }
    }
}
