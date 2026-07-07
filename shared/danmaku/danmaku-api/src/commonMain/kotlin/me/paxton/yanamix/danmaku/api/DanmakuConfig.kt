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
    // 繁体中文弹幕转简体。开启时渲染前对弹幕文本逐字繁→简；未收录字符原样保留。即时生效。
    val convertToSimplified: Boolean = false,
    // 选中字体 id（ADR-0035）。null = 平台默认字体；非空应能在 DanmakuFontResolver 解析到对应 FontFamily，
    // 解析失败（如字体已被删除）时渲染层回退默认字体并打日志。即时生效（影响布局，触发已显示弹幕重排）。
    val fontId: String? = null,
    // 粗体开关。开启时 TextStyle.fontWeight = Bold（单 face 字体由 Skia 合成伪粗），否则 Normal。即时生效。
    val bold: Boolean = false,
)
