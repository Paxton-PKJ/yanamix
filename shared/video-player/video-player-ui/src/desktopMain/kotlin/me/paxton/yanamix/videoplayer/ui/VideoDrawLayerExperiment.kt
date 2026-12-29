package me.paxton.yanamix.videoplayer.ui

/**
 * 默认启用视频节点的独立绘制层，隔离 MediaMP Compose 画布路径的 draw invalidation。
 * 决定见 docs/adr/e214d108-f600-42f9-9c66-2fed220d1f18-default-danmaku-pacing.md。
 *
 * 显式关闭时视频节点使用 `Modifier.fillMaxSize()`；默认在传入视频节点的
 * `Modifier` 上追加 `graphicsLayer { compositingStrategy = CompositingStrategy.Auto }`。
 *
 * 本配置只隔离视频节点自身的 draw invalidation 边界，不保证减少 GPU 工作或消除任何
 * 离屏 GPU 分配（`CompositingStrategy.Auto` 的实际合成方式由运行时决定），也**不改**纹理分辨率 / 像素内容 /
 * 时钟 / 视频比例 / 绑定生命周期 / 经典 mpv child window 路径。改善与否必须由用户在真实设备上对照确认。
 *
 * 启动配置由平台诊断属性读取一次：桌面读 JVM 系统属性 [VIDEO_DRAW_LAYER_PROPERTY]（由
 * `app/desktop/build.gradle.kts` 的 JavaExec 参数 provider 从同名 Gradle 属性
 * `-Pyanamix.experiment.videoDrawLayer=` 透传）。**不**进入任何持久化设置或公开业务 API。
 * 保留旧属性名供显式关闭的诊断对照；普通启动无需传参。
 */
internal const val VIDEO_DRAW_LAYER_PROPERTY = "yanamix.experiment.videoDrawLayer"

/**
 * 解析启动诊断属性值 → 是否启用视频绘制层隔离。
 *
 * - `null` → `true`（未设置属性，默认启用视频节点的独立绘制层）。
 * - 显式 `true` / `false`（大小写不敏感、去首尾空白）→ 对应布尔值。
 * - **其他任何显式值（含空字符串 / 全空白）→ 抛 [IllegalArgumentException]**，绝不静默回退到默认：
 *   空 / 空白是被**显式设置**了属性，属非法实验参数，与写错的 token 同等对待，不当成「未设置」。错误信息
 *   含属性名 [VIDEO_DRAW_LAYER_PROPERTY]。
 *
 * 纯函数：不读系统属性、不读时间、不产生副作用，供纯 JVM 测试直接覆盖。
 */
internal fun parseVideoDrawLayer(raw: String?): Boolean {
    if (raw == null) return true
    return when (raw.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException(
            "Unsupported $VIDEO_DRAW_LAYER_PROPERTY='$raw'. " +
                "Valid values: true, false; omit the property to keep the default (on).",
        )
    }
}

/**
 * 平台诊断属性读取（只在桌面 Compose 画布路径进入组合时读一次，见 `DesktopPlayerSurfaceContent`）：
 * `System.getProperty("[VIDEO_DRAW_LAYER_PROPERTY]")`，由 Gradle `-Pyanamix.experiment.videoDrawLayer=` 透传。
 * 与 [parseVideoDrawLayer] 分开，便于纯 JVM 测试只覆盖解析而不依赖全局系统属性。
 */
internal fun videoDrawLayerProperty(): String? = System.getProperty(VIDEO_DRAW_LAYER_PROPERTY)
