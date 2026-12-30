package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.i18n.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 「开源许可」子页（从关于页 push 进入）。
 *
 * 以列表展示本项目实际依赖的第三方开源组件：名称 + 许可证标签 + 项目主页 URL；
 * 点击条目经 [LocalUriHandler] 打开对应项目主页，打开失败显式展示错误（不伪装成功），
 * 模式与 PersonDetailsScreen 外部链接一致。列表下方保留 libmpv native 栈的 LGPL 动态链接声明。
 *
 * 清单只登记实际依赖（对照 `gradle/libs.versions.toml` 与 mpv 后端 native 产物），不登记版本号——
 * 版本随 catalog 变动，写在此处会静默漂移。
 */
@Composable
fun OpenSourceLicensesScreen() {
    val displayLanguage = LocalAppDisplayLanguage.current
    val strings = remember(displayLanguage) { openSourceLicensesStrings(displayLanguage) }
    val uriHandler = LocalUriHandler.current
    var linkError by remember { mutableStateOf<String?>(null) }

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    Column(
        modifier = Modifier
            .formContentWidth()
            .verticalScroll(rememberScrollState())
            .testTag(OpenSourceLicensesScrollTestTag),
    ) {
        // 页面标题已由 PageBackAction 顶栏与返回同行承载。
        Text(
            text = strings.intro,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
        )

        // 打开失败显式展示错误信息，不伪装成功。
        linkError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = spacingM, vertical = spacingXS),
            )
        }

        SettingsGroup {
            OpenSourceLicenses.forEachIndexed { index, entry ->
                entry { pad ->
                    OpenSourceLicenseRow(
                        entry = entry,
                        onClick = { linkError = openProjectPage(uriHandler, entry.url, strings) },
                        contentPadding = pad,
                    )
                }
            }
        }

        // libmpv native 栈（libmpv / FFmpeg / libplacebo）共用的 LGPL 动态链接声明。
        Text(
            text = strings.lgplNote,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
        )

        Spacer(Modifier.height(spacingL))
    }
    }
}

@Composable
private fun OpenSourceLicenseRow(
    entry: OpenSourceLicense,
    onClick: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingM, vertical = spacingS),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(openSourceLicenseRowTestTag(entry))
            .clickable(onClick = onClick)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = entry.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = entry.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Text(
                text = entry.license,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = spacingXS, vertical = 2.dp),
            )
        }
    }
}

private fun openProjectPage(
    uriHandler: UriHandler,
    url: String,
    strings: OpenSourceLicensesStrings,
): String? = try {
    uriHandler.openUri(url)
    null
} catch (error: Throwable) {
    "${strings.openFailed}${error.message ?: url}"
}

internal const val OpenSourceLicensesScrollTestTag = "open-source-licenses-scroll"

internal fun openSourceLicenseRowTestTag(entry: OpenSourceLicense): String =
    "open-source-license-row:${entry.name}"

/** 第三方开源组件条目：名称 + 许可证 + 项目主页。 */
internal data class OpenSourceLicense(
    val name: String,
    val license: String,
    val url: String,
)

internal val OpenSourceLicenses: List<OpenSourceLicense> = listOf(
    // 界面字体署名：MiSans 采用小米官方《MiSans 字体知识产权许可协议》，允许免费商用但要求注明字体，
    // 故列为清单首条并在 intro 文案中显式点出（满足「使用该字体需在应用中注明」的许可要求）。
    OpenSourceLicense("MiSans", "MiSans Font License", "https://hyperos.mi.com/font"),
    OpenSourceLicense("Kotlin / Kotlin Multiplatform", "Apache-2.0", "https://kotlinlang.org"),
    OpenSourceLicense("Compose Multiplatform", "Apache-2.0", "https://github.com/JetBrains/compose-multiplatform"),
    OpenSourceLicense("kotlinx.coroutines", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines"),
    OpenSourceLicense("kotlinx.serialization", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization"),
    OpenSourceLicense("Ktor", "Apache-2.0", "https://ktor.io"),
    OpenSourceLicense("Koin", "Apache-2.0", "https://insert-koin.io"),
    OpenSourceLicense("SQLDelight", "Apache-2.0", "https://github.com/sqldelight/sqldelight"),
    OpenSourceLicense("Coil", "Apache-2.0", "https://github.com/coil-kt/coil"),
    OpenSourceLicense("MaterialKolor", "MIT", "https://github.com/jordond/MaterialKolor"),
    OpenSourceLicense("Reorderable", "Apache-2.0", "https://github.com/Calvin-LL/Reorderable"),
    OpenSourceLicense("JNA", "Apache-2.0 / LGPL-2.1-or-later", "https://github.com/java-native-access/jna"),
    OpenSourceLicense("MingCute Icons", "Apache-2.0", "https://github.com/mingcute-design/mingcute-icons"),
    OpenSourceLicense("mpv / libmpv", "LGPL-2.1-or-later", "https://mpv.io"),
    OpenSourceLicense("FFmpeg", "LGPL-2.1-or-later", "https://ffmpeg.org"),
    OpenSourceLicense("libplacebo", "LGPL-2.1-or-later", "https://code.videolan.org/videolan/libplacebo"),
)

internal data class OpenSourceLicensesStrings(
    val intro: String,
    val lgplNote: String,
    val openFailed: String,
)

internal fun openSourceLicensesStrings(
    language: AppDisplayLanguage = AppLanguageSettings.currentDisplayLanguage,
): OpenSourceLicensesStrings =
    when (language) {
        AppDisplayLanguage.SimplifiedChinese -> OpenSourceLicensesStrings(
            intro = "本应用界面字体采用 MiSans（小米公司版权所有），并使用了以下开源组件，谨此致谢。" +
                "点击条目可打开对应项目主页。",
            lgplNote = "libmpv、FFmpeg 与 libplacebo 以动态链接方式使用自构建 LGPL 产物，未修改其源码。",
            openFailed = "无法打开链接：",
        )
        else -> OpenSourceLicensesStrings(
            intro = "The UI font of this app is MiSans (© Xiaomi). This app also uses the following open " +
                "source components. Thanks to their authors. Tap an entry to open its project page.",
            lgplNote = "libmpv, FFmpeg, and libplacebo are used as dynamically linked, self-built LGPL artifacts, " +
                "without source modifications.",
            openFailed = "Failed to open link: ",
        )
    }
