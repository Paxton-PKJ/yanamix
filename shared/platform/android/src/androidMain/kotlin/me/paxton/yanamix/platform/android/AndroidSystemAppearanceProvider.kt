package me.paxton.yanamix.platform.android

import android.app.WallpaperManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider

// Android 端系统外观提供者。
// - isSystemInDarkTheme：通过 Configuration.UI_MODE_NIGHT_YES 判定，并注册 ComponentCallbacks 跟随
//   config 变化实时更新（用户在系统设置里切换深浅模式无需重启应用）。
// - systemAccentColorArgb：Android 12+（API 31/S）读 WallpaperColors.getPrimaryColor() 壁纸主色作种子色，
//   并注册 WallpaperManager.OnColorsChangedListener 跟随壁纸变化；<31 或读不到返回 null（开关置灰）。
//   值为 packed ARGB Long（0xAARRGGBB），与 ThemePalette.seedArgb 对齐，UI 层经 Color(argb) 消费。
// 见 ADR-0031 §3.1 / P-T3。
class AndroidSystemAppearanceProvider(context: Context) : SystemAppearanceProvider {
    private val appContext = context.applicationContext

    private val _isSystemInDarkTheme = MutableStateFlow(appContext.readIsSystemInDarkTheme())
    override val isSystemInDarkTheme: StateFlow<Boolean> = _isSystemInDarkTheme.asStateFlow()

    private val _systemAccentColorArgb = MutableStateFlow(appContext.readSystemAccentColorArgb())
    override val systemAccentColorArgb: StateFlow<Long?> = _systemAccentColorArgb.asStateFlow()

    private val configurationCallback = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            _isSystemInDarkTheme.value = newConfig.isNightMode()
        }

        override fun onLowMemory() = Unit
    }
    private val wallpaperManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        WallpaperManager.getInstance(appContext)
    } else null
    private val colorsListener = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        WallpaperManager.OnColorsChangedListener { colors, whichFlags ->
            if ((whichFlags and WallpaperManager.FLAG_SYSTEM) != 0) {
                _systemAccentColorArgb.value = colors.primaryColorArgb()
            }
        }
    } else null
    private var closed = false

    init {
        appContext.registerComponentCallbacks(configurationCallback)
        // 壁纸变化监听（API 27+，仅在动态色语义版本 31+ 注册）：用户换壁纸时实时更新强调色种子。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            wallpaperManager?.addOnColorsChangedListener(
                checkNotNull(colorsListener),
                Handler(Looper.getMainLooper()),
            )
        }
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        appContext.unregisterComponentCallbacks(configurationCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            wallpaperManager?.removeOnColorsChangedListener(checkNotNull(colorsListener))
        }
    }

    private fun Context.readIsSystemInDarkTheme(): Boolean = resources.configuration.isNightMode()

    private fun Configuration.isNightMode(): Boolean =
        (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    // Android 12+ 系统动态色种子源：WallpaperColors.getPrimaryColor() 返回壁纸主色 (android.graphics.Color)。
    // <31 不支持系统动态色，返回 null（Settings UI 系统强调色开关置灰不可点，回退调色板）。
    // toArgb() 取 Int 0xAARRGGBB，Int→Long 用 and 0xFFFFFFFFL 保持无符号，避免负数符号扩展污染 ARGB
    // （与 ThemePalette.seedArgb Long 表示对齐）。
    @Suppress("MemberVisibilityCanBePrivate")
    private fun Context.readSystemAccentColorArgb(): Long? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val colors = WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        return colors.primaryColorArgb()
    }
}

// WallpaperColors.getPrimaryColor() 返回壁纸主色 android.graphics.Color（可能为 null）；
// 经 toArgb() 取 Int 0xAARRGGBB，再转 Long packed ARGB 供 UI 层 Color(argb) 消费。
private fun android.app.WallpaperColors?.primaryColorArgb(): Long? {
    val color = this?.getPrimaryColor() ?: return null
    return color.toArgb().toLong() and 0xFFFFFFFFL
}
