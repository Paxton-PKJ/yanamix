package me.paxton.yanamix.data.player

/**
 * 播放器「交互与界面选项」配置（用户可在设置子页调整，持久化于 [PlayerInteractionSettingsRepository]）。
 *
 * 字段分三组：
 *
 * 1. **滑动手势开关**（仅触摸端 `InputProfile.Touch` 生效——桌面/TV 无触摸手势层，设置项对其隐藏）：
 *    - [brightnessGestureEnabled]：左半屏竖滑调亮度。
 *    - [volumeGestureEnabled]：右半屏竖滑调音量。
 *    - [seekGestureEnabled]：横向拖动调进度。
 *
 * 2. **overlay 顶栏信息显示开关**：
 *    - [showBufferSpeed]：显示实时缓冲/下载速率（自动单位）。跨端通用。
 *    - [showSystemTime]：显示系统时间 `HH:mm`。跨端通用。
 *    - [showBattery]：显示剩余电量百分比。仅触摸端有电量数据源；其它端即使开启也无数据、天然不显示。
 *    - [showLogo]：是否在 overlay 顶栏显示节目 logo。跨端通用。
 *
 * 3. **长按加速**（仅触摸端生效）：
 *    - [longPressSpeedEnabled]：长按画面临时加速播放。
 *    - [longPressSpeedMultiplier]：加速倍率。合理区间由设置子页的滑条界定（UI 固有约束）。
 *    - [longPressSlideAdjustEnabled]：长按期间左右滑动实时微调倍率。
 *
 * 默认值：手势默认全开（移动端主流播放器的既有预期）；显示项默认关（避免默认打扰沉浸观看）；
 * logo 默认开（沿用本次改动前 overlay 一直显示 logo 的既有行为）；长按加速默认开、倍率 2.0x
 * （移动端主流播放器常见默认）；长按滑动调速默认关（进阶功能，避免误触改速）。
 */
data class PlayerInteractionConfig(
    val brightnessGestureEnabled: Boolean = true,
    val volumeGestureEnabled: Boolean = true,
    val seekGestureEnabled: Boolean = true,
    val showBufferSpeed: Boolean = false,
    val showSystemTime: Boolean = false,
    val showBattery: Boolean = false,
    val showLogo: Boolean = true,
    val longPressSpeedEnabled: Boolean = true,
    val longPressSpeedMultiplier: Float = 2.0f,
    val longPressSlideAdjustEnabled: Boolean = false,
)
