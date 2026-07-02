package me.paxton.yanamix.feature.settings.appearance

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette

// 外观设置文案。所有新增用户可见文本经 AppDisplayLanguage 分支提供，不硬编码单一语言（AGENTS.md i18n）。
// 当前仅锁定简体中文，其他语言分支为多语言解锁预留唯一入口。见 ADR-0031 §7。
data class AppearanceStrings(
    val screenTitle: String,
    val entryTitle: String,
    val themeModeSection: String,
    val modeLight: String,
    val modeDark: String,
    val modeAuto: String,
    val colorSourceSection: String,
    val paletteSectionLabel: String,
    val paletteLabels: Map<ThemePalette, String>,
    val darkModeSection: String,
    val amoledTitle: String,
    val amoledSummary: String,
    val summarySeparator: String,
)

fun appearanceStrings(language: AppDisplayLanguage): AppearanceStrings = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> AppearanceStrings(
        screenTitle = "外观",
        entryTitle = "外观",
        themeModeSection = "主题模式",
        modeLight = "浅色",
        modeDark = "深色",
        modeAuto = "自动",
        colorSourceSection = "主题色",
        paletteSectionLabel = "调色板",
        paletteLabels = paletteLabels(language),
        darkModeSection = "深色模式",
        amoledTitle = "AMOLED 纯黑背景",
        amoledSummary = "纯黑像素不发光，仅深色模式生效",
        summarySeparator = " · ",
    )
    else -> AppearanceStrings(
        screenTitle = "Appearance",
        entryTitle = "Appearance",
        themeModeSection = "Theme mode",
        modeLight = "Light",
        modeDark = "Dark",
        modeAuto = "Auto",
        colorSourceSection = "Theme color",
        paletteSectionLabel = "Palette",
        paletteLabels = paletteLabels(language),
        darkModeSection = "Dark mode",
        amoledTitle = "AMOLED pure black",
        amoledSummary = "Pure-black pixels stay unlit; dark mode only",
        summarySeparator = " · ",
    )
}

// 12 组预设调色板的本地化名称。用 entries.associateWith 保证覆盖全部枚举项，
// 内部 exhaustive when 使新增枚举时编译期强制补齐译名，杜绝静默缺项（无兜底默认名）。
private fun paletteLabels(language: AppDisplayLanguage): Map<ThemePalette, String> =
    ThemePalette.entries.associateWith { palette -> resolvePaletteLabel(language, palette) }

private fun resolvePaletteLabel(language: AppDisplayLanguage, palette: ThemePalette): String =
    when (language) {
        AppDisplayLanguage.SimplifiedChinese -> when (palette) {
            ThemePalette.Blue -> "蓝"
            ThemePalette.Purple -> "紫"
            ThemePalette.Green -> "绿"
            ThemePalette.Red -> "红"
            ThemePalette.Orange -> "橙"
            ThemePalette.Yellow -> "黄"
            ThemePalette.Pink -> "粉"
            ThemePalette.Cyan -> "青"
            ThemePalette.Indigo -> "靛蓝"
            ThemePalette.Teal -> "蓝绿"
            ThemePalette.Amber -> "琥珀"
            ThemePalette.Rose -> "玫红"
        }
        else -> when (palette) {
            ThemePalette.Blue -> "Blue"
            ThemePalette.Purple -> "Purple"
            ThemePalette.Green -> "Green"
            ThemePalette.Red -> "Red"
            ThemePalette.Orange -> "Orange"
            ThemePalette.Yellow -> "Yellow"
            ThemePalette.Pink -> "Pink"
            ThemePalette.Cyan -> "Cyan"
            ThemePalette.Indigo -> "Indigo"
            ThemePalette.Teal -> "Teal"
            ThemePalette.Amber -> "Amber"
            ThemePalette.Rose -> "Rose"
        }
    }

fun AppearanceStrings.modeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.Light -> modeLight
    ThemeMode.Dark -> modeDark
    ThemeMode.Auto -> modeAuto
}

// paletteLabels 由 entries.associateWith 构建，覆盖全部枚举项，getValue 恒有值（非静默兜底）。
fun AppearanceStrings.paletteLabel(palette: ThemePalette): String = paletteLabels.getValue(palette)

// Settings 主页入口 row 的动态摘要副标题：{模式} · {色源}[ · AMOLED]。见 ADR-0031 §2.5「模式与色源始终显示」。
// P-T2 色源恒为调色板名；P-T3 加系统强调色开关后，色源在此按 dynamicColorEnabled 分支为「系统强调色」。
// P-T8 场景动态主题落地后再在此追加对应片段。
fun AppearanceStrings.entrySummary(
    mode: ThemeMode,
    palette: ThemePalette,
    amoled: Boolean,
): String = buildList {
    add(modeLabel(mode))
    add(paletteLabel(palette))
    if (amoled) add(amoledTitle)
}.joinToString(summarySeparator)
