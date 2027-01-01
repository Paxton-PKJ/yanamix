package me.paxton.yanamix.videoplayer.ui

import kotlin.time.Duration

/**
 * overlay 层的交互 / 显示配置投影。
 *
 * 字段与默认值刻意镜像 `shared:data` 的 `PlayerInteractionConfig`，但**不复用**那个类型，
 * 以免 video-player-ui 反向依赖 shared:data。字段映射由同时依赖两者的 feature:player 承担。
 *
 * 各字段语义：
 * - 滑动手势（仅 [me.paxton.yanamix.ui.adaptive.InputProfile.Touch] 有意义）：
 *   [brightnessGestureEnabled] 左侧亮度、[volumeGestureEnabled] 右侧音量、[seekGestureEnabled] 横向进度。
 * - 顶栏显示项：[showBufferSpeed] 缓冲速率、[showSystemTime] 系统时间、[showBattery] 剩余电量（触摸独占）、
 *   [showLogo] 节目 Logo。
 * - 进度条悬停预览：[showSeekPreviewThumbnails] 是否在悬停时间提示上方显示该位置的画面缩略图。
 *   只控制缩略图；**悬停时间提示恒显示**，与该开关无关。
 * - 长按加速（触摸独占）：[longPressSpeedEnabled] 总开关、[longPressSpeedMultiplier] 倍率、
 *   [longPressSlideAdjustEnabled] 长按滑动调速。
 * - 控件自动隐藏：[autoHideTimeout] 播放时无操作后的自动隐藏时长；`null` 表示关闭自动隐藏。
 *
 * 默认值与 PlayerInteractionConfig 一致：未接线（宿主未下发配置）时 overlay 行为与历史保持不变。
 */
data class PlayerOverlayInteractionOptions(
    val brightnessGestureEnabled: Boolean = true,
    val volumeGestureEnabled: Boolean = true,
    val seekGestureEnabled: Boolean = true,
    val showBufferSpeed: Boolean = false,
    val showSystemTime: Boolean = false,
    val showBattery: Boolean = false,
    val showLogo: Boolean = true,
    val showSeekPreviewThumbnails: Boolean = true,
    val longPressSpeedEnabled: Boolean = true,
    val longPressSpeedMultiplier: Float = 2.0f,
    val longPressSlideAdjustEnabled: Boolean = false,
    val autoHideTimeout: Duration? = OverlayAutoHideDelay,
)
