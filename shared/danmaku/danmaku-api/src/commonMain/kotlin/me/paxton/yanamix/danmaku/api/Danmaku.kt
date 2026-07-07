package me.paxton.yanamix.danmaku.api

data class Danmaku(
    val id: String,
    val providerId: String,
    val playTimeMs: Long,
    val color: Int,
    val text: String,
    val location: DanmakuLocation,
    val richContent: DanmakuRichText = emptyList(),
)
