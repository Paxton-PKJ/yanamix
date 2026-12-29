package me.paxton.yanamix.appshell.diagnostics

import coil3.Image
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.size.Size
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

/**
 * 用 fake Chain + 合成 ImageResult 验证 Coil interceptor：只记录阶段与耗时，不改请求/结果，
 * 取消与异常原样传播。不发真实 HTTP、不构建 ImageLoader、不拉 native 解码。
 */
class LibraryStartupImageInterceptorTest {
    private val request = ImageRequest.Builder(PlatformContext.INSTANCE)
        .data("fixture://synthetic/image")
        .build()

    @Test
    fun successIsRecordedAndReturnedUnchanged() = runBlocking {
        val probe = newProbe()
        val success = SuccessResult(
            image = FakeImage(),
            request = request,
            dataSource = DataSource.MEMORY,
            memoryCacheKey = null,
            diskCacheKey = null,
            isSampled = false,
            isPlaceholderCached = false,
        )
        val interceptor = LibraryStartupImageInterceptor(probe)

        val result = interceptor.intercept(FakeChain(request) { success })

        assertTrue(result === success)
        assertEquals(
            listOf(LibraryStartupImageInterceptor.ImageRequestSuccess),
            probe.snapshot().spans().map { it.phase },
        )
    }

    @Test
    fun errorResultIsRecordedAsErrorTerminalState() = runBlocking {
        val probe = newProbe()
        val error = ErrorResult(
            image = null,
            request = request,
            throwable = IllegalStateException("synthetic"),
        )
        val interceptor = LibraryStartupImageInterceptor(probe)

        val result = interceptor.intercept(FakeChain(request) { error })

        assertTrue(result === error)
        assertEquals(
            listOf(LibraryStartupImageInterceptor.ImageRequestError),
            probe.snapshot().spans().map { it.phase },
        )
    }

    @Test
    fun cancellationIsRecordedAndRethrownUnchanged() = runBlocking {
        val probe = newProbe()
        val interceptor = LibraryStartupImageInterceptor(probe)
        val cancellation = CancellationException("cancelled")

        val thrown = assertFailsWith<CancellationException> {
            interceptor.intercept(FakeChain(request) { throw cancellation })
        }

        assertTrue(thrown === cancellation, "取消必须原样传播")
        assertEquals(
            listOf(LibraryStartupImageInterceptor.ImageRequestCancelled),
            probe.snapshot().spans().map { it.phase },
        )
    }

    @Test
    fun unexpectedThrowableIsRecordedAndRethrownUnchanged() = runBlocking {
        val probe = newProbe()
        val interceptor = LibraryStartupImageInterceptor(probe)
        val failure = IllegalStateException("resolver failed")

        val thrown = assertFailsWith<IllegalStateException> {
            interceptor.intercept(FakeChain(request) { throw failure })
        }

        assertTrue(thrown === failure, "非取消异常必须原样传播")
        assertEquals(
            listOf(LibraryStartupImageInterceptor.ImageRequestThrew),
            probe.snapshot().spans().map { it.phase },
        )
    }

    private fun newProbe(): DesktopLibraryStartupProbe {
        var now = 0L
        return DesktopLibraryStartupProbe(
            outputDir = Path.of("unused-in-this-test"),
            enabledPropertyValue = "true",
            outputDirPropertyValue = "unused-in-this-test",
            clock = { now += 1; now },
        )
    }

    private class FakeChain(
        override val request: ImageRequest,
        private val result: suspend () -> ImageResult,
    ) : Interceptor.Chain {
        override val size: Size = Size.ORIGINAL

        override fun withRequest(request: ImageRequest): Interceptor.Chain = FakeChain(request, result)

        override fun withSize(size: Size): Interceptor.Chain = FakeChain(request, result)

        override suspend fun proceed(): ImageResult = result()
    }

    private class FakeImage : Image {
        override val size: Long = 1L
        override val width: Int = 1
        override val height: Int = 1
        override val shareable: Boolean = true
        override fun draw(canvas: org.jetbrains.skia.Canvas) = error("synthetic image is never drawn")
    }
}
