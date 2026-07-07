package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable

/**
 * 当前设备电量百分比（0..100）；[enabled] 为 false 时返回 null（顶栏据此隐藏电量项）。
 *
 * 平台能力门控（对齐 ADR-0037）：
 * - Android：注册 `ACTION_BATTERY_CHANGED` 粘性广播，随电量变化更新；[enabled] 为 false 或组合体离场时注销。
 * - 桌面：无电量概念，恒返回 null（顶栏电量项在桌面永不出现）。
 *
 * 纯状态驱动：随 [enabled] 与系统广播自动开合，不引入任何轮询计时 / 超时 / 静默兜底。
 */
@Composable
internal expect fun rememberBatteryPercent(enabled: Boolean): Int?
