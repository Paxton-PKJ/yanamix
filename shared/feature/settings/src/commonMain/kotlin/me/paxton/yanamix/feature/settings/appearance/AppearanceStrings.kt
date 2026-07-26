package me.paxton.yanamix.feature.settings.appearance

import kotlin.math.roundToInt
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
    val systemAccentTitle: String,
    val systemAccentSummary: String,
    val darkModeSection: String,
    val amoledTitle: String,
    val amoledSummary: String,
    val dynamicThemeSection: String,
    val libraryDynamicTitle: String,
    val libraryDynamicSummary: String,
    val detailDynamicTitle: String,
    val detailDynamicSummary: String,
    val pageBackgroundSection: String,
    val frostedPageBackgroundTitle: String,
    val frostedPageBackgroundSummary: String,
    val frostedContentScrimTitle: String,
    val frostedContentScrimSummary: String,
    val frostedSidebarScrimTitle: String,
    val frostedSidebarScrimSummary: String,
    val frostedBlurTitle: String,
    val frostedBlurSummary: String,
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
        systemAccentTitle = "系统强调色",
        systemAccentSummary = "跟随系统 / 壁纸主题色，不支持时回退调色板",
        darkModeSection = "深色模式",
        amoledTitle = "AMOLED 纯黑背景",
        amoledSummary = "纯黑像素不发光，仅深色模式生效",
        dynamicThemeSection = "动态主题",
        libraryDynamicTitle = "媒体库封面取色",
        libraryDynamicSummary = "按媒体库顶部推荐图动态切换该页主题色",
        detailDynamicTitle = "详情页封面取色",
        detailDynamicSummary = "按详情页封面动态切换该页主题色",
        pageBackgroundSection = "页面背景",
        frostedPageBackgroundTitle = "毛玻璃页面背景",
        frostedPageBackgroundSummary = "媒体库与详情页使用封面毛玻璃底；关闭后恢复纯色背景",
        frostedContentScrimTitle = "主内容区遮罩强度",
        frostedContentScrimSummary = "越低越通透、越高越实；仅毛玻璃背景开启时生效",
        frostedSidebarScrimTitle = "侧边栏遮罩强度",
        frostedSidebarScrimSummary = "侧边栏磨砂厚度，越高越实；仅毛玻璃背景开启时生效",
        frostedBlurTitle = "背景模糊度",
        frostedBlurSummary = "越低越清晰、越高越模糊；仅毛玻璃背景开启时生效",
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
        systemAccentTitle = "System accent color",
        systemAccentSummary = "Follow system / wallpaper theme color; falls back to palette when unsupported",
        darkModeSection = "Dark mode",
        amoledTitle = "AMOLED pure black",
        amoledSummary = "Pure-black pixels stay unlit; dark mode only",
        dynamicThemeSection = "Dynamic theme",
        libraryDynamicTitle = "Library cover color",
        libraryDynamicSummary = "Theme the library page from its recommendation image",
        detailDynamicTitle = "Details cover color",
        detailDynamicSummary = "Theme the details page from its cover image",
        pageBackgroundSection = "Page background",
        frostedPageBackgroundTitle = "Frosted page background",
        frostedPageBackgroundSummary = "Use frosted cover backdrops on library and details; off restores solid color",
        frostedContentScrimTitle = "Main content scrim",
        frostedContentScrimSummary = "Lower is more translucent, higher more opaque. Effective only with frosted background on",
        frostedSidebarScrimTitle = "Sidebar scrim",
        frostedSidebarScrimSummary = "Sidebar frost thickness; higher is more opaque. Effective only with frosted background on",
        frostedBlurTitle = "Backdrop blur",
        frostedBlurSummary = "Lower is sharper, higher is blurrier. Effective only with frosted background on",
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

// 遮罩强度百分比标签（0..1 → 整数百分比）。纯数字 + %，与语言无关，两分支同一实现。
fun AppearanceStrings.percentLabel(fraction: Float): String {
    val percent = (fraction * 100f).roundToInt()
    return "$percent%"
}

// 归一化区间值 ↔ 百分比整数（0~100）互转，供毛玻璃各滑块以统一百分比展示与输入。
// 遮罩为 [0,1] 直接 ×100；模糊度等非 [0,1] 区间按 (v-min)/(max-min) 归一化后 ×100。纯数值映射，与语言无关。
fun scrimAlphaToPercent(alpha: Float): Int = (alpha * 100f).roundToInt()

fun percentToScrimAlpha(percent: Int): Float = percent / 100f

fun rangeValueToPercent(value: Float, min: Float, max: Float): Int =
    (((value - min) / (max - min)) * 100f).roundToInt()

fun percentToRangeValue(percent: Int, min: Float, max: Float): Float =
    min + (percent / 100f) * (max - min)

fun AppearanceStrings.modeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.Light -> modeLight
    ThemeMode.Dark -> modeDark
    ThemeMode.Auto -> modeAuto
}

// paletteLabels 由 entries.associateWith 构建，覆盖全部枚举项，getValue 恒有值（非静默兜底）。
fun AppearanceStrings.paletteLabel(palette: ThemePalette): String = paletteLabels.getValue(palette)

// Settings 主页入口 row 的动态摘要副标题：{模式} · {色源}[ · AMOLED][ · 媒体库取色][ · 详情页取色]。
// 见 ADR-0031 §2.5「模式与色源始终显示」。色源按 Level 2 双字段互斥（§2.6）：
// dynamicColorEnabled 时为「系统强调色」，否则为调色板名；P-T6/P-T8 场景动态主题开启时追加对应片段。
fun AppearanceStrings.entrySummary(
    mode: ThemeMode,
    palette: ThemePalette,
    amoled: Boolean,
    dynamicColor: Boolean,
    libraryDynamic: Boolean,
    detailDynamic: Boolean,
    frostedPageBackground: Boolean = true,
): String = buildList {
    add(modeLabel(mode))
    add(if (dynamicColor) systemAccentTitle else paletteLabel(palette))
    if (amoled) add(amoledTitle)
    if (libraryDynamic) add(libraryDynamicTitle)
    if (detailDynamic) add(detailDynamicTitle)
    if (frostedPageBackground) add(frostedPageBackgroundTitle)
}.joinToString(summarySeparator)
