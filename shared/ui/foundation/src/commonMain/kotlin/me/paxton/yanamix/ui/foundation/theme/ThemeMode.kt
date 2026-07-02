package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.domain.settings.ThemePalette

// ThemeMode / ThemePalette 定义在 domain 层（`me.paxton.yanamix.domain.settings`），
// data / feature 层引用主题枚举时无需依赖 compose。UI 层通过 typealias 直接使用同名符号，
// 保持既有调用点无需 fully qualified name。
typealias ThemeMode = me.paxton.yanamix.domain.settings.ThemeMode

// ThemePalette.seedArgb 已包含 0xFF alpha，直接构造 Compose Color。
val ThemePalette.seedColor: Color
    get() = Color(seedArgb)
