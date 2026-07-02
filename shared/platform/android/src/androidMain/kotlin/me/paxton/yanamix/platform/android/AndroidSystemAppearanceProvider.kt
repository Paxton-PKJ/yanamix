package me.paxton.yanamix.platform.android

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider

// Android 端系统外观提供者。
// - isSystemInDarkTheme：通过 Configuration.UI_MODE_NIGHT_YES 判定，并注册 ComponentCallbacks 跟随
//   config 变化实时更新（用户在系统设置里切换深浅模式无需重启应用）。
// - systemAccentColor：P-T3 引入 Android 12+ 壁纸主题色（dynamic color）时补齐；P-T1 阶段固定返回 null。
// 见 ADR-0031 §3.1。
class AndroidSystemAppearanceProvider(context: Context) : SystemAppearanceProvider {
    private val appContext = context.applicationContext

    private val _isSystemInDarkTheme = MutableStateFlow(appContext.readIsSystemInDarkTheme())
    override val isSystemInDarkTheme: StateFlow<Boolean> = _isSystemInDarkTheme.asStateFlow()

    private val _systemAccentColorArgb = MutableStateFlow<Long?>(null)
    override val systemAccentColorArgb: StateFlow<Long?> = _systemAccentColorArgb.asStateFlow()

    init {
        appContext.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                _isSystemInDarkTheme.value = newConfig.isNightMode()
            }

            override fun onLowMemory() = Unit
        })
    }

    private fun Context.readIsSystemInDarkTheme(): Boolean = resources.configuration.isNightMode()

    private fun Configuration.isNightMode(): Boolean =
        (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}
