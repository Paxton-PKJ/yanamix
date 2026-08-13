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
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownSelectRow
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.spacingM

/**
 * 「播放器」子页：播放后端选择（桌面独占）与播放缓存配置（双端）。
 *
 * 缓存三项（内存前向 / 内存后向 / 磁盘上限）同属"缓存预算"且生效时机一致，合并在「播放缓存」
 * 一个子标题下；各项档位较多且互斥，用 [YanamixDropdownSelectRow] 折叠展示当前值。
 *
 * 生效语义：切换即持久化；**下次进入播放页时生效**（播放器实例在进入播放页时创建，不热替换
 * 正在播放的实例——避免中断当前播放，也避免"当前实例用的是哪个值"变得不可预期）。页面文案明示。
 *
 * @param backend 非 null 时显示「播放后端」分组。仅桌面装配了双后端，Android/TV 后端固定，
 * 传 null 即整组不渲染（镜像既有的能力缺席即隐藏口径）。
 * @param cacheOptions 平台默认档位表：可选档位两端一致，仅用于在菜单里标注哪一档是本平台默认。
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

            // ---- 播放缓存（内存缓冲 + 磁盘缓存同一分组）----
            // 三项同属"缓存预算"这一件事，且都是「下次进入播放页生效」，故合并到一个子标题下；
            // 各项档位多（5/5/6 档）且互斥，用折叠下拉而非平铺 RadioButton，避免把一组撑成 16 行。
            //
            // 说明文案拆进各行 summary 而不用分组级 SectionHint：一整段讲三件事的小字需要读者
            // 自己对应到下面哪一行，拆开后每行自解释。生效时机三行都带——它对三项都成立，
            // 只写一行等于让另两行的用户猜；省掉则用户改完设置发现当前播放没变化而困惑。
            SettingsSectionHeader(
                title = localizedAppText(simplifiedChinese = "播放缓存", english = "Playback cache"),
            )
            SectionHint(
                localizedAppText(
                    simplifiedChinese = "切换后于下次进入播放页时生效，不影响正在进行的播放。",
                    english = "Takes effect the next time you open the player; ongoing playback is not interrupted.",
                ),
            )
            // 本地化文案在此处取一次再传进纯 lambda：label / optionSummary 不是 @Composable，
            // 不能在其内部调用 localizedAppText。
            val offLabel = localizedAppText(simplifiedChinese = "不启用", english = "Off")
            val defaultLabel = localizedAppText(simplifiedChinese = "默认", english = "Default")
            val defaults = cacheOptions.defaults
            SettingsGroup {
                entry { pad ->
                    YanamixDropdownSelectRow(
                        title = localizedAppText(simplifiedChinese = "内存前向缓冲", english = "Memory forward buffer"),
                        summary = localizedAppText(
                            simplifiedChinese = "尚未播放内容的预读量。",
                            english = "How much unplayed content to read ahead. ",
                        ),
                        options = MemoryCacheSize.entries,
                        selected = cacheConfig.forward,
                        label = { it.displayLabel() },
                        onSelected = onForwardSelected,
                        optionSummary = { size -> defaultLabel.takeIf { size == defaults.forward } },
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    YanamixDropdownSelectRow(
                        title = localizedAppText(simplifiedChinese = "内存后向缓冲", english = "Memory backward buffer"),
                        summary = localizedAppText(
                            simplifiedChinese = "已播放内容的内存保留量。",
                            english = "How much already-played data stays in memory. ",
                        ),
                        options = MemoryCacheSize.entries,
                        selected = cacheConfig.backward,
                        label = { it.displayLabel() },
                        onSelected = onBackwardSelected,
                        optionSummary = { size -> defaultLabel.takeIf { size == defaults.backward } },
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    YanamixDropdownSelectRow(
                        title = localizedAppText(simplifiedChinese = "磁盘缓存上限", english = "Disk cache limit"),
                        summary = localizedAppText(
                            simplifiedChinese = "看过的部分写入临时文件，超出上限即停止写入，" +
                                "已缓存内容仍有效。退出播放即销毁。",
                            english = "Temporarily caches watched parts up to the limit. Cache is cleared when playback ends. ",
                        ),
                        options = DiskCacheLimit.entries,
                        selected = cacheConfig.diskLimit,
                        label = { it.displayLabel(offLabel) },
                        onSelected = onDiskLimitSelected,
                        optionSummary = { limit -> defaultLabel.takeIf { limit == defaults.diskLimit } },
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                    )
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
    MemoryCacheSize.Mib64 -> "64 MB"
    MemoryCacheSize.Mib128 -> "128 MB"
    MemoryCacheSize.Mib256 -> "256 MB"
    MemoryCacheSize.Mib512 -> "512 MB"
    MemoryCacheSize.Mib1024 -> "1 GB"
}

/** @param offLabel [DiskCacheLimit.Off] 的本地化文案，由调用方在 composable 作用域内取好传入。 */
private fun DiskCacheLimit.displayLabel(offLabel: String): String = when (this) {
    DiskCacheLimit.Off -> offLabel
    DiskCacheLimit.Mib256 -> "256 MB"
    DiskCacheLimit.Mib512 -> "512 MB"
    DiskCacheLimit.Gib1 -> "1 GB"
    DiskCacheLimit.Gib2 -> "2 GB"
    DiskCacheLimit.Gib4 -> "4 GB"
}
