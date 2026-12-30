package me.paxton.yanamix.feature.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.EpisodeSummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * 详情页顶部大图未就绪时的占位底测试。
 *
 * 与媒体库推荐区 hero 同一问题（见 `LibraryRecommendationHeroPlaceholderDesktopTest`）：整窗毛玻璃底铺在
 * 页面之下，hero 若在图片未就绪时铺不透明 `surfaceVariant`，进入详情页就变成「上一页的毛玻璃底 →
 * 突然一块纯色 → 图到了才换成本片背景」。
 *
 * 用**无任何图片**的 detail（`images` 默认空）构造「图片永远不就绪」这一稳定状态，不触发任何图片加载。
 */
@OptIn(ExperimentalTestApi::class)
class DetailsHeroPlaceholderDesktopTest {

    private val detail = MediaDetail(
        ref = MediaRef(ServerId("server-1"), MediaId("media-1")),
        title = "测试影片",
        type = MediaType.Movie,
    )

    @Test
    fun frostedPageLetsTheWindowBackdropShowThroughWhileTheHeroImageIsNotReady() = runComposeUiTest {
        setContent { HeroUnderTest(frostedPageBackgroundEnabled = true) }
        waitForIdle()

        assertEquals(
            BackdropStandIn.toArgb(),
            heroTopPixel(),
            "毛玻璃态 hero 图未就绪时不得铺任何底，应透出下方整窗毛玻璃背景",
        )
    }

    @Test
    fun solidPageKeepsTheOpaquePlaceholderWhileTheHeroImageIsNotReady() = runComposeUiTest {
        setContent { HeroUnderTest(frostedPageBackgroundEnabled = false) }
        waitForIdle()

        assertEquals(
            lightColorScheme().surfaceVariant.toArgb(),
            heroTopPixel(),
            "关闭毛玻璃时页面自绘纯色底，hero 占位底保持原有不透明 surfaceVariant",
        )
    }

    /**
     * 取窗口上部中央一点。
     *
     * hero 占页面上方 55%，取 10% 高度即落在 hero 背景层内，且避开三处会自己画东西的地方：
     * hero 底部的 logo / 信息区、hero 底边渐变（[DetailsHeroEdgeGradient] 毛玻璃态自 45% 起、
     * 纯色态自 35% 起才非透明）、以及左上角悬浮按钮（取横向中点即可避开）。
     *
     * 不按节点取图：无图片时 hero 里根本没有可命中的图片节点（正是本测试要覆盖的状态）。
     */
    private fun ComposeUiTest.heroTopPixel(): Int {
        val root = onRoot().captureToImage().toAwtImage()
        return root.getRGB(root.width / 2, root.height / 10)
    }

    /**
     * 主按钮（详情主体已看）的无障碍描述：与生产同一 `AppDisplayLanguage` 分支抄写，
     * 不引用生产私有函数；集卡片（「标记本集已看」）与季卡片（「标记此季已看：…」）描述与本标签不同，
     * 因此按本标签命中的必是主按钮。
     */
    private fun primaryWatchedContentDescription(isWatched: Boolean): String =
        when (AppLanguageSettings.defaultDisplayLanguage) {
            AppDisplayLanguage.SimplifiedChinese ->
                if (isWatched) "已看，点击取消标记" else "标记已看"
            else -> if (isWatched) "Watched — tap to clear" else "Mark as watched"
        }

    /**
     * 根与集已看态相反的剧集夹具：用来证明主按钮读主体、集卡片按钮读该集。
     * 根 watchedState 必须挂在根自身 ref/mediaId 上（userId 固定 user-1），不得复制集身份。
     */
    private fun seriesDetail(rootStatus: WatchStatus, episodeStatus: WatchStatus): MediaDetail {
        val serverId = ServerId("server-1")
        val seriesRef = MediaRef(serverId, MediaId("series-1"))
        return MediaDetail(
            ref = seriesRef,
            title = "测试剧集",
            type = MediaType.Series,
            seasons = listOf(SeasonSummary(MediaId("season-1"), "第一季", seasonNumber = 1)),
            episodes = listOf(
                EpisodeSummary(
                    id = MediaId("e1"),
                    title = "第 1 集",
                    seasonNumber = 1,
                    episodeNumber = 1,
                    watchedState = WatchedState(serverId, UserId("user-1"), MediaId("e1"), episodeStatus),
                ),
            ),
            watchedState = WatchedState(serverId, UserId("user-1"), seriesRef.mediaId, rootStatus),
        )
    }

