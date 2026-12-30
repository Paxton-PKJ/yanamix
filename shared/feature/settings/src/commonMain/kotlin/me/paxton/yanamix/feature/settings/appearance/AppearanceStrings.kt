package me.paxton.yanamix.feature.settings.appearance

import androidx.compose.runtime.Composable
import kotlin.math.roundToInt
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.appearance_amoled_summary
import me.paxton.yanamix.ui.strings.appearance_amoled_title
import me.paxton.yanamix.ui.strings.appearance_color_source_section
import me.paxton.yanamix.ui.strings.appearance_dark_mode_section
import me.paxton.yanamix.ui.strings.appearance_detail_dynamic_summary
import me.paxton.yanamix.ui.strings.appearance_detail_dynamic_title
import me.paxton.yanamix.ui.strings.appearance_dynamic_theme_section
import me.paxton.yanamix.ui.strings.appearance_frosted_bg_summary
import me.paxton.yanamix.ui.strings.appearance_frosted_bg_title
import me.paxton.yanamix.ui.strings.appearance_frosted_blur_summary
import me.paxton.yanamix.ui.strings.appearance_frosted_blur_title
import me.paxton.yanamix.ui.strings.appearance_frosted_content_scrim_summary
import me.paxton.yanamix.ui.strings.appearance_frosted_content_scrim_title
import me.paxton.yanamix.ui.strings.appearance_frosted_sidebar_scrim_summary
import me.paxton.yanamix.ui.strings.appearance_frosted_sidebar_scrim_title
import me.paxton.yanamix.ui.strings.appearance_library_dynamic_summary
import me.paxton.yanamix.ui.strings.appearance_library_dynamic_title
import me.paxton.yanamix.ui.strings.appearance_mode_auto
import me.paxton.yanamix.ui.strings.appearance_mode_dark
import me.paxton.yanamix.ui.strings.appearance_mode_light
import me.paxton.yanamix.ui.strings.appearance_page_background_section
import me.paxton.yanamix.ui.strings.appearance_palette_amber
import me.paxton.yanamix.ui.strings.appearance_palette_blue
import me.paxton.yanamix.ui.strings.appearance_palette_cyan
import me.paxton.yanamix.ui.strings.appearance_palette_green
import me.paxton.yanamix.ui.strings.appearance_palette_indigo
import me.paxton.yanamix.ui.strings.appearance_palette_label
import me.paxton.yanamix.ui.strings.appearance_palette_orange
import me.paxton.yanamix.ui.strings.appearance_palette_pink
import me.paxton.yanamix.ui.strings.appearance_palette_purple
import me.paxton.yanamix.ui.strings.appearance_palette_red
import me.paxton.yanamix.ui.strings.appearance_palette_rose
import me.paxton.yanamix.ui.strings.appearance_palette_teal
import me.paxton.yanamix.ui.strings.appearance_palette_yellow
import me.paxton.yanamix.ui.strings.appearance_system_accent_summary
import me.paxton.yanamix.ui.strings.appearance_system_accent_title
import me.paxton.yanamix.ui.strings.appearance_theme_mode_section
import me.paxton.yanamix.ui.strings.appearance_title
import org.jetbrains.compose.resources.stringResource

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

@Composable
fun appearanceStrings(): AppearanceStrings = AppearanceStrings(
    screenTitle = stringResource(Res.string.appearance_title),
    entryTitle = stringResource(Res.string.appearance_title),
    themeModeSection = stringResource(Res.string.appearance_theme_mode_section),
    modeLight = stringResource(Res.string.appearance_mode_light),
    modeDark = stringResource(Res.string.appearance_mode_dark),
    modeAuto = stringResource(Res.string.appearance_mode_auto),
    colorSourceSection = stringResource(Res.string.appearance_color_source_section),
    paletteSectionLabel = stringResource(Res.string.appearance_palette_label),
    paletteLabels = paletteLabels(),
    systemAccentTitle = stringResource(Res.string.appearance_system_accent_title),
    systemAccentSummary = stringResource(Res.string.appearance_system_accent_summary),
    darkModeSection = stringResource(Res.string.appearance_dark_mode_section),
    amoledTitle = stringResource(Res.string.appearance_amoled_title),
    amoledSummary = stringResource(Res.string.appearance_amoled_summary),
    dynamicThemeSection = stringResource(Res.string.appearance_dynamic_theme_section),
    libraryDynamicTitle = stringResource(Res.string.appearance_library_dynamic_title),
    libraryDynamicSummary = stringResource(Res.string.appearance_library_dynamic_summary),
    detailDynamicTitle = stringResource(Res.string.appearance_detail_dynamic_title),
    detailDynamicSummary = stringResource(Res.string.appearance_detail_dynamic_summary),
    pageBackgroundSection = stringResource(Res.string.appearance_page_background_section),
    frostedPageBackgroundTitle = stringResource(Res.string.appearance_frosted_bg_title),
    frostedPageBackgroundSummary = stringResource(Res.string.appearance_frosted_bg_summary),
    frostedContentScrimTitle = stringResource(Res.string.appearance_frosted_content_scrim_title),
    frostedContentScrimSummary = stringResource(Res.string.appearance_frosted_content_scrim_summary),
    frostedSidebarScrimTitle = stringResource(Res.string.appearance_frosted_sidebar_scrim_title),
    frostedSidebarScrimSummary = stringResource(Res.string.appearance_frosted_sidebar_scrim_summary),
    frostedBlurTitle = stringResource(Res.string.appearance_frosted_blur_title),
    frostedBlurSummary = stringResource(Res.string.appearance_frosted_blur_summary),
    summarySeparator = " · ",
)

@Composable
private fun paletteLabels(): Map<ThemePalette, String> =
    ThemePalette.entries.associateWith { palette -> resolvePaletteLabel(palette) }

@Composable
private fun resolvePaletteLabel(palette: ThemePalette): String = when (palette) {
    ThemePalette.Blue -> stringResource(Res.string.appearance_palette_blue)
    ThemePalette.Purple -> stringResource(Res.string.appearance_palette_purple)
    ThemePalette.Green -> stringResource(Res.string.appearance_palette_green)
    ThemePalette.Red -> stringResource(Res.string.appearance_palette_red)
    ThemePalette.Orange -> stringResource(Res.string.appearance_palette_orange)
    ThemePalette.Yellow -> stringResource(Res.string.appearance_palette_yellow)
    ThemePalette.Pink -> stringResource(Res.string.appearance_palette_pink)
    ThemePalette.Cyan -> stringResource(Res.string.appearance_palette_cyan)
    ThemePalette.Indigo -> stringResource(Res.string.appearance_palette_indigo)
    ThemePalette.Teal -> stringResource(Res.string.appearance_palette_teal)
    ThemePalette.Amber -> stringResource(Res.string.appearance_palette_amber)
    ThemePalette.Rose -> stringResource(Res.string.appearance_palette_rose)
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
