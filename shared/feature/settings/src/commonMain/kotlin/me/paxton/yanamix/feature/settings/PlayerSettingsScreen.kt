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
import me.paxton.yanamix.data.player.BackwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheCapacity
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerBackendChoice
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheStorageChoice
import me.paxton.yanamix.data.player.TempFileCacheLimit
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownSelectRow
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.component.YanamixSettingsRow
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.spacingM

/**
 * 「播放器」子页：播放后端选择与播放缓冲配置。
 *
 * 缓冲项按 mpv 原生 demuxer cache 模型组织，**不是多个独立缓冲池**：前向时长（`cache-secs`）与
 * 前向容量（`demuxer-max-bytes`）是同一段预读的两个并列约束、取先触达者；回退容量是
 * `demuxer-max-back-bytes`。UI 上统一称"缓冲"，映射到 mpv 时仍是同一个 demuxer cache。
 *
 * 行序：**「缓冲存储」在最前**——它决定后面哪些行出现（内存→两个容量上限；本地存储→文件上限）。
 *
 * **两个容量档位只在「缓冲存储＝内存」时展示**：开启 `cache-on-disk` 后 packet payload 写入
 * 本地临时文件，那两个 mpv 参数转而主要约束内存中的 packet metadata——同一个「128 MB」会悄然
 * 变成另一种含义。该模式下由后端使用内部常量，不暴露给用户；页面改为显示「本地存储缓冲上限」
 * （只承诺"到量停止写入"，不承诺"上限内始终有效"）。见 ADR-0048 v2.1 / v2.2。
 *
 * 生效语义：切换即持久化；**下次进入播放页时生效**（播放器实例在进入播放页时创建，不热替换
 * 正在播放的实例——避免中断当前播放，也避免"当前实例用的是哪个值"变得不可预期）。页面文案明示。
 *
 * @param backend 非 null 时显示「播放后端」分组。仅桌面装配了双后端，传 null 即整组不渲染。
 * @param cacheConfig 非 null 时显示「播放缓冲」分组。当前端的后端不消费该设置时传 null 整组不
 * 渲染（见 [PlayerSettingsRoute]），不给用户改了不生效的控件。
 * @param cacheOptions 平台默认档位表，仅用于在菜单里标注哪一档是本平台默认。
 */
