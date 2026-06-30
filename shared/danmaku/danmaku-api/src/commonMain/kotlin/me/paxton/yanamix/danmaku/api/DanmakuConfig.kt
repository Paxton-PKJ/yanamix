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
    // 描边粗细（像素）。0 表示无描边（仅文本 + 阴影）。渲染层据此用黑色 stroke 包边再绘填充文本。
    val strokeWidth: Float = 2.0f,
)
