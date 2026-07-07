package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable

/**
 * 桌面端未接入电量能力：无论 [enabled] 为何都返回 null。
 *
 * 这不是无依据的防御性兜底，而是「桌面平台没有电量数据来源」这一真实语义的表达。
 * 按 ADR-0037 的空值约定，overlay 侧收到 null 时自动隐藏电量指示项。
 */
@Composable
internal actual fun rememberBatteryPercent(enabled: Boolean): Int? = null