@Composable
fun PlayerSettingsScreen(
    backend: PlayerBackendChoice?,
    onBackendSelected: (PlayerBackendChoice) -> Unit,
    cacheConfig: PlayerCacheConfig?,
    cacheOptions: PlayerCacheOptions,
    onForwardDurationSelected: (ForwardCacheDuration) -> Unit,
    onForwardCapacitySelected: (ForwardCacheCapacity) -> Unit,
    onBackwardCapacitySelected: (BackwardCacheCapacity) -> Unit,
    onStorageSelected: (PlayerCacheStorageChoice) -> Unit,
    onTempFileLimitSelected: (TempFileCacheLimit) -> Unit,
    engineSettings: PlayerEngineSettings? = null,
    showVideoEnhancement: Boolean = true,
    onEnhancementSelected: (VideoEnhancementMode) -> Unit = {},
    onMpvOptionsClick: () -> Unit = {},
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
                    if (showVideoEnhancement) entry { pad ->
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
                                simplifiedChinese = "mpv 子窗口：完整解码器集（含 AC3/EAC3/DTS 直解），使用其内置缓存设置",
                                english = "mpv child window: full decoder set (incl. AC3/EAC3/DTS direct decode); uses its own built-in cache settings",
                            ),
                            selected = backend == PlayerBackendChoice.Mpv,
                            onClick = { onBackendSelected(PlayerBackendChoice.Mpv) },
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                }
            }

            // ---- 播放缓冲 ----
            // 各项同属播放器的同一个 demuxer cache，故合并在一个子标题下；档位多且互斥，
            // 用折叠下拉而非平铺 RadioButton。
            //
            // 行序：**存储方式在最前**——它决定后面哪些行出现（内存→两个容量上限；本地存储→
            // 文件上限），先选介质再调该介质下的量，读者不必先看到一堆可能消失的行。
            //
            // 各项「控制什么」拆进各行 summary（一整段小字需要读者自己对应回哪一行）；
            // 「何时生效」是各项共有语义，放在分组级说一次。
            if (cacheConfig != null) {
                SettingsSectionHeader(
                    title = localizedAppText(simplifiedChinese = "播放缓冲", english = "Playback buffer"),
                )
                SectionHint(
                    localizedAppText(
                        simplifiedChinese = "切换后于下次进入播放页时生效，不影响正在进行的播放。",
                        english = "Takes effect the next time you open the player; ongoing playback is not interrupted.",
                    ),
                )
                // 本地化文案在此处取一次再传进纯 lambda：label / optionSummary 不是 @Composable，
                // 不能在其内部调用 localizedAppText。
                val defaultLabel = localizedAppText(simplifiedChinese = "默认", english = "Default")
                val memoryLabel = localizedAppText(simplifiedChinese = "内存", english = "Memory")
                val localStorageLabel = localizedAppText(simplifiedChinese = "本地存储", english = "Local storage")
                val defaults = cacheOptions.defaults
                SettingsGroup {
                    entry { pad ->
                        YanamixDropdownSelectRow(
                            title = localizedAppText(simplifiedChinese = "缓冲存储", english = "Buffer storage"),
                            summary = when (cacheConfig.storage) {
                                PlayerCacheStorageChoice.Memory -> localizedAppText(
                                    simplifiedChinese = "媒体数据保存在内存中。",
                                    english = "Media data is kept in memory.",
                                )
                                PlayerCacheStorageChoice.TempFile -> localizedAppText(
                                    simplifiedChinese = "媒体数据优先写入临时文件；达到上限或磁盘不足时改用内存，退出播放即删除。",
                                    english = "Media data is written to a temporary file first; switches to memory when the limit is reached or disk space runs low. Deleted when playback ends.",
                                )
                            },
                            options = PlayerCacheStorageChoice.entries,
                            selected = cacheConfig.storage,
                            label = { it.displayLabel(memoryLabel, localStorageLabel) },
                            onSelected = onStorageSelected,
                            optionSummary = { option -> defaultLabel.takeIf { option == defaults.storage } },
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        YanamixDropdownSelectRow(
                            title = localizedAppText(simplifiedChinese = "前向缓冲时长", english = "Forward buffer duration"),
                            summary = localizedAppText(
                                simplifiedChinese = "当前播放位置之后的缓冲时长。",
                                english = "How far ahead of the current position to read.",
                            ),
                            options = ForwardCacheDuration.entries,
                            selected = cacheConfig.forwardDuration,
                            label = { it.displayLabel() },
                            onSelected = onForwardDurationSelected,
                            optionSummary = { option -> defaultLabel.takeIf { option == defaults.forwardDuration } },
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                    // 两个容量档位只在内存模式下渲染。本地存储模式下 mpv 把 packet payload 写入
                    // 临时文件，这两个参数转而约束内存中的 packet metadata——同一个「128 MB」
                    // 会悄然变成另一种含义，继续展示即误导。该模式下后端改用内部常量
                    // （见 DesktopMediampPlatform.applyCacheSettings），不暴露给用户。
                    if (cacheConfig.storage == PlayerCacheStorageChoice.Memory) {
                        entry { pad ->
                            YanamixDropdownSelectRow(
                                title = localizedAppText(simplifiedChinese = "前向缓冲容量上限", english = "Forward buffer limit"),
                                summary = localizedAppText(
                                    // 措辞刻意点明"两者取先触达者"：这是 mpv 的实际行为（demuxer
                                    // stops as soon as one of the limits is reached），写成"保证缓存
                                    // 满指定时长"会承诺 mpv 保证不了的事。
                                    simplifiedChinese = "前向缓冲占用内存的上限，与缓冲时长取先触达者。",
                                    english = "Memory ceiling for the forward buffer. Whichever limit is hit first applies.",
                                ),
                                options = ForwardCacheCapacity.entries,
                                selected = cacheConfig.forwardCapacity,
                                label = { it.displayLabel() },
                                onSelected = onForwardCapacitySelected,
                                optionSummary = { option -> defaultLabel.takeIf { option == defaults.forwardCapacity } },
                                containerColor = Color.Transparent,
                                contentPadding = pad,
                            )
                        }
                        entry { pad ->
                            YanamixDropdownSelectRow(
                                title = localizedAppText(simplifiedChinese = "回退缓冲容量", english = "Back buffer size"),
                                summary = localizedAppText(
                                    simplifiedChinese = "已播放内容的内存保留量，决定回看仍不重新下载的内容量。",
                                    english = "How much already-played data stays in memory, so seeking back stays local.",
                                ),
                                options = BackwardCacheCapacity.entries,
                                selected = cacheConfig.backwardCapacity,
                                label = { it.displayLabel() },
                                onSelected = onBackwardCapacitySelected,
                                optionSummary = { option -> defaultLabel.takeIf { option == defaults.backwardCapacity } },
                                containerColor = Color.Transparent,
                                contentPadding = pad,
                            )
                        }
                    }
                    // 本地存储上限只在该模式下渲染，与上面两个内存容量档位互斥——
                    // 它约束的是本地临时文件的体量，与内存预算是两回事。
                    if (cacheConfig.storage == PlayerCacheStorageChoice.TempFile) {
                        entry { pad ->
                            YanamixDropdownSelectRow(
                                title = localizedAppText(simplifiedChinese = "本地存储缓冲上限", english = "Local storage limit"),
                                summary = localizedAppText(
                                    // 明确"本次播放"：文件只增不减、退出即删，不是可循环复用的
                                    // 本地缓存池。措辞不得让用户以为下次播放还能接着用。
                                    simplifiedChinese = "本次播放缓冲文件的最大体量；达到上限后停止写入，已缓冲内容仍可用。",
                                    english = "Maximum size the local buffer file may reach during this playback. Writing stops at the limit; already-buffered content stays usable.",
                                ),
                                options = TempFileCacheLimit.entries,
                                selected = cacheConfig.tempFileLimit,
                                label = { it.displayLabel() },
                                onSelected = onTempFileLimitSelected,
                                optionSummary = { option -> defaultLabel.takeIf { option == defaults.tempFileLimit } },
                                containerColor = Color.Transparent,
                                contentPadding = pad,
                            )
                        }
                    }
                }
            }

            if (engineSettings != null) {
                SettingsSectionHeader(
                    title = localizedAppText("画质与 mpv 参数", "Video quality and mpv options"),
                )
                SectionHint(localizedAppText("画质增强仅在视频小于播放区域时启用；参数在下次进入播放页时生效。", "Enhancement is enabled only when the video is smaller than the viewport; options apply next time you open the player."))
                val defaultLabel = localizedAppText("关闭", "Off")
                SettingsGroup {
                    entry { pad ->
                        YanamixDropdownSelectRow(
                            title = localizedAppText("Anime4K画质增强", "Anime4K video enhancement"),
                            summary = when (engineSettings.videoEnhancementMode) {
                                VideoEnhancementMode.Off -> defaultLabel
                                VideoEnhancementMode.Performance -> localizedAppText("性能", "Performance")
                                VideoEnhancementMode.Quality -> localizedAppText("质量", "Quality")
                            },
                            options = VideoEnhancementMode.entries,
                            selected = engineSettings.videoEnhancementMode,
                            label = { mode -> when (mode) {
                                VideoEnhancementMode.Off -> defaultLabel
                                VideoEnhancementMode.Performance -> localizedAppText("性能", "Performance")
                                VideoEnhancementMode.Quality -> localizedAppText("质量", "Quality")
                            } },
                            onSelected = onEnhancementSelected,
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        YanamixSettingsRow(
                            title = localizedAppText("自定义 mpv 参数", "Custom mpv options"),
                            summary = localizedAppText(
                                "点击编辑已保存的文本参数",
                                "Edit the saved text options",
                            ),
                            onClick = onMpvOptionsClick,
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

/** 档位展示文案。时长与容量单位为技术通用写法，两种语言一致。 */
private fun ForwardCacheDuration.displayLabel(): String = when (this) {
    ForwardCacheDuration.Sec30 -> "30 s"
    ForwardCacheDuration.Min1 -> "1 min"
    ForwardCacheDuration.Min2 -> "2 min"
    ForwardCacheDuration.Min4 -> "4 min"
    ForwardCacheDuration.Min8 -> "8 min"
}

private fun ForwardCacheCapacity.displayLabel(): String = when (this) {
    ForwardCacheCapacity.Mib64 -> "64 MB"
    ForwardCacheCapacity.Mib128 -> "128 MB"
    ForwardCacheCapacity.Mib256 -> "256 MB"
    ForwardCacheCapacity.Mib512 -> "512 MB"
    ForwardCacheCapacity.Mib1024 -> "1 GB"
}

private fun BackwardCacheCapacity.displayLabel(): String = when (this) {
    BackwardCacheCapacity.Mib64 -> "64 MB"
    BackwardCacheCapacity.Mib128 -> "128 MB"
    BackwardCacheCapacity.Mib256 -> "256 MB"
    BackwardCacheCapacity.Mib512 -> "512 MB"
}

/**
 * @param memory / @param localStorage 本地化文案，由调用方在 composable 作用域内取好传入。
 *
 * 枚举名仍是 `TempFile`（数据层与 mpv 侧的事实：一个播放结束即删除的临时文件），
 * UI 文案称「本地存储」——展示用词与技术事实各自表述，不改枚举以免动持久化键值。
 */
private fun PlayerCacheStorageChoice.displayLabel(memory: String, localStorage: String): String = when (this) {
    PlayerCacheStorageChoice.Memory -> memory
    PlayerCacheStorageChoice.TempFile -> localStorage
}

private fun TempFileCacheLimit.displayLabel(): String = when (this) {
    TempFileCacheLimit.Gib1 -> "1 GB"
    TempFileCacheLimit.Gib2 -> "2 GB"
    TempFileCacheLimit.Gib4 -> "4 GB"
    TempFileCacheLimit.Gib8 -> "8 GB"
}
