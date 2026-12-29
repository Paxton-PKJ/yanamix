package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.repository.Resource

/**
 * P7.1b（ADR-0070 §6 判据 1）：`awaitOnce` 的语义表护栏。四条全部用**合成 Flow**（不接仓储），
 * 逐行对应 `ServerFanOut.awaitOnce` KDoc 的四行语义表——任何一行被破坏（如 ForceRefresh
 * 不等终态、Default 等刷新）都会在对应用例上红。
 */
class ServerPartitionAwaitOnceTest {

    private fun <T> resource(
        value: List<T>?,
        isRevalidating: Boolean = false,
        failure: DomainError? = null,
    ): Resource<List<T>> = Resource(
        value = value,
        origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
        lastLoadedAt = null,
        isRevalidating = isRevalidating,
        lastFailure = failure,
    )

    /** 表行 1（ForceRefresh）：陈旧首发 + 新鲜终态 ⇒ Success(新鲜值)，不取首发的陈旧 value。 */
    @Test
    fun forceRefreshWaitsForTerminalEmissionAndReturnsFreshValue() = runTest {
        val flow: Flow<Resource<List<String>>> = flow {
            emit(resource(listOf("stale"), isRevalidating = true))
            emit(resource(listOf("fresh"), isRevalidating = false))
        }

        val result = flow.awaitOnce(CachePolicy.ForceRefresh)

        val success = assertIs<DomainResult.Success<List<String>>>(result)
        assertEquals(listOf("fresh"), success.value)
    }

    /** 表行 2（ForceRefresh）：终态带 lastFailure ⇒ Failure，即便 value 非空（旧 suspend 直接返回 refresh 的 Failure）。 */
    @Test
    fun forceRefreshReturnsFailureWhenTerminalEmissionCarriesOne() = runTest {
        val failure = DomainError.NetworkFailure("refresh failed")
        val flow: Flow<Resource<List<String>>> = flow {
            emit(resource(listOf("stale"), isRevalidating = true))
            emit(resource(listOf("stale"), isRevalidating = false, failure = failure))
        }

        val result = flow.awaitOnce(CachePolicy.ForceRefresh)

        val failed = assertIs<DomainResult.Failure>(result)
        assertEquals(failure, failed.error)
    }

    /** 表行 3（Default）：陈旧命中即取第 1 发旧值，不等后台刷新——后续发射永不到来也立即返回。 */
    @Test
    fun defaultTakesFirstValuedEmissionWithoutWaitingForRefresh() = runTest {
        val flow: Flow<Resource<List<String>>> = flow {
            emit(resource(listOf("stale"), isRevalidating = true))
            awaitCancellation()
        }

        val result = flow.awaitOnce(CachePolicy.Default)

        val success = assertIs<DomainResult.Success<List<String>>>(result)
        assertEquals(listOf("stale"), success.value)
    }

    /** 表行 4（CacheOnly）：首发即终态的 Miss ⇒ Failure(该错误)。 */
    @Test
    fun cacheOnlyMapsFirstTerminalMissToFailure() = runTest {
        val notFound = DomainError.NotFound("cache miss")
        val flow: Flow<Resource<List<String>>> = flow {
            emit(resource(null, isRevalidating = false, failure = notFound))
        }

        val result = flow.awaitOnce(CachePolicy.CacheOnly)

        val failed = assertIs<DomainResult.Failure>(result)
        assertEquals(notFound, failed.error)
    }
}
