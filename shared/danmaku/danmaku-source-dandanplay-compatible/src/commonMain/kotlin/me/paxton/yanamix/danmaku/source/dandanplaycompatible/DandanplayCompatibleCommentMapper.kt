package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuRichTextParser
import kotlin.math.max

internal object DandanplayCompatibleCommentMapper {

    fun toDanmaku(comment: DandanplayCompatibleComment, sourceAddress: String): Danmaku? {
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

        val playTimeMs = max(0L, (timeSeconds * 1000).toLong())

        return Danmaku(
            // Opaque source namespace: distinguish equal comment IDs without exposing the address.
            id = "dandanplay-compatible-${sourceIdentity(sourceAddress)}-${comment.cid}",
            providerId = DandanplayCompatibleProvider.PROVIDER_ID,
            playTimeMs = playTimeMs,
            color = color,
            text = comment.m,
            location = location,
            richContent = DanmakuRichTextParser.parse(comment.m),
        )
    }
}
