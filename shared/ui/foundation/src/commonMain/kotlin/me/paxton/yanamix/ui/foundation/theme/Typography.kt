package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
 * 应用 Typography（MiSans）。因 Compose Resources 的 [Font] 加载为 @Composable，
 * 故 Typography 改由本 @Composable 在组合期构建，供 [YanamixTheme] 装配进 MaterialTheme。
 */
@Composable
fun rememberYanamixTypography(): Typography = buildYanamixTypography(rememberMiSansFontFamily())
