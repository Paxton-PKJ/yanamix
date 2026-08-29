package me.paxton.yanamix.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 推荐区 hero 图片未就绪时的占位底测试。
 *
 * 背景：整窗毛玻璃底由导航壳铺在页面之下。hero 若在图片未就绪时铺不透明 `surfaceVariant`，切库 / 切服务器
 * 的过程就变成「上一库的毛玻璃底 → 突然一块纯色 → 图到了才换成新背景」，那块纯色的突然出现观感极差。
 * 毛玻璃态下静止页改用透明占位后，这段时间直接透出毛玻璃底，衔接连续。
 *
 * 用**无任何图片**的条目（`images` 默认空）构造「图片永远不就绪」这一稳定状态，不触发任何图片加载：
 * 此时 hero 画的就纯粹是占位底本身，可直接取像素判定。
 */
@OptIn(ExperimentalTestApi::class)
class LibraryRecommendationHeroPlaceholderDesktopTest {

    private val items = List(2) { index ->
        MediaItem(
            ref = MediaRef(ServerId("server-1"), MediaId("media-$index")),
            title = "推荐条目 $index",
            type = MediaType.Movie,
        )
    }

    private val server = ServerProfile(
        id = ServerId("server-1"),
        name = "测试服务器",
        baseUrl = "http://localhost",
        loggedIn = true,
    )

    @Test
    fun frostedPageLetsTheWindowBackdropShowThroughWhileTheHeroImageIsNotReady() = runComposeUiTest {
        setContent { HeroUnderTest(frostedPageBackgroundEnabled = true) }
        waitForIdle()

        assertEquals(
            BackdropStandIn.toArgb(),
            heroTopPixel(),
            "毛玻璃态静止页图片未就绪时不得铺任何底，应透出下方整窗毛玻璃背景",
        )
    }

    @Test
    fun solidPageKeepsTheOpaquePlaceholderWhileTheHeroImageIsNotReady() = runComposeUiTest {
        setContent { HeroUnderTest(frostedPageBackgroundEnabled = false) }
        waitForIdle()

        assertEquals(
            lightColorScheme().surfaceVariant.toArgb(),
            heroTopPixel(),
            "关闭毛玻璃时页面自绘纯色底，占位底保持原有不透明 surfaceVariant",
        )
    }

    /**
     * 取 hero 上部中央一点。
     *
     * 避开三处会自己画东西的区域：底部的 logo / 信息行 / 指示器（在下半部）、hero 底边渐变
     * （[RecommendationHeroEdgeGradient] 毛玻璃态自 45% 起、纯色态自 35% 起才非透明）、
     * 左上角服务器胶囊（取横向中点即可避开）。
     */
    private fun androidx.compose.ui.test.ComposeUiTest.heroTopPixel(): Int {
        val hero = onNodeWithContentDescription(items[0].title).captureToImage().toAwtImage()
        return hero.getRGB(hero.width / 2, hero.height / 10)
    }

    @androidx.compose.runtime.Composable
    private fun HeroUnderTest(frostedPageBackgroundEnabled: Boolean) {
        // 站位色代表「导航壳铺在页面之下的整窗毛玻璃底」：本模块测不到真正的壳层背景层，
        // 但只要 hero 不铺自己的底，取到的就是它。
        Box(Modifier.fillMaxSize().background(BackdropStandIn)) {
            MaterialTheme(colorScheme = lightColorScheme()) {
                LibraryScreen(
                    state = LibraryUiState.Content(
                        latestItems = items,
                        watchHistoryItems = emptyList(),
                        sections = emptyList(),
                    ),
                    server = server,
                    categories = emptyList(),
                    onRetry = {},
                    onRefresh = {},
                    onMediaClick = {},
                    onWatchHistoryClick = { _, _ -> },
                    onLibraryClick = {},
                    onCategoryVisibleChange = { _, _ -> },
                    onCategoryReorder = {},
                    frostedPageBackgroundEnabled = frostedPageBackgroundEnabled,
                )
            }
        }
    }

    private companion object {
        val BackdropStandIn = Color(0xFF7B1FA2)
    }
}
