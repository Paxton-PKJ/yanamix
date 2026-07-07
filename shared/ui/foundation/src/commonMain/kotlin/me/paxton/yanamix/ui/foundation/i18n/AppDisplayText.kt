package me.paxton.yanamix.ui.foundation.i18n

import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

fun localizedAppText(
    simplifiedChinese: String,
    english: String,
): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> simplifiedChinese
    else -> english
}
