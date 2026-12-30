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
import me.paxton.yanamix.ui.foundation.component.YanamixSettingsRow
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.player_settings_anime4k_title
import me.paxton.yanamix.ui.strings.player_settings_back_buffer
import me.paxton.yanamix.ui.strings.player_settings_back_buffer_summary
import me.paxton.yanamix.ui.strings.player_settings_buffer_hint
import me.paxton.yanamix.ui.strings.player_settings_buffer_section
import me.paxton.yanamix.ui.strings.player_settings_buffer_storage
import me.paxton.yanamix.ui.strings.player_settings_buffer_storage_memory_summary
import me.paxton.yanamix.ui.strings.player_settings_buffer_storage_temp_summary
import me.paxton.yanamix.ui.strings.player_settings_custom_mpv_summary
import me.paxton.yanamix.ui.strings.player_settings_custom_mpv_title
import me.paxton.yanamix.ui.strings.player_settings_default_badge
import me.paxton.yanamix.ui.strings.player_settings_engine_hint
import me.paxton.yanamix.ui.strings.player_settings_engine_section
import me.paxton.yanamix.ui.strings.player_settings_enhancement_off
import me.paxton.yanamix.ui.strings.player_settings_enhancement_performance
import me.paxton.yanamix.ui.strings.player_settings_enhancement_quality
import me.paxton.yanamix.ui.strings.player_settings_forward_duration
import me.paxton.yanamix.ui.strings.player_settings_forward_duration_summary
import me.paxton.yanamix.ui.strings.player_settings_forward_limit
import me.paxton.yanamix.ui.strings.player_settings_forward_limit_summary
import me.paxton.yanamix.ui.strings.player_settings_local_limit
import me.paxton.yanamix.ui.strings.player_settings_local_limit_summary
import me.paxton.yanamix.ui.strings.player_settings_storage_local
import me.paxton.yanamix.ui.strings.player_settings_storage_memory
import org.jetbrains.compose.resources.stringResource

/**
 * 「播放器」子页：桌面 MediaMP 的播放缓冲与引擎配置。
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
 * @param cacheConfig 非 null 时显示「播放缓冲」分组。当前端的后端不消费该设置时传 null 整组不
 * 渲染（见 [PlayerSettingsRoute]），不给用户改了不生效的控件。
 * @param cacheOptions 平台默认档位表，仅用于在菜单里标注哪一档是本平台默认。
 */
@Composable
fun PlayerSettingsScreen(
    cacheConfig: PlayerCacheConfig?,
    cacheOptions: PlayerCacheOptions,
    onForwardDurationSelected: (ForwardCacheDuration) -> Unit,
    onForwardCapacitySelected: (ForwardCacheCapacity) -> Unit,
    onBackwardCapacitySelected: (BackwardCacheCapacity) -> Unit,
    onStorageSelected: (PlayerCacheStorageChoice) -> Unit,
    onTempFileLimitSelected: (TempFileCacheLimit) -> Unit,
    engineSettings: PlayerEngineSettings? = null,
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
                    title = stringResource(Res.string.player_settings_buffer_section),
                )
                SectionHint(
                    stringResource(Res.string.player_settings_buffer_hint),
                )
                // 本地化文案在此处取一次再传进纯 lambda：label / optionSummary 不是 @Composable，
                // 不能在其内部调用 stringResource。
                val defaultLabel = stringResource(Res.string.player_settings_default_badge)
                val memoryLabel = stringResource(Res.string.player_settings_storage_memory)
                val localStorageLabel = stringResource(Res.string.player_settings_storage_local)
                val defaults = cacheOptions.defaults
                SettingsGroup {
                    entry { pad ->
                        YanamixDropdownSelectRow(
                            title = stringResource(Res.string.player_settings_buffer_storage),
                            summary = when (cacheConfig.storage) {
                                PlayerCacheStorageChoice.Memory -> stringResource(Res.string.player_settings_buffer_storage_memory_summary)
                                PlayerCacheStorageChoice.TempFile -> stringResource(Res.string.player_settings_buffer_storage_temp_summary)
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
                            title = stringResource(Res.string.player_settings_forward_duration),
                            summary = stringResource(Res.string.player_settings_forward_duration_summary),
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
                                title = stringResource(Res.string.player_settings_forward_limit),
                                summary = stringResource(Res.string.player_settings_forward_limit_summary),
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
                                title = stringResource(Res.string.player_settings_back_buffer),
                                summary = stringResource(Res.string.player_settings_back_buffer_summary),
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
                                title = stringResource(Res.string.player_settings_local_limit),
                                summary = stringResource(Res.string.player_settings_local_limit_summary),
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
                    title = stringResource(Res.string.player_settings_engine_section),
                )
                SectionHint(stringResource(Res.string.player_settings_engine_hint))
                val offLabel = stringResource(Res.string.player_settings_enhancement_off)
                val performanceLabel = stringResource(Res.string.player_settings_enhancement_performance)
                val qualityLabel = stringResource(Res.string.player_settings_enhancement_quality)
                SettingsGroup {
                    entry { pad ->
                        YanamixDropdownSelectRow(
                            title = stringResource(Res.string.player_settings_anime4k_title),
                            summary = when (engineSettings.videoEnhancementMode) {
                                VideoEnhancementMode.Off -> offLabel
                                VideoEnhancementMode.Performance -> performanceLabel
                                VideoEnhancementMode.Quality -> qualityLabel
                            },
                            options = VideoEnhancementMode.entries,
                            selected = engineSettings.videoEnhancementMode,
                            label = { mode -> when (mode) {
                                VideoEnhancementMode.Off -> offLabel
                                VideoEnhancementMode.Performance -> performanceLabel
                                VideoEnhancementMode.Quality -> qualityLabel
                            } },
                            onSelected = onEnhancementSelected,
                            containerColor = Color.Transparent,
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        YanamixSettingsRow(
                            title = stringResource(Res.string.player_settings_custom_mpv_title),
                            summary = stringResource(Res.string.player_settings_custom_mpv_summary),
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
