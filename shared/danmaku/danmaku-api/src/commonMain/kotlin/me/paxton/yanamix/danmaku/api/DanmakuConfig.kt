package me.paxton.yanamix.danmaku.api

data class DanmakuConfig(
    val enabled: Boolean = true,
    val opacity: Float = 1.0f,
    val speed: Float = 1.0f,
    val fontScale: Float = 1.0f,
    val displayAreaRatio: Float = 1.0f,
    val allowTop: Boolean = true,
    val allowBottom: Boolean = true,
    val allowRolling: Boolean = true,
    val enableColor: Boolean = true,
    val mergeDuplicates: Boolean = false,
    val densityLimit: Int = 0,
    val globalOffsetMs: Long = 0L,
)
