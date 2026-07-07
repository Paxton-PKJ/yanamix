package me.paxton.yanamix.platform.api.appearance

import kotlinx.coroutines.flow.StateFlow

interface SystemAppearanceProvider {
    val isSystemInDarkTheme: StateFlow<Boolean>

    // packed ARGB（含 alpha），null = 系统不支持 / 未开启 / 读取失败。用 Long 与 ThemePalette.seedArgb 对齐，
    // 避免 0xFFrrggbb 超出 Int 范围；UI 层通过 Color(argb) 转换。见 ADR-0031 §3.1。
    val systemAccentColorArgb: StateFlow<Long?>
}
