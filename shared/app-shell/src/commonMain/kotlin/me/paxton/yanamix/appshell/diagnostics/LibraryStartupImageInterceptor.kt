package me.paxton.yanamix.appshell.diagnostics

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import kotlin.coroutines.cancellation.CancellationException

/**
 * 仅在启动探针启用时注册的 Coil interceptor：记录**本 App 全部 Coil 请求**的总耗时与终态。
 *
 * 约束（Task 1 / plan.md）：
 * - `chain.proceed()` 原样调用，不改变 request / size / 缓存 / fetcher / 预热顺序。
 * - 终态分 success / error / cancellation / throwable；不记录错误 message、图片数据、URL 或缓存 key。
 * - 取消原样重抛，不吞取消。
 *
 * 口径：这是 Coil 请求总耗时，覆盖本 App 所有图片请求（Rail、Hero、图标包、缩略图等），
 * **不等于**纯媒体库图片，也**不等于**纯解码 CPU 时间。真实解码/GPU 上传阶段仍未单独接缝。
 */
internal class LibraryStartupImageInterceptor(
    private val probe: LibraryStartupProbe,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val started = probe.nowNanos()
        val result = try {
            chain.proceed()
        } catch (cancellation: CancellationException) {
            probe.recordSpan(ImageRequestCancelled, started, probe.nowNanos())
            throw cancellation
        } catch (throwable: Throwable) {
            probe.recordSpan(ImageRequestThrew, started, probe.nowNanos())
            throw throwable
        }
        val phase = when (result) {
            is SuccessResult -> ImageRequestSuccess
            is ErrorResult -> ImageRequestError
        }
        probe.recordSpan(phase, started, probe.nowNanos())
        return result
    }

    companion object {
        const val ImageRequestSuccess = "image.request/success"
        const val ImageRequestError = "image.request/error"
        const val ImageRequestCancelled = "image.request/cancelled"
        const val ImageRequestThrew = "image.request/threw"
    }
}
