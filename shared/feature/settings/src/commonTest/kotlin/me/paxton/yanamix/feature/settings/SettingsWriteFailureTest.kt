package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.RealPlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.RealPlayerEngineSettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.feature.settings.appearance.AppearanceStateHolder
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

/**
 * 设置写入失败要被看见：记日志、经 [SettingsWriteErrors] 交给展示层，且不抛进 Holder 的作用域。
 *
 * 修复前这些 Holder 都是 `scope.launch { repository.setX(...) }`，setter 不捕获：异常抛进作用域，
 * `runTest` 下表现为未捕获异常使用例失败；生产中根页作用域会被连带取消，用户看不到任何提示。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsWriteFailureTest {

    private class RecordingLogger : AppLogger {
        val errors = mutableListOf<Pair<String, Throwable?>>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            if (level == LogLevel.Error) errors += tag to cause
        }
    }

    private class FailingSettingsStore(private val failure: Throwable) : SettingsStore {
        override suspend fun readString(key: String): String? = null
        override suspend fun writeString(key: String, value: String?) = throw failure
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = throw failure
    }

    private suspend fun TestScope.withScope(block: suspend (CoroutineScope) -> Unit) {
        val holderScope = CoroutineScope(coroutineContext + Job())
        try {
            block(holderScope)
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun appearanceWriteFailureIsLoggedAndReported() = runTest {
        val failure = IllegalStateException("disk full")
        val logger = RecordingLogger()
        val reported = mutableListOf<Throwable>()
        withScope { scope ->
            val holder = AppearanceStateHolder(
                repository = SettingsRepository(FailingSettingsStore(failure), scope),
                scope = scope,
                writeErrors = SettingsWriteErrors(logger) { reported += it },
            )
            advanceUntilIdle()

            holder.setAmoledBlack(true)
            advanceUntilIdle()

            assertEquals(listOf<Throwable>(failure), reported)
            assertEquals(listOf("AppearanceStateHolder" to failure), logger.errors.map { it.first to it.second })
            assertTrue(scope.coroutineContext[Job]!!.isActive, "写入失败不应取消 Holder 的作用域")
        }
    }

    @Test
    fun frostedPreviewIsCommittedOnceAndItsFailureIsReported() = runTest {
        val failure = IllegalStateException("disk full")
        val reported = mutableListOf<Throwable>()
        withScope { scope ->
            val repository = SettingsRepository(FailingSettingsStore(failure), scope)
            val holder = AppearanceStateHolder(repository, scope, SettingsWriteErrors { reported += it })
            advanceUntilIdle()

            holder.previewFrostedBackdropBlurDp(60f)
            holder.previewFrostedBackdropBlurDp(70f)
            advanceUntilIdle()
            assertEquals(70f, repository.frostedBackdropBlurDp.value, "预览应即时更新 flow")
            assertEquals(emptyList(), reported, "预览不写盘")

            holder.commitFrostedPreviews()
            holder.commitFrostedPreviews()
            advanceUntilIdle()
            assertEquals(1, reported.size, "只有预览过的项在第一次提交时写一次：$reported")
        }
    }

    @Test
    fun playerCacheWriteFailureIsLoggedAndReported() = runTest {
        val failure = IllegalStateException("disk full")
        val logger = RecordingLogger()
        val reported = mutableListOf<Throwable>()
        withScope { scope ->
            val options = PlayerCacheOptions.Desktop
            val holder = PlayerCacheSettingsStateHolder(
                RealPlayerCacheSettingsRepository(FailingSettingsStore(failure), options),
                options,
                scope,
                SettingsWriteErrors(logger) { reported += it },
            )
            advanceUntilIdle()

            holder.selectForwardDuration(ForwardCacheDuration.Min4)
            advanceUntilIdle()

            assertEquals(listOf<Throwable>(failure), reported)
            assertEquals(listOf("PlayerCacheSettingsStateHolder" to failure), logger.errors.map { it.first to it.second })
            assertTrue(scope.coroutineContext[Job]!!.isActive)
        }
    }

    @Test
    fun playerEngineWriteFailuresAreLoggedAndReported() = runTest {
        val failure = IllegalStateException("disk full")
        val logger = RecordingLogger()
        val reported = mutableListOf<Throwable>()
        withScope { scope ->
            val holder = PlayerEngineSettingsStateHolder(
                RealPlayerEngineSettingsRepository(FailingSettingsStore(failure)),
                scope,
                SettingsWriteErrors(logger) { reported += it },
            )
            advanceUntilIdle()

            holder.setEnhancementMode(VideoEnhancementMode.Quality)
            advanceUntilIdle()
            holder.setMpvOptionsText("deband=yes")
            advanceUntilIdle()

            assertEquals(listOf<Throwable>(failure, failure), reported)
            assertEquals(
                listOf("PlayerEngineSettingsStateHolder" to failure, "PlayerEngineSettingsStateHolder" to failure),
                logger.errors.map { it.first to it.second },
            )
            assertTrue(scope.coroutineContext[Job]!!.isActive)
        }
    }
}
