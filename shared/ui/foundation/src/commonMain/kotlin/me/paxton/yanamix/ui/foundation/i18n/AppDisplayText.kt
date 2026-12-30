package me.paxton.yanamix.ui.foundation.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

val LocalAppDisplayLanguage: ProvidableCompositionLocal<AppDisplayLanguage> =
    staticCompositionLocalOf { AppLanguageSettings.currentDisplayLanguage }

val LocalAppLocale: ProvidableCompositionLocal<String> =
    staticCompositionLocalOf { AppLanguageSettings.currentDisplayLanguage.tag }

@Composable
fun localizedAppText(
    simplifiedChinese: String,
    english: String,
): String = localizedAppText(
    language = LocalAppDisplayLanguage.current,
    simplifiedChinese = simplifiedChinese,
    english = english,
)

fun localizedAppText(
    language: AppDisplayLanguage,
    simplifiedChinese: String,
    english: String,
): String = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> simplifiedChinese
    else -> english
}

fun currentLocalizedAppText(
    simplifiedChinese: String,
    english: String,
): String = localizedAppText(
    language = AppLanguageSettings.currentDisplayLanguage,
    simplifiedChinese = simplifiedChinese,
    english = english,
)
