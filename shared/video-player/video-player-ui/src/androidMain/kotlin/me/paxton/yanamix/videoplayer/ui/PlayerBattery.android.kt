package me.paxton.yanamix.videoplayer.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * Android 端电量百分比：[enabled] 为 true 时注册 `ACTION_BATTERY_CHANGED` 广播读取实时电量，为 false
 * 或组合体离场时注销。返回 0..100 的整数百分比，读不到时为 null（overlay 据此隐藏电量项）。
 *
 * `ACTION_BATTERY_CHANGED` 是 sticky broadcast：注册时立即回投当前电量，故无需额外首值查询。电量是「设备」
 * 副作用，与 MediaPlayer 播放器命令正交，故不进 video-player-api（ADR-0037 口径，见 ADR-0038）。
 */
@Composable
internal actual fun rememberBatteryPercent(enabled: Boolean): Int? {
    if (!enabled) return null
    val context = LocalContext.current
    var percent by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                percent = intent?.batteryPercentOrNull()
            }
        }
        // registerReceiver 对 sticky broadcast 会同步返回最近一次 Intent，直接据此取当前电量作为初值。
        val sticky = context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        percent = sticky?.batteryPercentOrNull()
        onDispose { context.unregisterReceiver(receiver) }
    }

    return percent
}

// 从电量广播 Intent 换算百分比：level / scale * 100。缺字段（level<0 或 scale<=0）时返回 null，交给上层隐藏，
// 不伪造 0%。
private fun Intent.batteryPercentOrNull(): Int? {
    val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    return (level * 100 / scale).coerceIn(0, 100)
}
