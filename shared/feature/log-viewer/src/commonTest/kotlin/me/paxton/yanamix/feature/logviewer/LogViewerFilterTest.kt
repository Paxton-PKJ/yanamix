package me.paxton.yanamix.feature.logviewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogEntry
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevel

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewerFilterTest {
    private class FakeLogStorage(
        private val entries: MutableList<LogEntry>,
    ) : LogStorage {
        private val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val changes: Flow<Unit> = updates

        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
            entries
                .asReversed()
                .filter { minLevel == null || it.level >= minLevel }
                .take(maxCount)

        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> =
            entries
                .asReversed()
                .filter { it.tag == tag && (minLevel == null || it.level >= minLevel) }
                .take(maxCount)

        override suspend fun clearAllLogs() {
            entries.clear()
            updates.tryEmit(Unit)
        }

        override suspend fun getLogCount(): Long = entries.size.toLong()
    }

    @Test
    fun filtersByFreeTextQueryAndLogDomainMultiSelect() = runTest {
        val storage = FakeLogStorage(
            mutableListOf(
                LogEntry(
                    timestamp = 1_000L,
                    level = LogLevel.Info,
                    tag = "PlaybackUseCase",
                    message = "Start playback https://host/video?api_key=SECRET123",
                    context = LogContext(domain = LogDomain.Playback),
                ),
                LogEntry(
                    timestamp = 2_000L,
                    level = LogLevel.Warning,
                    tag = "LibraryRepository",
                    message = "Library sync slow",
                    context = LogContext(domain = LogDomain.Library),
                ),
                LogEntry(
                    timestamp = 3_000L,
                    level = LogLevel.Error,
                    tag = "SearchUseCase",
                    message = "Search timeout",
                    context = LogContext(domain = LogDomain.Search),
                ),
            ),
        )
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val holderScope = CoroutineScope(dispatcher)
        try {
            val holder = LogViewerStateHolder(
                logStorage = storage,
                scope = holderScope,
                workDispatcher = dispatcher,
            )
            val initial = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(3, initial.nodes.size)
            assertEquals(3, initial.availableDomains.size)

            // Domain multi-select: select Playback only.
            holder.toggleDomain(LogDomain.Playback)
            val playbackOnly = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(1, playbackOnly.nodes.size)
            assertEquals(setOf(LogDomain.Playback), playbackOnly.selectedDomains)

            // Add Search domain -> now 2 domains selected.
            holder.toggleDomain(LogDomain.Search)
            val playbackAndSearch = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(2, playbackAndSearch.nodes.size)

            // Free-text query narrows down within selected domains.
            holder.setQuery("timeout")
            val queryFiltered = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(1, queryFiltered.nodes.size)
            assertEquals("timeout", queryFiltered.query)

            // Clearing query & domain restores all 3 nodes.
            holder.setQuery("")
            holder.clearDomainSelection()
            val restored = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(3, restored.nodes.size)

            // Clipboard formatter must redact secrets before copying.
            val copied = formatVisibleAppLogsForClipboard(restored)
            assertFalse(copied.contains("SECRET123"), "Copied app logs must redact api_key")
            assertTrue(copied.contains("PlaybackUseCase"))
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun formatVisibleMpvLogsForClipboardRedactsSecrets() {
        val entry = MpvLogEntry(
            sequence = 1L,
            timestamp = 1_000L,
            level = MpvLogLevel.Info,
            rawLevel = 50,
            prefix = "ffmpeg",
            line = "Opening https://user:secretpw@media.local/stream?token=MPVTOK&x-mediabrowser-token=MBCLIP from /Users/charlie/Movies/ep1.mkv",
            sessionId = 1L,
            instanceHandle = 1L,
        )
        val state = MpvLogViewerUiState.Content(
            sessions = listOf(
                MpvSessionNode(
                    sessionId = 1L,
                    label = "Episode 1",
                    startedAt = 1_000L,
                    entryCount = 1,
                    maxLevel = MpvLogLevel.Info,
                    modules = listOf(
                        MpvModuleNode(
                            prefix = "ffmpeg",
                            entries = listOf(entry),
                            maxLevel = MpvLogLevel.Info,
                        ),
                    ),
                    sortTimestamp = 1_000L,
                ),
            ),
            totalCount = 1,
            matchedCount = 1,
            availableModules = listOf(MpvModuleFacet(prefix = "ffmpeg", count = 1)),
            filter = MpvLogFilter(),
        )

        val copied = formatVisibleMpvLogsForClipboard(state)
        assertFalse(copied.contains("secretpw"))
        assertFalse(copied.contains("MPVTOK"))
        assertFalse(copied.contains("MBCLIP"))
        assertFalse(copied.contains("charlie"))
        assertTrue(copied.contains("/Users/[REDACTED]/Movies/ep1.mkv"))
        assertTrue(copied.contains("ffmpeg"))

        val appState = LogViewerUiState.Content(
            nodes = listOf(
                LogNode.Standalone(
                    entry = LogEntry(
                        timestamp = 1_000L,
                        level = LogLevel.Error,
                        tag = "EmbyClient",
                        message = "Failed C:\\Users\\Alice\\cache X-MediaBrowser-Token: mb-app-secret GET /Users/AuthenticateByName",
                        throwableMessage = "IOException: /home/bob/data",
                    ),
                ),
            ),
            totalCount = 1L,
            filterLevel = null,
        )
        val copiedApp = formatVisibleAppLogsForClipboard(appState)
        assertFalse(copiedApp.contains("Alice"))
        assertFalse(copiedApp.contains("bob"))
        assertFalse(copiedApp.contains("mb-app-secret"))
        assertTrue(copiedApp.contains("C:\\Users\\[REDACTED]\\cache"))
        assertTrue(copiedApp.contains("/home/[REDACTED]/data"))
        assertTrue(copiedApp.contains("X-MediaBrowser-Token: [REDACTED]"))
        assertTrue(copiedApp.contains("GET /Users/AuthenticateByName"))
    }

    @Test
    fun matchesQueryMatchesPersistedStackTraceFrames() = runTest {
        val storage = FakeLogStorage(
            mutableListOf(
                LogEntry(
                    timestamp = 1_000L,
                    level = LogLevel.Error,
                    tag = "PlaybackUseCase",
                    message = "Playback failed",
                    throwableMessage = "IllegalStateException: boom",
                    stackTrace = "java.lang.IllegalStateException: boom\n\tat me.paxton.yanamix.UniqueStandaloneFrame(Playback.kt:42)",
                    context = LogContext(domain = LogDomain.Playback),
                ),
                LogEntry(
                    timestamp = 2_000L,
                    level = LogLevel.Error,
                    tag = "LibraryRepo",
                    message = "Refresh failed",
                    throwableMessage = "IOException: timeout",
                    stackTrace = "java.io.IOException: timeout\n\tat me.paxton.yanamix.UniqueOperationFrame(Library.kt:88)",
                    context = LogContext(domain = LogDomain.Library, operation = "RefreshLibrary"),
                    traceId = "trace-op-1",
                ),
                LogEntry(
                    timestamp = 3_000L,
                    level = LogLevel.Info,
                    tag = "Other",
                    message = "Healthy log without stack trace",
                ),
            ),
        )
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val holderScope = CoroutineScope(dispatcher)
        try {
            val holder = LogViewerStateHolder(
                logStorage = storage,
                scope = holderScope,
                workDispatcher = dispatcher,
            )

            holder.setQuery("uniquestandaloneframe")
            val standaloneMatch = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(1, standaloneMatch.nodes.size)
            assertIs<LogNode.Standalone>(standaloneMatch.nodes.single())

            holder.setQuery("UNIQUEOPERATIONFRAME")
            val operationMatch = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertEquals(1, operationMatch.nodes.size)
            assertIs<LogNode.Operation>(operationMatch.nodes.single())

            holder.setQuery("NoSuchFrameAnywhere")
            val noMatch = assertIs<LogViewerUiState.Content>(holder.state.value)
            assertTrue(noMatch.nodes.isEmpty())
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun formatVisibleAppLogsForClipboardIncludesIndentedRedactedStackTraceAndOmitsBlank() {
        val standaloneWithTrace = LogEntry(
            timestamp = 1_000L,
            level = LogLevel.Error,
            tag = "AuthClient",
            message = "Token refresh failed",
            throwableMessage = "RuntimeException: denied",
            stackTrace = "java.lang.RuntimeException: denied https://host/auth?api_key=TOPSECRET99\n\tat me.paxton.AuthClient.refresh(AuthClient.kt:17)\n",
        )
        val standaloneTraceOnlyNoMessage = LogEntry(
            timestamp = 2_000L,
            level = LogLevel.Warning,
            tag = "CacheWorker",
            message = "Recovered from error",
            throwableMessage = null,
            stackTrace = "java.lang.IllegalStateException\n\tat me.paxton.CacheWorker.run(CacheWorker.kt:9)",
        )
        val standaloneBlankAndNull = listOf(
            LogEntry(
                timestamp = 3_000L,
                level = LogLevel.Info,
                tag = "BlankTraceTag",
                message = "Blank trace entry",
                stackTrace = "   \n\t  ",
            ),
            LogEntry(
                timestamp = 4_000L,
                level = LogLevel.Info,
                tag = "NullTraceTag",
                message = "Null trace entry",
                stackTrace = null,
            ),
        )
        val operationChildWithTrace = LogEntry(
            timestamp = 5_000L,
            level = LogLevel.Error,
            tag = "MediaRepo",
            message = "Sync failed",
            throwableMessage = "IOException: reset",
            stackTrace = "java.io.IOException: reset\n\tat me.paxton.MediaRepo.sync(MediaRepo.kt:55)",
            context = LogContext(domain = LogDomain.Library, operation = "SyncMedia"),
            traceId = "trace-copy-1",
        )

        val nodes = buildLogTree(
            listOf(
                standaloneWithTrace,
                standaloneTraceOnlyNoMessage,
                *standaloneBlankAndNull.toTypedArray(),
                operationChildWithTrace,
            ),
        )
        val state = LogViewerUiState.Content(
            nodes = nodes,
            totalCount = 5L,
            filterLevel = null,
        )

        val copied = formatVisibleAppLogsForClipboard(state)
        val lines = copied.lines()

        // Secret inside stackTrace must be redacted.
        assertFalse(copied.contains("TOPSECRET99"), "Copied logs must redact secrets inside stackTrace")

        // Standalone entry with throwableMessage + stackTrace has consistent indentation.
        assertTrue(lines.any { it == "  Throwable: RuntimeException: denied" })
        assertTrue(lines.any { it.startsWith("    java.lang.RuntimeException: denied ") })
        assertTrue(lines.any { it == "    \tat me.paxton.AuthClient.refresh(AuthClient.kt:17)" })

        // Standalone entry with stackTrace but null throwableMessage still exports stackTrace lines.
        assertTrue(lines.any { it == "    java.lang.IllegalStateException" })
        assertTrue(lines.any { it == "    \tat me.paxton.CacheWorker.run(CacheWorker.kt:9)" })

        // Operation child entry (indent = "  ") indents Throwable by 4 spaces and stackTrace by 6 spaces.
        assertTrue(lines.any { it == "    Throwable: IOException: reset" })
        assertTrue(lines.any { it == "      java.io.IOException: reset" })
        assertTrue(lines.any { it == "      \tat me.paxton.MediaRepo.sync(MediaRepo.kt:55)" })

        // Null and blank stack traces must not emit blank or whitespace-only lines.
        assertTrue(lines.none { it.isBlank() }, "Blank/null stackTrace must not produce blank lines:\n$copied")
    }
}
