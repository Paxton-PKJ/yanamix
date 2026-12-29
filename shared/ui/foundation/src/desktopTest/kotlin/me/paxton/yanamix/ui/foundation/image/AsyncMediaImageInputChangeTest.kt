package me.paxton.yanamix.ui.foundation.image

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import java.util.Collections
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * [AsyncMediaImage] 必须随输入原位变化重新解析图片来源。
 *
 * 修复前，来源解析放在 `produceState(initial, url, ...)` 里且协程首句 `if (value != null) return`：
 * `produceState` 的状态对象只在首次组合时创建，key 只重启生产协程。首次得到 Ready 后再换 url /
 * identityRevision，重启的协程看到旧值就直接返回，请求继续打向旧 url（明暗 Logo 不切换、换用户后
 * 仍用旧用户的身份）。两条用例在修复前都只会看到第一次请求。
 */
@OptIn(ExperimentalTestApi::class)
class AsyncMediaImageInputChangeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun publicSourceFollowsInPlaceUrlChange() {
        val requested = Collections.synchronizedList(mutableListOf<String>())
        val loader = recordingLoader { request -> requested += request.data.toString() }
        var url by mutableStateOf("https://example.invalid/logo-light.png")

        composeRule.setContent {
            CompositionLocalProvider(LocalImageLoader provides loader) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "logo",
                    modifier = Modifier.size(8.dp),
                    publicContentKey = url,
                )
            }
        }
        composeRule.waitUntil(TimeoutMillis) { requested.isNotEmpty() }

        url = "https://example.invalid/logo-dark.png"
        composeRule.waitUntil(TimeoutMillis) { "https://example.invalid/logo-dark.png" in requested }

        assertEquals(
            listOf("https://example.invalid/logo-light.png", "https://example.invalid/logo-dark.png"),
            requested.distinct(),
        )
    }

    @Test
    fun authenticatedSourceIsResolvedAgainAfterIdentityRevisionChanges() {
        val memoryKeys = Collections.synchronizedList(mutableListOf<String>())
        val loader = recordingLoader { request -> memoryKeys += request.memoryCacheKey.orEmpty() }
        var currentUser = "user-a"
        var revision by mutableIntStateOf(1)
        val resolver = ImageSourceIdentityResolver { requestUrl ->
            ImageSourceResolution.Ready(
                ImageSourceIdentity.Authenticated(url = requestUrl, serverId = "server", userId = currentUser),
            )
        }

        composeRule.setContent {
            CompositionLocalProvider(
                LocalImageLoader provides loader,
                LocalImageSourceIdentityResolver provides resolver,
                LocalImageIdentityRevision provides revision,
                LocalImageSourceResolutionCache provides remember { ImageSourceResolutionCache() },
            ) {
                AsyncMediaImage(
                    url = "https://example.invalid/Items/1/Images/Primary",
                    contentDescription = "poster",
                    modifier = Modifier.size(8.dp),
                )
            }
        }
        composeRule.waitUntil(TimeoutMillis) { memoryKeys.isNotEmpty() }

        currentUser = "user-b"
        revision = 2
        composeRule.waitUntil(TimeoutMillis) { memoryKeys.any { "user-b" in it } }

        assertTrue("user-a" in memoryKeys.first(), "首次请求应使用旧用户身份：$memoryKeys")
    }

    private fun recordingLoader(record: (coil3.request.ImageRequest) -> Unit): ImageLoader =
        ImageLoader.Builder(PlatformContext.INSTANCE)
            .memoryCache(null)
            .diskCache(null)
            .components {
                add(
                    Interceptor { chain ->
                        record(chain.request)
                        SuccessResult(
                            image = ColorImage(color = 0xFF3366AA.toInt(), width = 1, height = 1),
                            request = chain.request,
                            dataSource = DataSource.NETWORK,
                        )
                    },
                )
            }
            .build()

    private companion object {
        /** 只把「请求永远不来」变成失败；Coil 交付要经后台线程，冷 JVM 首个请求还要加载类。 */
        const val TimeoutMillis = 10_000L
    }
}
