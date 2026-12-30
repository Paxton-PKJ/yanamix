package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogSink
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDanmakuBindingSaveFailureTest {

    private class RecordingLogger : AppLogger {
        data class Entry(
            val level: LogLevel,
            val tag: String,
            val message: String,
            val cause: Throwable?,
            val context: LogContext?,
        )
        val entries = mutableListOf<Entry>()
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            entries += Entry(level, tag, message, cause, context)
        }
    }

    private class RecordingLogSink : LogSink {
        val entries = mutableListOf<LogEntry>()
        override suspend fun append(entry: LogEntry) {
            entries += entry
        }
    }

    private val sensitiveBindingErrorMessage =
        "SQLITE_READONLY at C:\\Users\\alice\\AppData\\Local\\yanamix\\settings.db " +
            "and /home/alice/.config/yanamix/bindings.json " +
            "for https://cdn.example.invalid/danmaku?X-Amz-Signature=deadbeef&token=secret_tok_99"

    private val sensitiveFragments = listOf(
        "C:\\Users\\alice",
        "settings.db",
        "/home/alice",
        "bindings.json",
        "X-Amz-Signature",
        "deadbeef",
        "secret_tok_99",
        "SQLITE_READONLY",
    )

    @Test
    fun manualSelectBindingWriteFailureShowsLocalizedSafeTextPreservesDiagnosticsAndClearsOnRetry() = runTest {
        val failure = IllegalStateException(sensitiveBindingErrorMessage)
        var shouldFail = true
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                if (shouldFail) throw failure
                delegate.setBinding(serverId, mediaId, episodeId)
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("d1", "d2")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val reported = mutableListOf<Pair<String, Throwable>>()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = null,
            onSettingsWriteFailure = { operation, error -> reported += operation to error },
        )

        val item = ManualSelectItem("provider-a", "ep-1", "Episode 1")
        val mediaRef = testRef("server-1", "media-1")
        loader.manualSelect(item, mediaRef)
        advanceUntilIdle()

        // 1. 原始异常保留并传播至现有诊断回调。
        assertEquals(1, reported.size)
        assertEquals(DanmakuBindingSaveOperation, reported.single().first)
        assertSame(failure, reported.single().second)

        // 2. 面板状态携带类型化错误码，中英文展示均安全本地化且不泄漏敏感片段。
        assertEquals(DomainErrorCode.DanmakuBindingSaveFailed, panel.manualFetchDomainError?.code)
        assertEquals(sensitiveBindingErrorMessage, panel.manualFetchError)
        assertFalse(panel.manualFetchLoading)

        val zhText = resolveManualFetchErrorText(panel, AppDisplayLanguage.SimplifiedChinese)
        val enText = resolveManualFetchErrorText(panel, AppDisplayLanguage.English)
        assertEquals("弹幕选集绑定保存失败。", zhText)
        assertEquals("Failed to save danmaku episode binding.", enText)
        sensitiveFragments.forEach { fragment ->
            assertFalse(zhText!!.contains(fragment), "ZH panel text leaked $fragment: $zhText")
            assertFalse(enText!!.contains(fragment), "EN panel text leaked $fragment: $enText")
        }

        // 3. 绑定写入失败不得提交弹幕或匹配信息。
        assertTrue(target.loadedIds.isEmpty())
        assertNull(panel.currentSourceName)

        // 4. 重试成功后清除旧错误并正常提交弹幕与绑定。
        shouldFail = false
        loader.manualSelect(item, mediaRef)
        advanceUntilIdle()

        assertNull(panel.manualFetchDomainError)
        assertNull(panel.manualFetchError)
        assertNull(resolveManualFetchErrorText(panel, AppDisplayLanguage.SimplifiedChinese))
        assertFalse(panel.manualFetchLoading)
        assertEquals(listOf("d1", "d2"), target.loadedIds)
        assertEquals("SrcManual", panel.currentSourceName)
        assertEquals("provider-a|ep-1", delegate.getBinding("server-1", "media-1"))
    }

    @Test
    fun manualSelectBindingWriteCancellationRethrowsWithoutReportingOrSettingError() = runTest {
        val repository = object : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                throw CancellationException("binding write cancelled")
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("d1")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val reported = mutableListOf<Throwable>()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = null,
            onSettingsWriteFailure = { _, error -> reported += error },
        )

        loader.manualSelect(ManualSelectItem("provider-a", "ep-1", "Episode 1"), testRef("server-1", "media-1"))
        advanceUntilIdle()

        assertTrue(reported.isEmpty(), "Cancellation must not be reported as a write failure")
        assertNull(panel.manualFetchDomainError)
        assertNull(panel.manualFetchError)
        assertFalse(panel.manualFetchLoading, "Cancelled active request must clear manualFetchLoading")
        assertTrue(target.loadedIds.isEmpty(), "Cancelled binding write must not commit danmaku")
    }

    @Test
    fun manualSelectBindingWriteFailureWithoutCallbackLogsSanitizedDiagnosticsWithoutLeaks() = runTest {
        val rootCause = RuntimeException("inner /var/private/secret.db?sig=nested_marker_51")
        val failure = IllegalStateException(
            "$sensitiveBindingErrorMessage&extra=review_marker_51",
            rootCause,
        )
        val repository = object : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                throw failure
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("d1")))
            },
        )
        val consoleLogger = RecordingLogger()
        val recordingSink = RecordingLogSink()
        val storageLogger = StorageBackedLogger(consoleLogger, recordingSink, this)
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = storageLogger,
            onSettingsWriteFailure = null,
        )

        loader.manualSelect(ManualSelectItem("provider-a", "ep-1", "Episode 1"), testRef("server-1", "media-1"))
        advanceUntilIdle()
        storageLogger.close()

        assertFalse(panel.manualFetchLoading)
        assertTrue(target.loadedIds.isEmpty())
        assertEquals(DomainErrorCode.DanmakuBindingSaveFailed, panel.manualFetchDomainError?.code)

        val allSensitive = sensitiveFragments + listOf("review_marker_51", "/var/private/secret.db", "nested_marker_51")
        assertEquals(1, consoleLogger.entries.size)
        val consoleEntry = consoleLogger.entries.single()
        assertEquals(LogLevel.Error, consoleEntry.level)
        assertEquals("PlayerDanmakuEffect", consoleEntry.tag)
        assertTrue(consoleEntry.message.contains("设置写入失败: $DanmakuBindingSaveOperation"), consoleEntry.message)
        assertTrue(consoleEntry.message.contains("IllegalStateException"), consoleEntry.message)
        assertTrue(consoleEntry.message.contains("RuntimeException"), consoleEntry.message)
        assertNull(consoleEntry.cause, "No-callback binding write failure must not pass raw Throwable to logger")
        val consoleSerialized = listOfNotNull(
            consoleEntry.tag,
            consoleEntry.message,
            consoleEntry.cause?.toString(),
            consoleEntry.context?.toString(),
        ).joinToString(" | ")
        allSensitive.forEach { fragment ->
            assertFalse(consoleSerialized.contains(fragment), "Console log leaked $fragment: $consoleSerialized")
        }

        assertEquals(1, recordingSink.entries.size)
        val persistedEntry = recordingSink.entries.single()
        assertEquals(LogLevel.Error, persistedEntry.level)
        assertEquals("PlayerDanmakuEffect", persistedEntry.tag)
        assertTrue(persistedEntry.message.contains("设置写入失败: $DanmakuBindingSaveOperation"), persistedEntry.message)
        assertTrue(persistedEntry.message.contains("IllegalStateException"), persistedEntry.message)
        assertTrue(persistedEntry.message.contains("RuntimeException"), persistedEntry.message)
        assertNull(persistedEntry.throwableMessage, "Persistent log must not store raw throwableMessage")
        val persistedSerialized = persistedEntry.toString()
        allSensitive.forEach { fragment ->
            assertFalse(persistedSerialized.contains(fragment), "Persistent LogEntry leaked $fragment: $persistedSerialized")
        }
    }

    @Test
    fun manualSelectBindingWriteCancellationAllowsReselectionWithoutErrorOrFakeSuccess() = runTest {
        var cancelNextBinding = true
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                if (cancelNextBinding) {
                    cancelNextBinding = false
                    throw CancellationException("binding write cancelled")
                }
                delegate.setBinding(serverId, mediaId, episodeId)
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, episodeId ->
                DomainResult.Success(testOutcome("SrcManual", "ShowTitle", listOf("dm-$episodeId")))
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        panel.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "provider-a",
                    sourceName = "SrcManual",
                    matches = emptyList(),
                    error = null,
                ),
            ),
        )
        val reported = mutableListOf<Throwable>()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = null,
            onSettingsWriteFailure = { _, error -> reported += error },
        )

        val mediaRef = testRef("server-1", "media-1")
        loader.manualSelect(ManualSelectItem("provider-a", "ep-1", "Episode 1"), mediaRef)
        advanceUntilIdle()

        // 取消后解除加载态且保留现有搜索结果，不报错、不误提交、不走假成功。
        assertFalse(panel.manualFetchLoading)
        assertTrue(reported.isEmpty())
        assertNull(panel.manualFetchError)
        assertNull(panel.manualFetchDomainError)
        assertTrue(target.loadedIds.isEmpty())
        assertNull(panel.currentSourceName)
        assertEquals(listOf("provider-a"), panel.manualSearchResults.map { it.providerId })

        // 用户可以立即重新选集并正常提交。
        loader.manualSelect(ManualSelectItem("provider-a", "ep-2", "Episode 2"), mediaRef)
        advanceUntilIdle()

        assertFalse(panel.manualFetchLoading)
        assertTrue(reported.isEmpty())
        assertNull(panel.manualFetchError)
        assertNull(panel.manualFetchDomainError)
        assertEquals(listOf("dm-ep-2"), target.loadedIds)
        assertEquals("SrcManual", panel.currentSourceName)
        assertEquals("provider-a|ep-2", delegate.getBinding("server-1", "media-1"))
    }

    @Test
    fun supersededManualSelectCancellationDoesNotClearNewerRequestLoadingState() = runTest {
        val gateA = CompletableDeferred<Unit>()
        val gateB = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                if (episodeId == "provA|epA") {
                    withContext(NonCancellable) { gateA.await() }
                    throw CancellationException("late cancellation from superseded request A")
                }
                delegate.setBinding(serverId, mediaId, episodeId)
            }
        }
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { providerId, _ ->
                if (providerId == "provA") {
                    DomainResult.Success(testOutcome("SrcA", "ShowA", listOf("a1")))
                } else {
                    gateB.await()
                }
            },
        )
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val reported = mutableListOf<Throwable>()
        val loader = PlayerDanmakuLoader(
            scope = this,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = null,
            onSettingsWriteFailure = { _, error -> reported += error },
        )

        val mediaRef = testRef("server-1", "media-1")
        loader.manualSelect(ManualSelectItem("provA", "epA", "EpA"), mediaRef)
        advanceUntilIdle()
        assertTrue(panel.manualFetchLoading, "Precondition: request A is suspended in setBinding")

        // 新请求 B 接管当前令牌并处于加载态。
        loader.manualSelect(ManualSelectItem("provB", "epB", "EpB"), mediaRef)
        advanceUntilIdle()
        assertTrue(panel.manualFetchLoading, "Precondition: request B owns manualFetchLoading")

        // 旧请求 A 在被 B 接管后才抛出取消：不得清掉 B 的加载态，也不得报错或误提交。
        gateA.complete(Unit)
        advanceUntilIdle()
        assertTrue(panel.manualFetchLoading, "Superseded request A cancellation must not clear B's loading state")
        assertTrue(reported.isEmpty())
        assertNull(panel.manualFetchError)
        assertNull(panel.manualFetchDomainError)
        assertTrue(target.loadedIds.isEmpty())

        // B 完成后正常提交并结束加载态。
        gateB.complete(DomainResult.Success(testOutcome("SrcB", "ShowB", listOf("b1"))))
        advanceUntilIdle()
        assertFalse(panel.manualFetchLoading)
        assertEquals(listOf("b1"), target.loadedIds)
        assertEquals("SrcB", panel.currentSourceName)
        assertEquals("provB|epB", delegate.getBinding("server-1", "media-1"))
    }
}
