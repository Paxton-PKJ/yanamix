package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import me.paxton.yanamix.videoplayer.ui.platform.Kernel32Ext

@Composable
internal actual fun KeepScreenAwake(active: Boolean) {
    DisposableEffect(active) {
        if (active) {
            // ES_CONTINUOUS 让本次请求持续生效到显式撤销；DISPLAY/SYSTEM_REQUIRED 同时挡熄屏与休眠。
            Kernel32Ext.INSTANCE.SetThreadExecutionState(
                Kernel32Ext.ES_CONTINUOUS or
                    Kernel32Ext.ES_DISPLAY_REQUIRED or
                    Kernel32Ext.ES_SYSTEM_REQUIRED,
            )
        }
        onDispose {
            if (active) {
                // 只清持续标记，交还系统正常的空闲计时；不强制唤醒或改动其它电源状态。
                Kernel32Ext.INSTANCE.SetThreadExecutionState(Kernel32Ext.ES_CONTINUOUS)
            }
        }
    }
}
