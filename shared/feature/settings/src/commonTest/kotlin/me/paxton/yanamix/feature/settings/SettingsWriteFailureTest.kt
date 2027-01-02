package me.paxton.yanamix.feature.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheClearResult
import me.paxton.yanamix.data.cache.CacheComponent
import me.paxton.yanamix.data.cache.CacheMaintenance
import me.paxton.yanamix.data.cache.CacheSizeMeasurement
import me.paxton.yanamix.data.cache.ClearableCacheSizeMeasurement
import me.paxton.yanamix.data.cache.UserContentSizeMeasurement
import me.paxton.yanamix.data.playback.PlaybackLanguageSettings
import me.paxton.yanamix.data.player.ForwardCacheDuration
import me.paxton.yanamix.data.player.PlayerCacheConfig
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.PlayerCacheSettingsRepository
import me.paxton.yanamix.data.player.PlayerEngineSettingsRepository
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.data.settings.FakeSettingsRepository
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.feature.settings.appearance.AppearanceStateHolder
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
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

    private class FailingPlayerCacheSettingsRepository(
        private val defaults: PlayerCacheConfig,
        private val failure: Throwable,
    ) : PlayerCacheSettingsRepository {
        override suspend fun getConfig(): PlayerCacheConfig = defaults
        override suspend fun setConfig(config: PlayerCacheConfig) = throw failure
        override suspend fun updateConfig(transform: (PlayerCacheConfig) -> PlayerCacheConfig): PlayerCacheConfig =
            throw failure
        override fun observeConfig(): Flow<PlayerCacheConfig> = flowOf(defaults)
    }

    private class FailingPlayerEngineSettingsRepository(
        private val failure: Throwable,
    ) : PlayerEngineSettingsRepository {
        private val defaults = PlayerEngineSettings()
        override suspend fun getSettings(): PlayerEngineSettings = defaults
        override suspend fun setSettings(settings: PlayerEngineSettings) = throw failure
        override suspend fun updateSettings(transform: (PlayerEngineSettings) -> PlayerEngineSettings): PlayerEngineSettings =
            throw failure
        override fun observeSettings(): Flow<PlayerEngineSettings> = flowOf(defaults)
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
                repository = FakeSettingsRepository(writeFailure = failure),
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
            val repository = FakeSettingsRepository(writeFailure = failure)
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
            assertEquals(
                SettingsRepository.DefaultFrostedBackdropBlurDp,
                repository.frostedBackdropBlurDp.value,
                "提交失败后应恢复为最近一次已持久化值",
            )
            assertEquals(
                SettingsRepository.DefaultFrostedBackdropBlurDp,
                holder.state.value.frostedBackdropBlurDp,
            )
        }
    }

    @Test
    fun frostedPreviewCommitFailureRevertsAllFrostedFlowsToLastPersistedValues() = runTest {
        val failure = IllegalStateException("disk full")
        val reported = mutableListOf<Throwable>()
        withScope { scope ->
            val repository = FakeSettingsRepository(
                initialFrostedContentScrimAlpha = 0.4f,
                initialFrostedSidebarScrimAlpha = 0.6f,
                initialFrostedBackdropBlurDp = 32f,
                writeFailure = failure,
            )
            val holder = AppearanceStateHolder(repository, scope, SettingsWriteErrors { reported += it })
            advanceUntilIdle()

            holder.previewFrostedContentScrimAlpha(0.8f)
            holder.previewFrostedSidebarScrimAlpha(0.85f)
            holder.previewFrostedBackdropBlurDp(72f)
            advanceUntilIdle()
            assertEquals(0.8f, holder.state.value.frostedContentScrimAlpha)
            assertEquals(0.85f, holder.state.value.frostedSidebarScrimAlpha)
            assertEquals(72f, holder.state.value.frostedBackdropBlurDp)

            holder.commitFrostedPreviews()
            advanceUntilIdle()

            assertEquals(3, reported.size)
            assertEquals(0.4f, repository.frostedContentScrimAlpha.value)
            assertEquals(0.6f, repository.frostedSidebarScrimAlpha.value)
            assertEquals(32f, repository.frostedBackdropBlurDp.value)
            assertEquals(0.4f, holder.state.value.frostedContentScrimAlpha)
            assertEquals(0.6f, holder.state.value.frostedSidebarScrimAlpha)
            assertEquals(32f, holder.state.value.frostedBackdropBlurDp)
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
                FailingPlayerCacheSettingsRepository(options.defaults, failure),
                options,
                scope,
                SettingsWriteErrors(logger) { reported += it },
            )
            advanceUntilIdle()

            holder.selectForwardDuration(ForwardCacheDuration.Min4)
            advanceUntilIdle()

            assertEquals(listOf<Throwable>(failure), reported)
            assertEquals(listOf("PlayerCacheSettingsStateHolder" to failure), logger.errors.map { it.first to it.second })
            assertEquals(options.defaults, holder.config.value, "写入失败后应收敛回最近一次已持久化配置")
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
                FailingPlayerEngineSettingsRepository(failure),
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
            assertEquals(PlayerEngineSettings(), holder.settings.value, "写入失败后应收敛回最近一次已持久化设置")
            assertTrue(scope.coroutineContext[Job]!!.isActive)
        }
    }

    @Test
    fun playerInteractionWriteFailureRevertsToLastPersistedConfig() = runTest {
        val failure = IllegalStateException("disk full")
        val initial = PlayerInteractionConfig(showSystemTime = true, showLogo = true)
        val reported = mutableListOf<Throwable>()
        val repository = object : PlayerInteractionSettingsRepository {
            override suspend fun getConfig(): PlayerInteractionConfig = initial
            override suspend fun setConfig(config: PlayerInteractionConfig) = throw failure
            override suspend fun updateConfig(
                transform: (PlayerInteractionConfig) -> PlayerInteractionConfig,
            ): PlayerInteractionConfig = throw failure
            override fun observeConfig(): Flow<PlayerInteractionConfig> = flowOf(initial)
        }
        withScope { scope ->
            val holder = PlayerInteractionSettingsStateHolder(
                repository = repository,
                scope = scope,
                writeErrors = SettingsWriteErrors { reported += it },
            )
            advanceUntilIdle()

            holder.update { it.copy(showLogo = false) }
            advanceUntilIdle()

            assertEquals(listOf<Throwable>(failure), reported)
            assertEquals(initial, holder.config.value)
        }
    }

    @Test
    fun rapidSequentialEditsDoNotClobberQueuedEditAndConvergeOnFinalOutcome() = runTest {
        val firstFailure = IllegalStateException("first write failed")
        val secondFailure = IllegalStateException("second write failed")
        val firstWriteEntered = CompletableDeferred<Unit>()
        val releaseFirstWrite = CompletableDeferred<Unit>()
        val secondWriteEntered = CompletableDeferred<Unit>()
        val releaseSecondWrite = CompletableDeferred<Unit>()
        var current = PlayerEngineSettings(
            videoEnhancementMode = VideoEnhancementMode.Off,
            mpvOptionsText = "initial=yes",
        )
        var writeAttempt = 0
        val repository = object : PlayerEngineSettingsRepository {
            override suspend fun getSettings(): PlayerEngineSettings = current
            override suspend fun setSettings(settings: PlayerEngineSettings) {
                current = settings
            }
            override suspend fun updateSettings(
                transform: (PlayerEngineSettings) -> PlayerEngineSettings,
            ): PlayerEngineSettings {
                return when (++writeAttempt) {
                    1 -> {
                        firstWriteEntered.complete(Unit)
                        releaseFirstWrite.await()
                        throw firstFailure
                    }
                    2 -> {
                        secondWriteEntered.complete(Unit)
                        releaseSecondWrite.await()
                        throw secondFailure
                    }
                    else -> transform(current).also { current = it }
                }
            }
            override fun observeSettings(): Flow<PlayerEngineSettings> = flowOf(current)
        }

        val reported = mutableListOf<Throwable>()
        withScope { scope ->
            val holder = PlayerEngineSettingsStateHolder(
                repository = repository,
                scope = scope,
                writeErrors = SettingsWriteErrors { reported += it },
            )
            advanceUntilIdle()

            holder.setEnhancementMode(VideoEnhancementMode.Quality)
            firstWriteEntered.await()
            holder.setMpvOptionsText("queued=yes")
            assertEquals("queued=yes", holder.settings.value.mpvOptionsText)

            // First write fails while second edit is still queued: must NOT clobber queued edit
            releaseFirstWrite.complete(Unit)
            secondWriteEntered.await()
            assertEquals(listOf<Throwable>(firstFailure), reported)
            assertEquals("queued=yes", holder.settings.value.mpvOptionsText)

            // Final queued write also fails: state must converge back to last persisted value
            releaseSecondWrite.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf<Throwable>(firstFailure, secondFailure), reported)
            assertEquals(current, holder.settings.value)
        }
    }

    @Test
    fun settingsStateHolderAggregationAndLanguageWriteFailuresConvergeToPersistedValues() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val failure = IllegalStateException("disk full")
        val backing = mutableMapOf(
            PlaybackLanguageSettings.preferredAudioLanguageKey to "ja",
            PlaybackLanguageSettings.preferredSubtitleLanguageKey to "zh-CN",
        )
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? = backing[key]
            override suspend fun writeString(key: String, value: String?) = throw failure
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = throw failure
        }
        val repository = FakeSettingsRepository(
            initialAggregationEnabled = false,
            writeFailure = failure,
        )
        val reported = mutableListOf<Throwable>()
        val holder = SettingsStateHolder(
            settingsStore = store,
            settingsRepository = repository,
            cacheMaintenance = object : CacheMaintenance {
                override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())
                override suspend fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
                    clearable = ClearableCacheSizeMeasurement(0L, 0L, 0L, 0L),
                    userContent = UserContentSizeMeasurement(0L, 0L),
                )
            },
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            writeErrors = SettingsWriteErrors { reported += it },
        )
        advanceUntilIdle()

        holder.setAggregationEnabled(true)
        assertFalse((holder.state.value as SettingsUiState.Content).aggregationEnabled)
        advanceUntilIdle()
        assertFalse((holder.state.value as SettingsUiState.Content).aggregationEnabled)

        holder.selectPreferredAudioLanguage("en")
        holder.selectPreferredSubtitleLanguage("en")
        advanceUntilIdle()

        val content = holder.state.value as SettingsUiState.Content
        assertFalse(content.aggregationEnabled)
        assertEquals("ja", content.preferredAudioLanguage)
        assertEquals("zh-CN", content.preferredSubtitleLanguage)
        assertEquals(3, reported.size)
    }

    @Test
    fun settingsStateHolderFailedEarlyLanguageWriteClearsStaleEditedFlagForSubsequentRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val audioReadEntered = CompletableDeferred<Unit>()
        val releaseAudioRead = CompletableDeferred<Unit>()
        val failure = IllegalStateException("disk full")
        val backing = mutableMapOf(
            PlaybackLanguageSettings.preferredAudioLanguageKey to "ja",
            PlaybackLanguageSettings.preferredSubtitleLanguageKey to "zh-CN",
        )
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                if (key == PlaybackLanguageSettings.preferredAudioLanguageKey) {
                    audioReadEntered.complete(Unit)
                    releaseAudioRead.await()
                }
                return backing[key]
            }
            override suspend fun writeString(key: String, value: String?) = throw failure
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = throw failure
        }
        val reported = mutableListOf<Throwable>()
        val holder = SettingsStateHolder(
            settingsStore = store,
            settingsRepository = FakeSettingsRepository(),
            cacheMaintenance = object : CacheMaintenance {
                override suspend fun clearAll(): CacheClearResult = CacheClearResult(CacheComponent.entries.toSet())
                override suspend fun measure(): CacheSizeMeasurement = CacheSizeMeasurement(
                    clearable = ClearableCacheSizeMeasurement(0L, 0L, 0L, 0L),
                    userContent = UserContentSizeMeasurement(0L, 0L),
                )
            },
            scope = TestScope(dispatcher),
            ioDispatcher = dispatcher,
            writeErrors = SettingsWriteErrors { reported += it },
        )
        runCurrent()
        audioReadEntered.await()

        holder.selectPreferredAudioLanguage("en")
        holder.selectPreferredSubtitleLanguage("fr")
        runCurrent()
        assertEquals(2, reported.size)

        // Now initial read completes: stale edited flags were cleared, so persisted values populate UI
        releaseAudioRead.complete(Unit)
        advanceUntilIdle()

        val content = holder.state.value as SettingsUiState.Content
        assertEquals("ja", content.preferredAudioLanguage)
        assertEquals("zh-CN", content.preferredSubtitleLanguage)
    }
}