    @Test
    fun primaryWatchedButtonUsesSeriesStateNotPlaybackEpisode() = runComposeUiTest {
        val series = seriesDetail(rootStatus = WatchStatus.Unwatched, episodeStatus = WatchStatus.Watched)
        val episodeRef = MediaRef(series.ref.serverId, MediaId("e1"))
        var toggleCount = 0
        setContent {
            HeroUnderTest(
                frostedPageBackgroundEnabled = true,
                state = DetailsUiState.Content(
                    detail = series,
                    selectedSeasonNumber = 1,
                    seasonEpisodes = series.episodes,
                    playbackTargetRef = episodeRef,
                    selectedEpisodeRef = episodeRef,
                ),
                onToggleWatched = { toggleCount++ },
            )
        }
        waitForIdle()

        // 主体未看、当前播放目标集已看：主按钮必须显示主体态（未看）——生产若改回播放目标优先，
        // 这里会找不到「标记已看」而失败。
        onNodeWithContentDescription(primaryWatchedContentDescription(isWatched = false), useUnmergedTree = true)
            .assertIsDisplayed()
            .performClick()
        waitForIdle()

        assertEquals(1, toggleCount, "点击详情主体主按钮应触发一次回调")
    }

    @Test
    fun primaryWatchedButtonStaysWatchedWithUnwatchedSelectedEpisode() = runComposeUiTest {
        val series = seriesDetail(rootStatus = WatchStatus.Watched, episodeStatus = WatchStatus.Unwatched)
        val episodeRef = MediaRef(series.ref.serverId, MediaId("e1"))
        var toggleCount = 0
        setContent {
            HeroUnderTest(
                frostedPageBackgroundEnabled = true,
                state = DetailsUiState.Content(
                    detail = series,
                    selectedSeasonNumber = 1,
                    seasonEpisodes = series.episodes,
                    playbackTargetRef = episodeRef,
                    selectedEpisodeRef = episodeRef,
                ),
                onToggleWatched = { toggleCount++ },
            )
        }
        waitForIdle()

        // 主体已看、当前播放目标集未看：主按钮必须保持已看态。
        onNodeWithContentDescription(primaryWatchedContentDescription(isWatched = true), useUnmergedTree = true)
            .assertIsDisplayed()
            .performClick()
        waitForIdle()

        assertEquals(1, toggleCount, "点击详情主体主按钮应触发一次回调")
    }

    @Composable
    private fun HeroUnderTest(
        frostedPageBackgroundEnabled: Boolean,
        state: DetailsUiState.Content = DetailsUiState.Content(detail = detail),
        onToggleWatched: () -> Unit = {},
    ) {
        // 站位色代表「导航壳铺在页面之下的整窗毛玻璃底」：本模块测不到真正的壳层背景层，
        // 但只要 hero 不铺自己的底，取到的就是它。
        Box(Modifier.fillMaxSize().background(BackdropStandIn)) {
            MaterialTheme(colorScheme = lightColorScheme()) {
                DetailsScreen(
                    state = state,
                    onRetry = {},
                    onRefresh = {},
                    onPlay = { _, _, _ -> },
                    onPersonClick = {},
                    onSelectSeason = {},
                    onSelectEpisode = {},
                    onSelectAudioTrack = {},
                    onSelectSubtitleTrack = {},
                    onSelectSource = {},
                    onToggleFavorite = {},
                    onClearFavoriteError = {},
                    onToggleWatched = onToggleWatched,
                    onClearWatchedError = {},
                    onBack = {},
                    frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                )
            }
        }
    }

    private companion object {
        val BackdropStandIn = Color(0xFF7B1FA2)
    }
}
