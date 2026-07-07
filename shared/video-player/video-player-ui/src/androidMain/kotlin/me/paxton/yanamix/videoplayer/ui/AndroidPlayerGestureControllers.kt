package me.paxton.yanamix.videoplayer.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

/**
 * Android 端播放器手势的平台副作用控制器（窗口亮度 / 系统音量）。
 *
 * 二者作为「当前归一化值 + 提交回调」对，由 [PlatformPlayerSurfaceContent] 注入 commonMain 的
 * `PlayerOverlayContent`。亮度/音量是「设备/窗口」副作用，与 `MediaPlayer`「播放器命令」正交，故不进
 * video-player-api，也不改 expect/actual 签名。见 ADR-0037。
 */

// 沿 ContextWrapper 链从 Compose 的 LocalContext 找到宿主 Activity。窗口亮度只能作用于 Activity.window，
// 找不到 Activity（理论上不应发生）时调用方不启用亮度手势。
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

// 读取窗口亮度作为 HUD 起点：窗口已覆盖亮度（screenBrightness ≥ 0）则直接用；未覆盖（跟随系统，值 < 0）
// 时从 Settings.System.SCREEN_BRIGHTNESS / 255 估算。
//
// 0.5 回退：仅当系统亮度键不可读时（自动亮度等场景该键可能缺失——客观平台约束，AGENTS 判据 #2）给 HUD 一个
// 可拖动初值。它不写入窗口、不改变真实亮度（进入播放器时窗口仍跟随系统，用户未拖动前不覆盖），只影响拖动
// 起点显示。见 ADR-0037 与 fix-report。
private fun seedWindowBrightness(activity: Activity): Float {
    val windowValue = activity.window.attributes.screenBrightness
    if (windowValue >= 0f) return windowValue.coerceIn(0f, 1f)
    val systemValue = runCatching {
        Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull()
    return if (systemValue != null) (systemValue / 255f).coerceIn(0f, 1f) else 0.5f
}

/**
 * 窗口亮度控制器：返回「当前归一化亮度(0..1) + 提交回调」。
 *
 * - 只覆盖当前 Activity 窗口的 `screenBrightness`（不写系统设置、无需权限）。
 * - 进入播放器时**不**主动覆盖亮度：种子仅作 HUD 起点，用户拖动前窗口保持跟随系统。
 * - 退出播放器（`onDispose`）时把窗口亮度恢复为 `BRIGHTNESS_OVERRIDE_NONE`(-1)=跟随系统，不持久化本次调整。
 * - 找不到 Activity 时返回 `null` 值 → commonMain 据此不启用亮度手势。
 */
@Composable
internal fun rememberWindowBrightnessController(): Pair<Float?, (Float) -> Unit> {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    var fraction by remember(activity) {
        mutableFloatStateOf(activity?.let { seedWindowBrightness(it) } ?: 0f)
    }

    DisposableEffect(activity) {
        onDispose {
            if (activity != null) {
                val params = activity.window.attributes
                params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                activity.window.attributes = params
            }
        }
    }

    if (activity == null) return null to {}

    return fraction to { value ->
        val clamped = value.coerceIn(0f, 1f)
        fraction = clamped
        val params = activity.window.attributes
        params.screenBrightness = clamped
        activity.window.attributes = params
    }
}

/**
 * 系统音量控制器：返回「当前归一化音量(0..1) + 提交回调」，走 `AudioManager` STREAM_MUSIC。
 *
 * - 起点种子：`getStreamVolume` / `getStreamMaxVolume`。
 * - 提交：`setStreamVolume(STREAM_MUSIC, index, flag = 0)`，`flag = 0` 压制系统音量 HUD，改由 overlay 自绘。
 * - `AudioManager` 缺席或 `maxVolume ≤ 0`（异常设备）时返回 `null` 值 → commonMain 不启用音量手势，兼避除零。
 */
@Composable
internal fun rememberSystemVolumeController(): Pair<Float?, (Float) -> Unit> {
    val context = LocalContext.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVolume = remember(audioManager) {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
    }

    var fraction by remember(audioManager, maxVolume) {
        val seed = if (audioManager != null && maxVolume > 0) {
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
        } else {
            0f
        }
        mutableFloatStateOf(seed)
    }

    if (audioManager == null || maxVolume <= 0) return null to {}

    return fraction to { value ->
        val clamped = value.coerceIn(0f, 1f)
        fraction = clamped
        val index = (clamped * maxVolume).roundToInt().coerceIn(0, maxVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
    }
}
