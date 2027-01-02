package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.data.danmaku.DanmakuResolveOutcome
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.currentPageScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDanmakuSupervisedScopeTest {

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

    private val sensitiveMessage =
        "SQLITE_CORRUPT at C:\\Users\\alice\\AppData\\Local\\yanamix\\settings.db " +
            "for https://cdn.example.invalid/danmaku?token=secret_tok_99"

    private val sensitiveFragments = listOf(
        "C:\\Users\\alice",
        "settings.db",
        "cdn.example.invalid",
        "secret_tok_99",
        "SQLITE_CORRUPT",
    )

    private fun assertNoSensitiveLeak(logger: RecordingLogger) {
        logger.entries.forEach { entry ->
            assertNull(entry.cause, "Sanitized log must not pass raw Throwable cause: ${entry.message}")
            val serialized = listOfNotNull(entry.tag, entry.message, entry.context?.toString()).joinToString(" | ")
            sensitiveFragments.forEach { fragment ->
                assertFalse(serialized.contains(fragment), "Log leaked $fragment: $serialized")
            }
        }
    }

    @Test
    fun getBindingStorageFailureReportsReadFailureWithoutOverwritingAndLeavesSessionActive() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        delegate.setConfig(DanmakuConfig(enabled = true, opacity = 0.65f))
        delegate.setBinding("server-1", "media-1", "provider-a|existing-ep")

        val storageFailure = IllegalStateException(sensitiveMessage)
        val writes = mutableListOf<String>()
        var failBindingRead = true
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getBinding(serverId: String, mediaId: String): String? {
                if (failBindingRead) throw storageFailure
                return delegate.getBinding(serverId, mediaId)
            }

            override suspend fun setBinding(serverId: String, mediaId: String, episodeId: String) {
                writes += "setBinding:$episodeId"
                delegate.setBinding(serverId, mediaId, episodeId)
            }

            override suspend fun setConfig(config: DanmakuConfig) {
                writes += "setConfig"
                delegate.setConfig(config)
            }
        }

        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(this, logger)
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val readFailures = mutableListOf<Pair<String, Throwable>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("AutoSrc", "Show", listOf("auto-1"))) },
            onSearch = {
                DomainResult.Success(
                    listOf(
                        DanmakuSourceSearchResult(
                            providerId = "provider-a",
                            sourceName = "SrcA",
                            matches = listOf(
                                DanmakuMatch(
                                    episodeId = "ep-1",
                                    title = "Ep 1",
                                    score = 1.0,
                                    providerId = "provider-a",
                                ),
                            ),
                            error = null,
                        ),
                    ),
                )
            },
            onCountDanmaku = { _, _ -> DomainResult.Success(42) },
        )
        val loader = PlayerDanmakuLoader(
            scope = scope,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = logger,
            onSettingsReadFailure = { operation, error -> readFailures += operation to error },
        )
        val writer = PlayerDanmakuSettingsWriter(scope, repository, logger, null)

        val media = testMedia("m1", "Show")
        loader.onMediaScopeChanged(testIdentity(media, testRef("server-1", "media-1")), enabled = true)
        advanceUntilIdle()

        assertEquals(1, readFailures.size)
        assertEquals(DanmakuBindingReadOperation, readFailures.single().first)
        assertSame(storageFailure, readFailures.single().second)
        val bindingFailure = assertIs<DomainError.StorageFailure>(panel.loadFailure)
        assertTrue(bindingFailure.message.contains("IllegalStateException"))
        sensitiveFragments.forEach { fragment ->
            assertFalse(bindingFailure.message.contains(fragment), "loadFailure leaked $fragment")
        }
        assertTrue(writes.isEmpty(), "Binding read failure must not overwrite stored bindings or config")
        assertEquals("provider-a|existing-ep", delegate.getBinding("server-1", "media-1"))
        assertEquals(0.65f, delegate.getConfig().opacity)
        assertTrue(scope.isActive)

        // Subsequent operations on the same supervised scope continue to work.
        writer.updateConfig { it.copy(opacity = 0.5f) }
        launchPlayerDanmakuManualSearch(scope, media, "Show", useCase, panel, logger)
        advanceUntilIdle()
        assertEquals(0.5f, delegate.getConfig().opacity)
        assertEquals(1, panel.manualSearchResults.size)

        val countLoader = PlayerDanmakuCountLoader(scope, useCase, panel, logger)
        countLoader.requestCounts(
            ManualCountLoadRequest("provider-a", panel.manualSearchResults.single().matches),
        )
        loader.rematch()
        advanceUntilIdle()
        assertEquals(
            DanmakuCountState.Loaded(42),
            panel.manualCounts[DanmakuPanelState.countKey("provider-a", "ep-1")],
        )
        assertEquals(listOf("auto-1"), target.loadedIds)
        assertNull(panel.loadFailure)

        scope.close()
    }

    @Test
    fun getBindingStorageFailureWithoutCallbackLogsSanitizedErrorAndStaleFailureIsIgnored() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repository = object : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
            override suspend fun getBinding(serverId: String, mediaId: String): String? {
                if (mediaId == "stale") {
                    withContext(NonCancellable) { gate.await() }
                }
                throw IllegalStateException(sensitiveMessage)
            }
        }
        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(this, logger)
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val useCase = FakeDanmakuUseCase(
            onResolve = { DomainResult.Success(testOutcome("Src", "Show", listOf("d1"))) },
        )
        val loader = PlayerDanmakuLoader(
            scope = scope,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = logger,
            onSettingsReadFailure = null,
        )

        // 1. Stale getBinding failure after media switch is ignored.
        loader.onMediaScopeChanged(testIdentity(testMedia("m-stale", "Stale"), testRef("s", "stale")), enabled = true)
        advanceUntilIdle()
        loader.onMediaScopeChanged(testIdentity(testMedia("m-new", "New"), null), enabled = true)
        advanceUntilIdle()
        assertEquals(listOf("d1"), target.loadedIds)

        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(panel.loadFailure, "Superseded getBinding failure must not overwrite newer media state")
        assertTrue(logger.entries.none { it.level == LogLevel.Error })

        // 2. Active getBinding failure with null callback logs sanitized Error.
        loader.onMediaScopeChanged(testIdentity(testMedia("m-active", "Active"), testRef("s", "active")), enabled = true)
        advanceUntilIdle()
        assertNotNull(panel.loadFailure)
        val errorEntry = logger.entries.single { it.level == LogLevel.Error }
        assertTrue(errorEntry.message.contains(DanmakuBindingReadOperation))
        assertTrue(errorEntry.message.contains("IllegalStateException"))
        assertEquals(LogDomain.Danmaku, errorEntry.context?.domain)
        assertNoSensitiveLeak(logger)

        scope.close()
    }

    @Test
    fun manualSearchUnexpectedExceptionClearsLoadingAndDoesNotCancelSiblingTasks() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(this, logger)
        val panel = DanmakuPanelState()
        val siblingGate = CompletableDeferred<DomainResult<DanmakuResolveOutcome>>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { siblingGate.await() },
            onSearch = { throw IllegalStateException(sensitiveMessage, RuntimeException("inner-secret")) },
        )
        val target = RecordingDanmakuLoadHost()
        val loader = PlayerDanmakuLoader(scope, useCase, delegate, target, panel, logger)
        val writer = PlayerDanmakuSettingsWriter(scope, delegate, logger, null)

        val media = testMedia("m1", "Show")
        loader.onMediaScopeChanged(testIdentity(media, null), enabled = true)
        advanceUntilIdle()

        launchPlayerDanmakuManualSearch(scope, media, "Show", useCase, panel, logger)
        advanceUntilIdle()

        assertFalse(panel.manualSearchLoading, "manualSearchLoading must not stay stuck after exception")
        assertNotNull(panel.manualSearchError)
        sensitiveFragments.forEach { fragment ->
            assertFalse(panel.manualSearchError!!.contains(fragment))
        }
        val warning = logger.entries.single { it.level == LogLevel.Warning }
        assertTrue(warning.message.contains("IllegalStateException"))
        assertTrue(warning.message.contains("RuntimeException"))
        assertNoSensitiveLeak(logger)

        // Sibling loader coroutine and settings writer remain active.
        assertTrue(scope.isActive)
        siblingGate.complete(DomainResult.Success(testOutcome("Auto", "Show", listOf("d1"))))
        writer.updateConfig { it.copy(opacity = 0.3f) }
        advanceUntilIdle()

        assertEquals(listOf("d1"), target.loadedIds)
        assertEquals(0.3f, delegate.getConfig().opacity)

        scope.close()
    }

    @Test
    fun loadCountsSingleItemExceptionMarksOnlyThatItemFailedAndKeepsSiblingsAndWriterActive() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(this, logger)
        val panel = DanmakuPanelState()
        val goodGate = CompletableDeferred<DomainResult<Int>>()
        val useCase = FakeDanmakuUseCase(
            onCountDanmaku = { _, episodeId ->
                if (episodeId == "ep-bad") {
                    throw IllegalStateException(sensitiveMessage)
                } else {
                    goodGate.await()
                }
            },
        )
        val writer = PlayerDanmakuSettingsWriter(scope, delegate, logger, null)

        panel.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "provider-a",
                    sourceName = "SrcA",
                    matches = listOf(
                        DanmakuMatch(
                            episodeId = "ep-bad",
                            title = "Bad Ep",
                            score = 0.9,
                            providerId = "provider-a",
                        ),
                        DanmakuMatch(
                            episodeId = "ep-good",
                            title = "Good Ep",
                            score = 1.0,
                            providerId = "provider-a",
                        ),
                    ),
                    error = null,
                ),
            ),
        )

        val countLoader = PlayerDanmakuCountLoader(scope, useCase, panel, logger)
        countLoader.requestCounts(
            ManualCountLoadRequest("provider-a", panel.manualSearchResults.single().matches),
        )
        advanceUntilIdle()

        val badKey = DanmakuPanelState.countKey("provider-a", "ep-bad")
        val goodKey = DanmakuPanelState.countKey("provider-a", "ep-good")
        assertEquals(DanmakuCountState.Failed, panel.manualCounts[badKey])
        assertEquals(DanmakuCountState.Loading, panel.manualCounts[goodKey])
        assertTrue(scope.isActive)

        val warning = logger.entries.single { it.level == LogLevel.Warning }
        assertTrue(warning.message.contains("IllegalStateException"))
        assertNoSensitiveLeak(logger)

        goodGate.complete(DomainResult.Success(128))
        writer.updateConfig { it.copy(speed = 1.5f) }
        advanceUntilIdle()

        assertEquals(DanmakuCountState.Loaded(128), panel.manualCounts[goodKey])
        assertEquals(1.5f, delegate.getConfig().speed)

        scope.close()
    }

    @Test
    fun loaderGuardsUnexpectedExceptionsFromManualFetchAndResolveWithoutStuckLoading() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        delegate.setBinding("s1", "m-bound", "provider-a|ep-bound")
        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(this, logger)
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val useCase = FakeDanmakuUseCase(
            onManualFetch = { _, _ -> throw IllegalStateException(sensitiveMessage) },
            onResolve = { throw RuntimeException(sensitiveMessage) },
        )
        val loader = PlayerDanmakuLoader(scope, useCase, delegate, target, panel, logger)

        // 1. manualSelect -> useCase.manualFetch throws
        loader.manualSelect(ManualSelectItem("provider-a", "ep-1", "Ep 1"), testRef("s1", "m1"))
        advanceUntilIdle()
        assertFalse(panel.manualFetchLoading, "manualFetchLoading must not stay stuck")
        assertIs<DomainError.ExternalFailure>(panel.manualFetchDomainError)
        assertNotNull(panel.manualFetchError)
        assertTrue(scope.isActive)

        // 2. runMediaLoad -> bound useCase.manualFetch throws
        loader.onMediaScopeChanged(testIdentity(testMedia("m-bound", "Bound"), testRef("s1", "m-bound")), enabled = true)
        advanceUntilIdle()
        val boundFailure = assertIs<DomainError.ExternalFailure>(panel.loadFailure)
        assertTrue(boundFailure.message.contains("IllegalStateException"))
        assertTrue(scope.isActive)

        // 3. runAutoMatch -> useCase.resolve throws
        loader.onMediaScopeChanged(testIdentity(testMedia("m-auto", "Auto"), null), enabled = true)
        advanceUntilIdle()
        val autoFailure = assertIs<DomainError.ExternalFailure>(panel.loadFailure)
        assertTrue(autoFailure.message.contains("RuntimeException"))
        assertTrue(scope.isActive)

        assertEquals(3, logger.entries.count { it.level == LogLevel.Warning })
        assertNoSensitiveLeak(logger)

        scope.close()
    }

    @Test
    fun cancellationExceptionsPropagateCleanlyWithoutFailureCallbacksOrLogs() = runTest {
        val delegate = FakeDanmakuSettingsRepository()
        val repository = object : DanmakuSettingsRepository by delegate {
            override suspend fun getBinding(serverId: String, mediaId: String): String? {
                throw CancellationException("binding read cancelled")
            }
        }
        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(this, logger)
        val target = RecordingDanmakuLoadHost()
        val panel = DanmakuPanelState()
        val readFailures = mutableListOf<Throwable>()
        val useCase = FakeDanmakuUseCase(
            onResolve = { throw CancellationException("resolve cancelled") },
            onManualFetch = { _, _ -> throw CancellationException("manualFetch cancelled") },
            onSearch = { throw CancellationException("search cancelled") },
            onCountDanmaku = { _, _ -> throw CancellationException("count cancelled") },
        )
        val loader = PlayerDanmakuLoader(
            scope = scope,
            useCase = useCase,
            settingsRepository = repository,
            host = target,
            panelState = panel,
            logger = logger,
            onSettingsReadFailure = { _, error -> readFailures += error },
        )

        val media = testMedia("m1", "Show")
        loader.onMediaScopeChanged(testIdentity(media, testRef("s1", "m1")), enabled = true)
        advanceUntilIdle()
        assertTrue(readFailures.isEmpty())
        assertNull(panel.loadFailure)

        loader.onMediaScopeChanged(testIdentity(testMedia("m2", "Show2"), null), enabled = true)
        advanceUntilIdle()
        assertNull(panel.loadFailure)

        loader.manualSelect(ManualSelectItem("p", "ep1", "Ep 1"), null)
        advanceUntilIdle()
        assertFalse(panel.manualFetchLoading)
        assertNull(panel.manualFetchError)
        assertNull(panel.manualFetchDomainError)

        launchPlayerDanmakuManualSearch(scope, media, "Show", useCase, panel, logger)
        advanceUntilIdle()
        assertFalse(panel.manualSearchLoading)
        assertNull(panel.manualSearchError)

        panel.manualSearchSuccess(
            listOf(
                DanmakuSourceSearchResult(
                    providerId = "p",
                    sourceName = "P",
                    matches = listOf(
                        DanmakuMatch(
                            episodeId = "ep1",
                            title = "Ep 1",
                            score = 1.0,
                            providerId = "p",
                        ),
                    ),
                    error = null,
                ),
            ),
        )
        val countLoader = PlayerDanmakuCountLoader(scope, useCase, panel, logger)
        countLoader.requestCounts(
            ManualCountLoadRequest("p", panel.manualSearchResults.single().matches),
        )
        advanceUntilIdle()
        assertNull(panel.manualCounts[DanmakuPanelState.countKey("p", "ep1")])

        assertTrue(logger.entries.isEmpty(), "CancellationException must not emit warning/error logs: ${logger.entries}")
        assertTrue(scope.isActive)

        scope.close()
    }

    @Test
    fun playerDanmakuScopeRememberObserverCancelsInFlightCoroutinesAndHandlesUnhandledExceptions() = runTest {
        val parentScope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        val logger = RecordingLogger()
        val scope = PlayerDanmakuScope(parentScope, logger)

        var observedPageScope: String? = null
        scope.launch { observedPageScope = currentPageScope() }
        advanceUntilIdle()
        assertEquals(PlayerPageScope, observedPageScope)

        // Direct unhandled non-cancellation exception is logged sanitized and does not cancel siblings.
        val siblingDone = CompletableDeferred<Unit>()
        scope.launch {
            throw IllegalStateException(sensitiveMessage)
        }
        scope.launch {
            siblingDone.complete(Unit)
        }
        advanceUntilIdle()

        assertTrue(siblingDone.isCompleted)
        assertTrue(scope.isActive)
        assertTrue(parentScope.isActive)
        assertEquals(1, logger.entries.size)
        assertEquals(LogLevel.Error, logger.entries.single().level)
        assertTrue(logger.entries.single().message.contains("IllegalStateException"))
        assertNoSensitiveLeak(logger)

        // Leaving composition (onForgotten) cancels all in-flight coroutines without cancelling parent.
        val inFlight = scope.launch {
            CompletableDeferred<Unit>().await()
        }
        advanceUntilIdle()
        assertTrue(inFlight.isActive)

        scope.onForgotten()
        advanceUntilIdle()
        assertTrue(inFlight.isCancelled)
        assertFalse(scope.isActive)
        assertTrue(parentScope.isActive)
        assertEquals(1, logger.entries.size, "Disposal cancellation must not log an error")

        // Abandoned composition (onAbandoned) also cancels the supervised scope cleanly.
        val abandonedScope = PlayerDanmakuScope(parentScope, logger)
        val abandonedJob = abandonedScope.launch {
            CompletableDeferred<Unit>().await()
        }
        advanceUntilIdle()
        abandonedScope.onAbandoned()
        advanceUntilIdle()
        assertTrue(abandonedJob.isCancelled)
        assertFalse(abandonedScope.isActive)
        assertEquals(1, logger.entries.size)

        parentScope.coroutineContext[Job]?.cancel()
    }
}
