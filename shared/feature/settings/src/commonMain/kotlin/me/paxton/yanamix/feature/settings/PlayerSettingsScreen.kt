package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import me.paxton.yanamix.data.player.DiskCacheLimit
import me.paxton.yanamix.data.player.MemoryCacheSize
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.spacingM

/**
 * 「播放器」子页：播放后端选择（桌面独占）与播放缓存配置（双端）。
 *
 * 生效语义：切换即持久化；**下次进入播放页时生效**（播放器实例在进入播放页时创建，不热替换
 * 正在播放的实例——避免中断当前播放，也避免"当前实例用的是哪个值"变得不可预期）。页面文案明示。
 *
 * @param backend 非 null 时显示「播放后端」分组。仅桌面装配了双后端，Android/TV 后端固定，
 * 传 null 即整组不渲染（镜像既有的能力缺席即隐藏口径）。
 */
@Composable
fun PlayerSettingsScreen(
    backend: PlayerBackendChoice?,
    onBackendSelected: (PlayerBackendChoice) -> Unit,
    cacheConfig: PlayerCacheConfig,
    cacheOptions: PlayerCacheOptions,
    onForwardSelected: (MemoryCacheSize) -> Unit,
    onBackwardSelected: (MemoryCacheSize) -> Unit,
    onDiskLimitSelected: (DiskCacheLimit) -> Unit,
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

            if (backend != null) {
                SettingsSectionHeader(
                    title = localizedAppText(simplifiedChinese = "播放后端", english = "Playback backend"),
                )
                SectionHint(
                    localizedAppText(
                        simplifiedChinese = "切换后于下次进入播放页时生效，不影响正在进行的播放。",
                        english = "Takes effect the next time you open the player; ongoing playback is not interrupted.",
                    ),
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

            // ---- 内存缓冲 ----
            SettingsSectionHeader(
                title = localizedAppText(simplifiedChinese = "内存缓冲", english = "Memory buffer"),
            )
            SectionHint(
                localizedAppText(
                    simplifiedChinese = "前向＝尚未播放的预读；后向＝已播放且仍保留在内存中的部分，" +
                        "决定往回拖多远还能立即播放。调整后于下次进入播放页生效。",
                    english = "Forward = read-ahead of unplayed content; backward = already-played data kept in " +
                        "memory, which decides how far back you can seek instantly. Takes effect next time you " +
                        "open the player.",
                ),
            )
            SettingsGroup {
                cacheOptions.forwardChoices.forEach { size ->
                    entry { pad ->
                        YanamixSelectionRow(
                            title = localizedAppText(
                                simplifiedChinese = "前向 ${size.displayLabel()}",
                                english = "Forward ${size.displayLabel()}",
                            ),
                            selected = cacheConfig.forward == size,
                            onClick = { onForwardSelected(size) },
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                }
            }
            SettingsGroup {
                cacheOptions.backwardChoices.forEach { size ->
                    entry { pad ->
                        YanamixSelectionRow(
                            title = localizedAppText(
                                simplifiedChinese = "后向 ${size.displayLabel()}",
                                english = "Backward ${size.displayLabel()}",
                            ),
                            selected = cacheConfig.backward == size,
                            onClick = { onBackwardSelected(size) },
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                }
            }

            // ---- 磁盘缓存 ----
            SettingsSectionHeader(
                title = localizedAppText(simplifiedChinese = "磁盘缓存", english = "Disk cache"),
            )
            SectionHint(
                localizedAppText(
                    simplifiedChinese = "把已下载内容写入临时文件，使本集看过的部分反复拖动都无需重新下载。" +
                        "达到上限后停止继续写入，已缓存内容仍可直接拖动；缓存文件在该集关闭时删除。",
                    english = "Writes downloaded data to a temporary file so re-seeking within this episode never " +
                        "downloads again. Writing stops at the limit; already-cached content stays instantly " +
                        "seekable. The file is deleted when the episode closes.",
                ),
            )
            SettingsGroup {
                DiskCacheLimit.entries.forEach { limit ->
                    entry { pad ->
                        YanamixSelectionRow(
                            title = limit.displayLabel(),
                            selected = cacheConfig.diskLimit == limit,
                            onClick = { onDiskLimitSelected(limit) },
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = spacingM),
    )
}

/** 档位展示文案。容量单位为技术通用写法，两种语言一致。 */
private fun MemoryCacheSize.displayLabel(): String = when (this) {
    MemoryCacheSize.Mib32 -> "32 MB"
    MemoryCacheSize.Mib64 -> "64 MB"
    MemoryCacheSize.Mib128 -> "128 MB"
    MemoryCacheSize.Mib256 -> "256 MB"
    MemoryCacheSize.Mib512 -> "512 MB"
    MemoryCacheSize.Mib1024 -> "1 GB"
}

@Composable
private fun DiskCacheLimit.displayLabel(): String = when (this) {
    DiskCacheLimit.Off -> localizedAppText(simplifiedChinese = "不启用", english = "Off")
    DiskCacheLimit.Gib1 -> "1 GB"
    DiskCacheLimit.Gib2 -> "2 GB"
    DiskCacheLimit.Gib4 -> "4 GB"
    DiskCacheLimit.Gib8 -> "8 GB"
}
