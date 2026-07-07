package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable

/**
 * 播放时阻止系统休眠 / 锁屏 / 熄屏。
 *
 * [active] 为 true 时向平台申请"保持唤醒"，为 false 或组合体离场时释放，交还系统正常的空闲计时。
 * - Android：置 SurfaceView 所在 View 的 `keepScreenOn`。
 * - 桌面 Windows：`SetThreadExecutionState(ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED)`。
 *
 * 这是纯状态驱动的开关：随播放状态自动开合，不引入任何超时 / 计时 / 静默兜底。
 */
@Composable
internal expect fun KeepScreenAwake(active: Boolean)
