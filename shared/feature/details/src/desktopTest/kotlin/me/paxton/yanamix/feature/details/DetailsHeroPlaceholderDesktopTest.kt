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
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaType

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

    @Composable
    private fun HeroUnderTest(frostedPageBackgroundEnabled: Boolean) {
        // 站位色代表「导航壳铺在页面之下的整窗毛玻璃底」：本模块测不到真正的壳层背景层，
        // 但只要 hero 不铺自己的底，取到的就是它。
        Box(Modifier.fillMaxSize().background(BackdropStandIn)) {
            MaterialTheme(colorScheme = lightColorScheme()) {
                DetailsScreen(
                    state = DetailsUiState.Content(detail = detail),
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
                    onToggleWatched = {},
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
