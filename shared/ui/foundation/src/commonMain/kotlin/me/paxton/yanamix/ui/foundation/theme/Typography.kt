package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.sp
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import org.jetbrains.compose.resources.Font
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.misans_bold
import yanamix.shared.ui.foundation.generated.resources.misans_medium
import yanamix.shared.ui.foundation.generated.resources.misans_regular
import yanamix.shared.ui.foundation.generated.resources.misans_semibold

/**
 * 应用字体：MiSans（小米开源黑体），随包内置于 foundation 模块的 composeResources/font 下，
 * 三端（Android / Desktop）统一。取代此前的平台默认 [FontFamily.SansSerif]。
 *
 * 内置 MiSans 四个原生字重文件，分别绑定到对应 [FontWeight]，覆盖当前 Typography 用到的全部字重：
 * - Regular → [FontWeight.Normal]（400）
 * - Medium → [FontWeight.Medium]（500）
 * - Semibold → [FontWeight.SemiBold]（600）
 * - Bold → [FontWeight.Bold]（700）
 *
 * 使用 MiSans 须在应用内注明字体（见开源许可页 OpenSourceLicensesScreen 的 MiSans 条目）。
 */
@Composable
fun rememberMiSansFontFamily(): FontFamily = FontFamily(
    Font(resource = Res.font.misans_regular, weight = FontWeight.Normal),
    Font(resource = Res.font.misans_medium, weight = FontWeight.Medium),
    Font(resource = Res.font.misans_semibold, weight = FontWeight.SemiBold),
    Font(resource = Res.font.misans_bold, weight = FontWeight.Bold),
)

/**
 * 构建应用 Typography：与原有字号 / 行高 / 字重口径完全一致，仅把 fontFamily 从 [FontFamily.SansSerif]
 * 换成传入的 MiSans [fontFamily]。抽成纯函数便于测试与复用。
 */
private fun buildYanamixTypography(fontFamily: FontFamily): Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 44.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 18.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = fontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
    ),
)

/**
 * MiSans 字体未覆盖的语言代码（经 cmap 核查：Hangul 0/11,184、Arabic 0/256、Thai 1/128）。
 * 命中这些语言时回退到平台 [FontFamily.SansSerif]，避免缺字方块且不增加安装包体积；
 * 中文、日文、拉丁与西里尔等已覆盖脚本继续使用 MiSans。
 */
private val MiSansUnsupportedLanguageCodes: Set<String> = setOf("ko", "ar", "th")

internal fun shouldUseMiSansForLocale(
    localeLanguage: String,
    displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): Boolean {
    val normalizedLocale = localeLanguage.lowercase().substringBefore('-').substringBefore('_')
    val normalizedDisplay = displayLanguage.tag.lowercase().substringBefore('-')
    return normalizedLocale !in MiSansUnsupportedLanguageCodes &&
        normalizedDisplay !in MiSansUnsupportedLanguageCodes
}

internal fun resolveYanamixFontFamily(
    miSansFontFamily: FontFamily,
    localeLanguage: String,
    displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): FontFamily = if (shouldUseMiSansForLocale(localeLanguage, displayLanguage)) {
    miSansFontFamily
} else {
    FontFamily.SansSerif
}

/**
 * 应用 Typography（默认 MiSans，对韩文/阿拉伯文/泰文按语言环境回退至平台 [FontFamily.SansSerif]）。
 * 因 Compose Resources 的 [Font] 加载为 @Composable，故 Typography 在组合期构建，供 [YanamixTheme] 装配进 MaterialTheme。
 */
@Composable
fun rememberYanamixTypography(
    localeLanguage: String = Locale.current.language,
    displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): Typography {
    val fontFamily = if (shouldUseMiSansForLocale(localeLanguage, displayLanguage)) {
        rememberMiSansFontFamily()
    } else {
        FontFamily.SansSerif
    }
    return buildYanamixTypography(fontFamily)
}

/**
 * 卡片主标题字重：海报格 / 继续观看卡 / 背景卡 / 横幅卡 / 列表行 / 库入口卡 / 详情页各卡片的
 * **条目名称**统一取 SemiBold。区块标题、对话框标题、空状态文案、设置项标签不属于本令牌范围。
 *
 * 卡片主标题走 `titleSmall`(Medium) 或 `bodyMedium`(Normal)，副标题走 `bodySmall`(Normal) + 低强调色，
 * 二者原本只差 2sp 与颜色（bodyMedium 分支连字重都相同），压在毛玻璃页面背景与详情页 hero 图上时
 * 层级不明显；加重主标题字重后与副标题拉开区分。
 *
 * 之所以做成 theme 令牌而不是各页局部常量：foundation 的公共卡片组件（MediaPoster / ContinueWatchingCard）
 * 与各 feature 自拼的卡片 caption 必须共用同一个来源，否则「统一口径」只存在于注释里，
 * 改一处另一处会静默漂移。
 *
 * MiSans 内置原生 Semibold(600) 字形并已绑定到 [FontWeight.SemiBold]（见 [rememberMiSansFontFamily]），
 * 故两端都是真实字重而非合成加粗。字重不参与行高计算，因此依赖真实卡片文字区高度搭出的等高占位
 * （LibraryRailPlaceholder，ADR-0062）无需同步调整。
 */
val cardTitleFontWeight = FontWeight.SemiBold
