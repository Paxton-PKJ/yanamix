package me.paxton.yanamix.domain.settings

/**
 * 预设调色板枚举。每组携带一个种子色（packed ARGB 存为 Long，避免 domain 层依赖 compose）。
 * 12 组种子色覆盖 Material 3 常用色相；UI 层通过扩展属性把 Long 转为 Compose `Color`。
 *
 * 与系统强调色开关 `dynamicColorEnabled` 双字段互斥（同一时刻只有一个生效，见 ADR-0031 §2.6）。
 * 持久化 key `selected_palette`，值为 `ThemePalette.name`；默认 `Blue`。
 */
enum class ThemePalette(val seedArgb: Long) {
    Blue(0xFF3B82F6),
    Purple(0xFF8B5CF6),
    Green(0xFF22C55E),
    Red(0xFFEF4444),
    Orange(0xFFF97316),
    Yellow(0xFFEAB308),
    Pink(0xFFEC4899),
    Cyan(0xFF06B6D4),
    Indigo(0xFF6366F1),
    Teal(0xFF14B8A6),
    Amber(0xFFF59E0B),
    Rose(0xFFF43F5E);

    companion object {
        val Default: ThemePalette = Blue

        fun fromName(name: String?): ThemePalette =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Default
    }
}
