package me.paxton.yanamix.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.image.LocalImageLoader

/**
 * 推荐区「竖版海报兜底」分支在毛玻璃态下**不再自绘模糊铺底**（ADR-0050 v1.1 / P1）。
 *
 * 为什么必须钉住：这条优化的收益来自「一帧内不再同时存在两个整页级 RenderEffect 层」，
 * 而它是否生效**在代码里只体现为一个分支条件**——一旦有人顺手把条件改回去或加回一层模糊，
 * 真机上会重新出现「媒体库→分区浏览 动画帧间隔 p50 47.55ms、100% 掉帧」，
 * 而单测若不覆盖就完全看不出来（组合期计数不变，掉的是填充率）。
 *
 * 判据用像素：模糊铺底是 `ContentScale.Crop` 铺满 hero 的，若存在，hero 外围（居中 40% 清晰海报之外）
 * 会被图片色覆盖；若不存在，该处透出下方颜色。故在 `LibraryScreen` 下方铺一层哨兵色再采样。
 *
 * 图片必须真的加载成功，否则两种情形都只画占位、无法区分：毛玻璃态占位本来就是透明槽
 * （见 `TransparentImageSlot`）。故装一个瞬时返回纯色图的 `ImageLoader`。
 */
@OptIn(ExperimentalTestApi::class)
class LibraryRecommendationPosterWashDesktopTest {

    @Test
    fun frostedModeDoesNotPaintItsOwnBlurredPosterWash() = runComposeUiTest {
        setContent { Harness(frosted = true) }
        waitForIdle()
        val sampled = sampleHeroOuterArea()
        assertTrue(
            sampled.isCloseTo(SentinelColor),
            "毛玻璃态下推荐区仍在自绘模糊铺底：hero 外围取到 $sampled，期望透出哨兵色 $SentinelColor。" +
                "两层整页模糊共存会让真机过渡帧间隔 p50 从 ~10ms 恶化到 47.55ms（见 P1 台账）",
        )
    }

    @Test
    fun nonFrostedModeStillPaintsTheBlurredPosterWash() = runComposeUiTest {
        setContent { Harness(frosted = false) }
        waitForIdle()
        val sampled = sampleHeroOuterArea()
        assertTrue(
            !sampled.isCloseTo(SentinelColor),
            "非毛玻璃态必须保留模糊铺底（那时它是 hero 唯一的铺底）：hero 外围却透出了哨兵色 $sampled",
        )
    }

    /** hero 外围采样点：避开居中 40% 的清晰海报，取靠左上但已在 hero 内的位置。 */
    private fun androidx.compose.ui.test.ComposeUiTest.sampleHeroOuterArea(): Color {
        val image = onRoot().captureToImage().toPixelMap()
        return image[image.width / 10, image.height / 5]
    }

    private fun Color.isCloseTo(other: Color): Boolean =
        abs(red - other.red) < 0.04f && abs(green - other.green) < 0.04f && abs(blue - other.blue) < 0.04f

    @androidx.compose.runtime.Composable
    private fun Harness(frosted: Boolean) {
        CompositionLocalProvider(LocalImageLoader provides posterImageLoader(PlatformContext.INSTANCE)) {
            MaterialTheme(colorScheme = lightColorScheme()) {
                // 哨兵色铺在页面之下：模糊铺底若被跳过，hero 外围就会透出它。
                Box(Modifier.size(width = 1280.dp, height = 800.dp).background(SentinelColor)) {
                    LibraryScreen(
                        state = LibraryUiState.Content(
                            latestItems = listOf(posterOnlyItem),
                            watchHistoryItems = emptyList(),
                            sections = emptyList(),
                        ),
                        server = server,
                        categories = emptyList(),
                        frostedPageBackgroundEnabled = frosted,
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onWatchHistoryClick = { _, _ -> },
                        onLibraryClick = {},
                        onCategoryVisibleChange = { _, _ -> },
                        onCategoryReorder = {},
                    )
                }
            }
        }
    }

    private companion object {
        /** 与主题色板和海报色都明显不同，避免误判。 */
        val SentinelColor = Color(0xFF00A0A0)

        /** 海报色：与哨兵色差异足够大。 */
        const val PosterArgb = 0xFFB03030.toInt()

        fun posterImageLoader(context: PlatformContext): ImageLoader =
            ImageLoader.Builder(context)
                .components {
                    add(
                        Interceptor { chain ->
                            SuccessResult(
                                image = ColorImage(color = PosterArgb, width = 200, height = 300),
                                request = chain.request,
                                // 非内存命中，走与生产一致的成功路径。
                                dataSource = DataSource.NETWORK,
                            )
                        },
                    )
                }
                .build()

        val server = ServerProfile(
            id = ServerId("server-1"),
            name = "测试服务器",
            baseUrl = "http://localhost",
            loggedIn = true,
        )

        /** 只有 Primary、没有 Backdrop 也没有 Thumbnail —— 正是走模糊铺底兜底分支的条件。 */
        val posterOnlyItem = MediaItem(
            ref = MediaRef(ServerId("server-1"), MediaId("poster-only")),
            title = "仅海报条目",
            type = MediaType.Movie,
            images = listOf(
                MediaImage(url = "https://example.invalid/poster.jpg", kind = MediaImageKind.Primary),
            ),
        )
    }
}
