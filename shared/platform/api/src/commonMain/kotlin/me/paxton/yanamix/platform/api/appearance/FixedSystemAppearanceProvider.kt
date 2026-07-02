package me.paxton.yanamix.platform.api.appearance

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// 预览 / 测试 / 无平台外观能力时的固定实现：系统深浅固定值、无系统强调色。
// 真机 Android/Desktop 用各自的 platform 实现覆盖，见 ADR-0031 §3.1。
class FixedSystemAppearanceProvider(
    isSystemInDarkTheme: Boolean = false,
    systemAccentColorArgb: Long? = null,
) : SystemAppearanceProvider {
    override val isSystemInDarkTheme: StateFlow<Boolean> =
        MutableStateFlow(isSystemInDarkTheme).asStateFlow()

    override val systemAccentColorArgb: StateFlow<Long?> =
        MutableStateFlow(systemAccentColorArgb).asStateFlow()
}
