package me.paxton.yanamix.ui.foundation.theme

import androidx.compose.ui.graphics.Color

// -- Dark theme semantic color tokens --

// Primary brand
val ColorPrimary = Color(0xFF7C9FF5)
val ColorOnPrimary = Color(0xFF0A1A3A)
val ColorPrimaryContainer = Color(0xFF1E3A6E)
val ColorOnPrimaryContainer = Color(0xFFD6E2FF)

// Secondary
val ColorSecondary = Color(0xFFB0C6FF)
val ColorOnSecondary = Color(0xFF0A1F4A)
val ColorSecondaryContainer = Color(0xFF233A6A)
val ColorOnSecondaryContainer = Color(0xFFDBE4FF)

// Tertiary
val ColorTertiary = Color(0xFF8CC8E6)
val ColorOnTertiary = Color(0xFF00293D)
val ColorTertiaryContainer = Color(0xFF004D6E)
val ColorOnTertiaryContainer = Color(0xFFBFE8FF)

// Surfaces
val ColorSurface = Color(0xFF111318)
val ColorSurfaceVariant = Color(0xFF1E2025)
val ColorSurfaceDim = Color(0xFF0D0F13)
val ColorOnSurface = Color(0xFFE2E2E6)
val ColorOnSurfaceVariant = Color(0xFFC4C6D0)

// Background
val ColorBackground = Color(0xFF0D0F13)
val ColorOnBackground = Color(0xFFE2E2E6)

// Error
val ColorError = Color(0xFFFFB4AB)
val ColorOnError = Color(0xFF690005)
val ColorErrorContainer = Color(0xFF93000A)
val ColorOnErrorContainer = Color(0xFFFFDAD6)

// Success / Warning / Info (Dark surface foregrounds, >= 4.5:1 on dark surfaces & TintedChip)
val ColorSuccess = Color(0xFF6FCF97)
val ColorWarning = Color(0xFFFFCA62)
val ColorInfo = Color(0xFF8CC8FF)

// Favorite brand red paired for dark/light surfaces (>= 3:1 non-text contrast)
val ColorFavoriteDark = Color(0xFFFF6B6B)
val ColorFavoriteLight = Color(0xFFC62828)

// Shared overlay scrims (>= 0.72f dark scrim guarantees >= 4.5:1 white text and >= 3:1 icons over pure white)
val PlayerHudScrimColor = Color.Black.copy(alpha = 0.74f)
val CardCornerButtonScrimColor = Color.Black.copy(alpha = 0.72f)

// Outline
val ColorOutline = Color(0xFF8E9099)
val ColorOutlineVariant = Color(0xFF44474F)

// -- Light theme semantic color tokens (v1.1: 补齐 Level 1 浅色基础方案) --

val ColorPrimaryLight = Color(0xFF2E58BF)
val ColorOnPrimaryLight = Color(0xFFFFFFFF)
val ColorPrimaryContainerLight = Color(0xFFDDE6FF)
val ColorOnPrimaryContainerLight = Color(0xFF001A47)

val ColorSecondaryLight = Color(0xFF3B4E7A)
val ColorOnSecondaryLight = Color(0xFFFFFFFF)
val ColorSecondaryContainerLight = Color(0xFFDDE4FF)
val ColorOnSecondaryContainerLight = Color(0xFF10193B)

val ColorTertiaryLight = Color(0xFF06617E)
val ColorOnTertiaryLight = Color(0xFFFFFFFF)
val ColorTertiaryContainerLight = Color(0xFFB8E9FF)
val ColorOnTertiaryContainerLight = Color(0xFF001E2A)

// v1.2: 浅色背景与容器调整为三层明度阶梯（侧边栏 L*≈95 → 背景 L*≈97 → 容器 L*≈99）
// surface 系（侧边栏层，L*≈95 极浅灰）：手工基础方案，seed != null 时由 resolveColorScheme 二次调整
val ColorSurfaceLight = Color(0xFFF3F3F5)
val ColorSurfaceVariantLight = Color(0xFFE1E2EC)
val ColorSurfaceDimLight = Color(0xFFDCDAE0)
val ColorOnSurfaceLight = Color(0xFF1B1B1F)
val ColorOnSurfaceVariantLight = Color(0xFF44474F)

// background（页面背景，L*≈97 极浅灰）：手工基础方案，seed != null 时由 resolveColorScheme 二次调整
val ColorBackgroundLight = Color(0xFFF8F8FA)
val ColorOnBackgroundLight = Color(0xFF1B1B1F)

val ColorErrorLight = Color(0xFFBA1A1A)
val ColorOnErrorLight = Color(0xFFFFFFFF)
val ColorErrorContainerLight = Color(0xFFFFDAD6)
val ColorOnErrorContainerLight = Color(0xFF410002)

// Success / Warning / Info / Error (Light surface foregrounds, >= 4.5:1 on light surfaces & TintedChip)
val ColorSuccessLight = Color(0xFF1B5E20)
val ColorWarningLight = Color(0xFF8A4300)
val ColorInfoLight = Color(0xFF0B57A4)
val ColorSemanticErrorLight = Color(0xFF9E1515)

val ColorOutlineLight = Color(0xFF74777F)
val ColorOutlineVariantLight = Color(0xFFC4C6D0)
