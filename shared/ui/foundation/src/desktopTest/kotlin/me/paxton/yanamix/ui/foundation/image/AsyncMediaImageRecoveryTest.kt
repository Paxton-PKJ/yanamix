package me.paxton.yanamix.ui.foundation.image

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 验证 [FailedImageRegistry.clearAll] 后已挂载的 [AsyncMediaImage] 能自动恢复加载，
 * 并在 [FailedImageRegistry.isGivenUp] 回到 false 时重置 `terminalErrorReported`。
 */
@OptIn(ExperimentalTestApi::class)
class AsyncMediaImageRecoveryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun clearingFailedImageRegistryAllowsGivenUpImageToReloadAndSucceed() {
        val url = "https://example.invalid/Items/recovery-1/Images/Primary"
        val identity = ImageRequestIdentity.public(
            url = url,
            contentKey = url,
            decodeClass = ImageDecodeClass.Constrained,
        )
        val registry = FailedImageRegistry()
        repeat(ImageRetrySpec.maxRetries) { registry.increment(identity.failureKey) }

        val requests = AtomicInteger(0)
        val successes = AtomicInteger(0)
        val terminalErrors = AtomicInteger(0)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .memoryCache(null)
            .diskCache(null)
            .components {
                add(
                    Interceptor { chain ->
                        requests.incrementAndGet()
                        SuccessResult(
                            image = ColorImage(color = 0xFF3366AA.toInt(), width = 1, height = 1),
                            request = chain.request,
                            dataSource = DataSource.NETWORK,
                        )
                    },
                )
            }
            .build()

        composeRule.setContent {
            CompositionLocalProvider(
                LocalImageLoader provides loader,
                LocalFailedImageRegistry provides registry,
            ) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "poster",
                    modifier = Modifier.size(8.dp),
                    publicContentKey = url,
                    onSuccess = { successes.incrementAndGet() },
                    onTerminalError = { terminalErrors.incrementAndGet() },
                )
            }
        }

        composeRule.waitUntil(TimeoutMillis) { terminalErrors.get() == 1 }
        assertEquals(0, requests.get(), "已放弃状态下不应发出 Coil 请求")
        assertEquals(0, successes.get())

        composeRule.runOnIdle {
            registry.clearAll()
        }

        composeRule.waitUntil(TimeoutMillis) { successes.get() == 1 }
        assertEquals(1, requests.get(), "清理失败状态后应重新发起加载")
        assertFalse(registry.isGivenUp(identity.failureKey))
    }

    @Test
    fun clearingFailedImageRegistryResetsTerminalErrorReportingForSubsequentFailure() {
        val url = "https://example.invalid/Items/recovery-2/Images/Primary"
        val identity = ImageRequestIdentity.public(
            url = url,
            contentKey = url,
            decodeClass = ImageDecodeClass.Constrained,
        )
        val registry = FailedImageRegistry()
        repeat(ImageRetrySpec.maxRetries) { registry.increment(identity.failureKey) }

        val requests = AtomicInteger(0)
        val terminalErrors = AtomicInteger(0)
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .memoryCache(null)
            .diskCache(null)
            .components {
                add(
                    Interceptor { chain ->
                        requests.incrementAndGet()
                        // 预置前 maxRetries - 1 次失败，使 AsyncMediaImage 在处理本次 ErrorResult 时
                        // 恰好达到 maxRetries 终态，避免测试等待真实退避时长。
                        repeat(ImageRetrySpec.maxRetries - 1) {
                            registry.increment(identity.failureKey)
                        }
                        ErrorResult(
                            image = null,
                            request = chain.request,
                            throwable = IllegalStateException("HTTP 404"),
                        )
                    },
                )
            }
            .build()

        composeRule.setContent {
            CompositionLocalProvider(
                LocalImageLoader provides loader,
                LocalFailedImageRegistry provides registry,
            ) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = "broken poster",
                    modifier = Modifier.size(8.dp),
                    publicContentKey = url,
                    onTerminalError = { terminalErrors.incrementAndGet() },
                )
            }
        }

        composeRule.waitUntil(TimeoutMillis) { terminalErrors.get() == 1 }
        assertEquals(0, requests.get())

        composeRule.runOnIdle {
            registry.clearAll()
        }

        composeRule.waitUntil(TimeoutMillis) { terminalErrors.get() == 2 }
        assertEquals(1, requests.get())
        assertTrue(registry.isGivenUp(identity.failureKey))
    }

    private companion object {
        const val TimeoutMillis = 10_000L
    }
}
