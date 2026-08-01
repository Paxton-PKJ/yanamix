package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

/**
 * 「播放器」子页：桌面播放后端选择（MediaMP Compose 画布 / mpv 子窗口）。
 *
 * 生效语义：切换即持久化；**下次进入播放页时生效**（播放器实例在进入播放页时创建，
 * 不热替换正在播放的实例——避免中断当前播放）。页面文案明示该语义。
 */
@Composable
fun PlayerBackendSettingsScreen(
    backend: PlayerBackendChoice,
    onBackendSelected: (PlayerBackendChoice) -> Unit,
) {
    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
        Column(
            modifier = Modifier
                .formContentWidth()
                .verticalScroll(rememberScrollState())
                // 底部预留 softShadow 外溢空间，避免末尾卡片阴影被 verticalScroll 裁切（见 SettingsScrollShadowPadding）。
                .padding(bottom = SettingsScrollShadowPadding),
        ) {
            // 页面标题已上移至 PageBackAction 顶栏与返回同行。

            SettingsSectionHeader(
                title = localizedAppText(simplifiedChinese = "播放后端", english = "Playback backend"),
            )
            Text(
                text = localizedAppText(
                    simplifiedChinese = "切换后于下次进入播放页时生效，不影响正在进行的播放。",
                    english = "Takes effect the next time you open the player; ongoing playback is not interrupted.",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = spacingM),
            )

            SettingsGroup {
                entry { pad ->
                    YanamixSelectionRow(
                        title = localizedAppText(simplifiedChinese = "MediaMP（推荐）", english = "MediaMP (recommended)"),
                        summary = localizedAppText(
                            simplifiedChinese = "mpv Render API：视频渲染在主窗口内，窗口交互与全屏更流畅",
                            english = "mpv Render API: video renders inside the main window with smoother window interactions",
                        ),
                        selected = backend == PlayerBackendChoice.Mediamp,
                        onClick = { onBackendSelected(PlayerBackendChoice.Mediamp) },
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    YanamixSelectionRow(
                        title = localizedAppText(simplifiedChinese = "mpv（经典）", english = "mpv (classic)"),
                        summary = localizedAppText(
                            simplifiedChinese = "mpv 子窗口：完整解码器集（含 AC3/EAC3/DTS 直解），本地直连场景更省流",
                            english = "mpv child window: full decoder set (incl. AC3/EAC3/DTS direct decode) for direct play",
                        ),
                        selected = backend == PlayerBackendChoice.Mpv,
                        onClick = { onBackendSelected(PlayerBackendChoice.Mpv) },
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                    )
                }
            }
        }
    }
}
