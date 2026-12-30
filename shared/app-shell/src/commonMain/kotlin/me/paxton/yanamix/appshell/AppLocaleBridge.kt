package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.LocalAppLocale

/**
 * 供各平台应用入口订阅当前生效展示语言的 BCP-47 标签，避免应用入口模块直接依赖 `shared:domain`。
 */
@Composable
fun rememberActiveAppLocaleTag(settingsRepository: SettingsRepository): String {
    val language by settingsRepository.resolvedDisplayLanguage.collectAsState()
    SideEffect {
        AppLanguageSettings.updateCurrentDisplayLanguage(language)
    }
    return language.tag
}

/**
 * 在平台入口根部向 Compose 树提供 [LocalAppLocale]，与各平台的系统 Locale 桥接同步生效。
 */
@Composable
fun ProvideAppLocale(
    localeTag: String,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAppLocale provides localeTag, content = content)
}
