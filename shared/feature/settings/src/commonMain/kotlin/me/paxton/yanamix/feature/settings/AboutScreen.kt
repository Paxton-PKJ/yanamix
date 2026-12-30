package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.i18n.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 「关于」子页。四段：
 * 1. 应用标识（图标 + 名称 + 版本号）。
 * 2. 版本信息（版本号 / 运行平台 / 播放器后端 / 数据源）——运行期真实值，由 app-shell 注入。
 * 3. 技术栈（本项目的跨端构成，静态说明）。
 * 4. 开源许可入口（Licenses 行，push 进入 [OpenSourceLicensesScreen] 列表子页）。
 *
 * 本页只读、不含任何写操作与网络请求：所有内容或来自编译期常量，或来自 app-shell 已有的运行期装配信息，
 * 因此不需要 StateHolder。诊断类明细（自适应布局、平台能力、文件目录）仍归「诊断信息」页，本页不重复。
 */
@Composable
fun AboutScreen(
    info: AboutInfo,
    onNavigateToLicenses: () -> Unit,
) {
    val displayLanguage = LocalAppDisplayLanguage.current
    val strings = remember(displayLanguage) { aboutStrings(displayLanguage) }

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    Column(
        modifier = Modifier
            .formContentWidth()
            .verticalScroll(rememberScrollState())
            .testTag(AboutScreenScrollTestTag)
            // 底部预留 softShadow 外溢空间，避免末尾卡片阴影被 verticalScroll 裁切（见 SettingsScrollShadowPadding）。
            .padding(bottom = SettingsScrollShadowPadding),
    ) {
        // 页面标题已由 PageBackAction 顶栏与返回同行承载，此处只放应用标识块。
        AppIdentityHeader(appName = strings.appName, version = info.appVersion, tagline = strings.tagline)

        SettingsSectionHeader(title = strings.versionSection)
        SettingsGroup {
            entry(contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingXS)) { pad ->
                AboutInfoRow(label = strings.appVersion, value = info.appVersion, contentPadding = pad)
            }
            entry(contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingXS)) { pad ->
                AboutInfoRow(label = strings.platform, value = info.platformType, contentPadding = pad)
            }
            entry(contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingXS)) { pad ->
                AboutInfoRow(label = strings.playerBackend, value = info.playerBackend, contentPadding = pad)
            }
            entry(contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingXS)) { pad ->
                AboutInfoRow(label = strings.mediaDataSource, value = info.mediaDataSource, contentPadding = pad)
            }
        }

        SettingsSectionHeader(title = strings.techStackSection)
        Text(
            text = strings.techStackBody,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingXS),
        )

        SettingsSectionHeader(title = strings.licenseSection)
        // Licenses 入口：开源许可清单移入独立子页（列表 + 点击跳项目主页），本页只留入口。
        SettingsGroup {
            entry { pad ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(AboutLicensesEntryTestTag)
                        .clickable(onClick = onNavigateToLicenses)
                        .padding(pad),
                    horizontalArrangement = Arrangement.spacedBy(spacingM),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = strings.licensesEntry, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = strings.licensesEntrySummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(spacingL))
    }
    }
}

/** 「关于」页需要展示的运行期信息，由 app-shell 用其已有的装配诊断配置填充。 */
data class AboutInfo(
    val appVersion: String,
    val platformType: String,
    val playerBackend: String,
    val mediaDataSource: String,
)

@Composable
private fun AppIdentityHeader(
    appName: String,
    version: String,
    tagline: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingM, vertical = spacingL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Icon(
                imageVector = Icons.Filled.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(spacingM)
                    .size(40.dp),
            )
        }
        Spacer(Modifier.height(spacingS))
        Text(
            text = appName,
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = version,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(spacingXS))
        Text(
            text = tagline,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun AboutInfoRow(
    label: String,
    value: String,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingM, vertical = spacingXS),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(spacingM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

internal const val AboutScreenScrollTestTag = "about-screen-scroll"
internal const val AboutLicensesEntryTestTag = "about-licenses-entry"

internal data class AboutStrings(
    val appName: String,
    val tagline: String,
    val versionSection: String,
    val appVersion: String,
    val platform: String,
    val playerBackend: String,
    val mediaDataSource: String,
    val techStackSection: String,
    val techStackBody: String,
    val licenseSection: String,
    val licensesEntry: String,
    val licensesEntrySummary: String,
)

internal fun aboutStrings(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): AboutStrings = when (language) {
    AppDisplayLanguage.SimplifiedChinese -> AboutStrings(
        appName = "Yanamix",
        tagline = "跨平台 Emby 媒体库客户端，支持手机、平板、TV 与桌面。",
        versionSection = "版本信息",
        appVersion = "应用版本",
        platform = "运行平台",
        playerBackend = "播放器后端",
        mediaDataSource = "媒体数据源",
        techStackSection = "技术构成",
        techStackBody = "使用 Kotlin Multiplatform 与 Compose Multiplatform 共享界面与业务逻辑，" +
            "平台差异集中在 app 入口与平台能力实现；播放由 mpv 后端承担，弹幕、缓存与图片加载均为跨端实现。",
        licenseSection = "开源许可",
        licensesEntry = "Licenses",
        licensesEntrySummary = "查看第三方开源组件及其许可证，点击条目可打开项目主页",
    )
    else -> AboutStrings(
        appName = "Yanamix",
        tagline = "A cross-platform Emby client for phone, tablet, TV, and desktop.",
        versionSection = "Version",
        appVersion = "App version",
        platform = "Platform",
        playerBackend = "Player backend",
        mediaDataSource = "Media data source",
        techStackSection = "Built with",
        techStackBody = "UI and business logic are shared through Kotlin Multiplatform and Compose Multiplatform, " +
            "with platform differences confined to the app entry points and platform capability implementations. " +
            "Playback runs on the mpv backend; danmaku, caching, and image loading are all shared code.",
        licenseSection = "Open source licenses",
        licensesEntry = "Licenses",
        licensesEntrySummary = "Third-party open source components and their licenses; tap an entry to open its project page",
    )
}
