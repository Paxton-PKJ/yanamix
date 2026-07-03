package me.paxton.yanamix.feature.details

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import coil3.Image
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.playback.PlaybackUseCase
import me.paxton.yanamix.data.playback.ResolvePlaybackTargetUseCase
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.ui.foundation.theme.CoverColorExtractor
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme
import me.paxton.yanamix.ui.foundation.theme.resolveColorScheme

/**
 * 详情页路由。ADR-0031 §4.2 P-T6：当 [dynamicThemeEnabled]（由 `detailDynamicThemeEnabled` 驱动）开启时，
 * 从 `DetailsHeroBackdrop` 封面图（Backdrop>Thumbnail>Primary）提取主导色作为子树种子，经
 * [resolveColorScheme] 派生子树 [androidx.compose.material3.ColorScheme] 并用 [YanamixTheme] 包裹
 * `DetailsScreen` 子树，实现局部主题覆盖；退出子树自然恢复外层全局主题。
 *
 * - 种子色 `coverSeed` 以 [mediaRef] 为键：换媒体时重置，首次进入为 null → 用 [globalSeed]（=全局主题种子），
 *   子树主题与全局一致、无缝；首图取色成功后切到封面色。
 * - 取色失败保留上次成功种子、不回退全局（ADR-0031 §4.3）：失败时不更新 `coverSeed`，保持上次成功值或 null。
 *   这是用户显式开启动态主题后的自然行为，非隐藏兜底。
 * - AMOLED 优先由 [resolveColorScheme] 末步派生（深色 + amoled → background/surface 置黑），种子只影响着色层。
 * - [dynamicThemeEnabled] 关闭时不包主题、不发起取色（`onCoverImageLoaded` 传空实现），子树沿用全局主题。
 *
 * @param globalSeed 全局主题种子色（= app-shell `ResolvedYanamixTheme` 解析出的种子），用于首图加载前与取色失败时。
 * @param dynamicThemeEnabled 是否启用详情页封面动态主题（= `detailDynamicThemeEnabled`）。
 */
@Composable
fun DetailsRoute(
    mediaRef: MediaRef,
    playbackTargetRef: MediaRef? = null,
    mediaRepo: MediaRepository,
    playbackUseCase: PlaybackUseCase,
    resolvePlaybackTargetUseCase: ResolvePlaybackTargetUseCase,
    trackSelectionRepository: TrackSelectionRepository,
    onPlay: (MediaRef, Boolean) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onBack: () -> Unit,
    themeMode: me.paxton.yanamix.ui.foundation.theme.ThemeMode,
    systemInDark: Boolean,
    amoled: Boolean,
    globalSeed: Color,
    dynamicThemeEnabled: Boolean,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(mediaRef, playbackTargetRef) {
        DetailsStateHolder(
            mediaRepo = mediaRepo,
            playbackUseCase = playbackUseCase,
            resolvePlaybackTargetUseCase = resolvePlaybackTargetUseCase,
            trackSelectionRepository = trackSelectionRepository,
            ref = mediaRef,
            requestedPlaybackTargetRef = playbackTargetRef,
            scope = scope,
        )
    }
    val state by holder.state.collectAsState()

    // 封面取色种子：以 mediaRef 为键，换媒体重置；保留上次成功值，取色失败不回退全局（ADR-0031 §4.3）。
    var coverSeed by remember(mediaRef) { mutableStateOf<Color?>(null) }

    // 封面图加载完成回调：仅开关开启时传入（见下方 onCoverImageLoaded 传参），故此处无条件发起取色。
    // 失败保留上次种子（不更新 coverSeed）。
    val onCoverImageLoaded: (Image) -> Unit = { image ->
        scope.launch {
            val color = CoverColorExtractor.extract(image)
            if (color != null) coverSeed = color
            // 取色失败：不更新 coverSeed，保留上次成功种子或 null（null 时回退 globalSeed）。
        }
    }

    val screen = @Composable {
        DetailsScreen(
            state = state,
            onRetry = { holder.retry() },
            onPlay = onPlay,
            onPersonClick = onPersonClick,
            onSelectSeason = { holder.selectSeason(it) },
            onSelectAudioTrack = { holder.selectAudioTrack(it) },
            onSelectSubtitleTrack = { holder.selectSubtitleTrack(it) },
            onSelectSource = { holder.selectSource(it) },
            onToggleFavorite = { holder.toggleFavorite() },
            onClearFavoriteError = { holder.clearFavoriteError() },
            onBack = onBack,
            contentPadding = contentPadding,
            onCoverImageLoaded = if (dynamicThemeEnabled) onCoverImageLoaded else null,
        )
    }

    if (dynamicThemeEnabled) {
        val effectiveSeed = coverSeed ?: globalSeed
        val derivedScheme = resolveColorScheme(themeMode, systemInDark, effectiveSeed, amoled)
        YanamixTheme(colorScheme = derivedScheme) { screen() }
    } else {
        screen()
    }
}
