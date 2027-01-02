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
}
