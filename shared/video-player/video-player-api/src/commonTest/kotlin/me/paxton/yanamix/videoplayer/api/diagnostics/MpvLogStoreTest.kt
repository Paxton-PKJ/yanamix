package me.paxton.yanamix.videoplayer.api.diagnostics

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.paxton.yanamix.platform.api.diagnostics.LogRedactor

@OptIn(ExperimentalCoroutinesApi::class)
class MpvLogStoreTest {

    @Test
    fun writtenLineIsStoredWithNormalizedLevelAndRawLevelPreserved() = storeTest { store ->
        store.write(rawLevel = MpvLogLevels.WARN, prefix = "vo/gpu-next", line = "boom", instanceHandle = 7L)

        val entry = store.snapshot().entries.single()
        assertEquals(MpvLogLevel.Warn, entry.level)
        // 原始数值必须原样保留：排查时要能与 mpv 文档/终端输出直接对照。
        assertEquals(MpvLogLevels.WARN, entry.rawLevel)
        assertEquals("vo/gpu-next", entry.prefix)
        assertEquals("boom", entry.line)
        assertEquals(7L, entry.instanceHandle)
    }

    @Test
    fun levelNormalizationCoversEveryMpvLevelAndUnknownHigherValuesDegradeToTrace() {
        assertEquals(MpvLogLevel.Fatal, MpvLogLevels.normalize(MpvLogLevels.FATAL))
        assertEquals(MpvLogLevel.Error, MpvLogLevels.normalize(MpvLogLevels.ERROR))
        assertEquals(MpvLogLevel.Warn, MpvLogLevels.normalize(MpvLogLevels.WARN))
        assertEquals(MpvLogLevel.Info, MpvLogLevels.normalize(MpvLogLevels.INFO))
        assertEquals(MpvLogLevel.Verbose, MpvLogLevels.normalize(MpvLogLevels.VERBOSE))
        assertEquals(MpvLogLevel.Debug, MpvLogLevels.normalize(MpvLogLevels.DEBUG))
        assertEquals(MpvLogLevel.Trace, MpvLogLevels.normalize(MpvLogLevels.TRACE))
        // 区间判定：留空档里的取值归入相邻的已知级别，不掉进"未知"分支被丢掉。
        assertEquals(MpvLogLevel.Error, MpvLogLevels.normalize(15))
        assertEquals(MpvLogLevel.Trace, MpvLogLevels.normalize(999))
    }

    @Test
    fun severityOrderMatchesAppLogLevelDirectionSoMinLevelFilteringWorks() {
        // 方向必须是"升序严重度"，与应用日志 LogLevel 同构——查看器的 `>= minLevel` 与 `maxOf` 都依赖它。
        // mpv 自己的数值方向相反（越小越严重），这条把换算方向钉住。
        assertTrue(MpvLogLevel.Fatal > MpvLogLevel.Error)
        assertTrue(MpvLogLevel.Error > MpvLogLevel.Warn)
        assertTrue(MpvLogLevel.Warn > MpvLogLevel.Info)
        assertTrue(MpvLogLevel.Info > MpvLogLevel.Verbose)
        assertTrue(MpvLogLevel.Verbose > MpvLogLevel.Debug)
        assertTrue(MpvLogLevel.Debug > MpvLogLevel.Trace)
        assertTrue(MpvLogLevels.FATAL < MpvLogLevels.TRACE)
    }

    @Test
    fun logsBeforeAnySessionBelongToSessionZeroAndEachBeginSessionOpensANewOne() = storeTest { store ->
        store.write(MpvLogLevels.INFO, "cplayer", "runtime init", 1L)
        store.beginSession("Episode 1")
        store.write(MpvLogLevels.INFO, "cplayer", "playing ep1", 1L)
        store.beginSession("Episode 2")
        store.write(MpvLogLevels.INFO, "cplayer", "playing ep2", 1L)

        val snapshot = store.snapshot()
        // snapshot 新的在前。
        assertEquals(listOf(2L, 1L, 0L), snapshot.entries.map { it.sessionId })
        assertEquals(listOf("Episode 1", "Episode 2"), snapshot.sessions.map { it.label })
    }

    @Test
    fun ringBufferEvictsOldestBeyondCapacity() = storeTest(maxEntries = 3) { store ->
        repeat(5) { index -> store.write(MpvLogLevels.INFO, "cplayer", "line$index", 1L) }

        val snapshot = store.snapshot()
        assertEquals(3, snapshot.totalCount)
        assertEquals(listOf("line4", "line3", "line2"), snapshot.entries.map { it.line })
    }

    @Test
    fun sessionRecordIsDroppedOnceAllOfItsEntriesHaveBeenEvicted() = storeTest(maxEntries = 2) { store ->
        store.beginSession("old")
        store.write(MpvLogLevels.INFO, "cplayer", "old-1", 1L)
        store.beginSession("new")
        store.write(MpvLogLevels.INFO, "cplayer", "new-1", 1L)
        store.write(MpvLogLevels.INFO, "cplayer", "new-2", 1L)

        // 会话 "old" 的唯一条目已被淘汰：留着它的会话记录会在查看器里显示一个永远空着的节点。
        val snapshot = store.snapshot()
        assertEquals(listOf("new"), snapshot.sessions.map { it.label })
        assertTrue(snapshot.entries.none { it.line == "old-1" })
    }

    @Test
    fun pruningKeepsTheSessionThatStillOwnsTheNewestEntry() = storeTest(maxEntries = 1) { store ->
        store.beginSession("first")
        store.write(MpvLogLevels.INFO, "cplayer", "a", 1L)
        store.beginSession("second")
        // 缓冲只放 1 条：这一条把 "a" 挤掉，于是 "first" 再无条目、应被剪掉；而 "second" 拥有仅存的
        // 那一条，必须留下——否则节点标题（媒体名）就丢了，查看器只能显示裸的会话号。
        store.write(MpvLogLevels.INFO, "cplayer", "b", 1L)

        val snapshot = store.snapshot()
        assertEquals(listOf("second"), snapshot.sessions.map { it.label })
        assertEquals("second", snapshot.sessions.single().label)
        assertEquals(1, snapshot.totalCount)
    }

    @Test
    fun sequenceIsMonotonicSoSameMillisecondLinesKeepTheirRealOrder() = storeTest { store ->
        repeat(4) { index -> store.write(MpvLogLevels.INFO, "cplayer", "line$index", 1L) }

        // entries 是新在前，故 sequence 应递减且严格单调。mpv 一帧可发多条，时间戳会撞。
        val sequences = store.snapshot().entries.map { it.sequence }
        assertEquals(sequences.sortedDescending(), sequences)
        assertEquals(4, sequences.distinct().size)
    }

    @Test
    fun clearEmptiesEntriesAndSessionsButDoesNotReuseSessionNumbers() = storeTest { store ->
        store.beginSession("before clear")
        store.write(MpvLogLevels.INFO, "cplayer", "a", 1L)
        val firstSessionId = store.snapshot().entries.single().sessionId

        store.clear()
        assertEquals(0, store.snapshot().totalCount)
        assertTrue(store.snapshot().sessions.isEmpty())

        store.beginSession("after clear")
        store.write(MpvLogLevels.INFO, "cplayer", "b", 1L)

        // 会话号全局单调：清空后复用会让新一批日志与被清掉的那批撞号（ADR-0048 决策 24 的同类取舍）。
        assertTrue(store.snapshot().entries.single().sessionId > firstSessionId)
    }

    @Test
    fun changesEmitsOnceOnSubscriptionSoConsumersNeedNoSeparateCatchUpRead() = storeTest { store ->
        // 「订阅即得一次」是契约的一部分：消费方若要自己先读一次再订阅，两步之间的写入信号会丢
        // （空闲应用上可能就是永远不显现）。日志查看器的实时追加正是靠这一条只写一处 collect。
        assertNotNull(withTimeoutOrNull(1_000) { store.changes.first() })
    }

    @Test
    fun writeReturnsWithoutWaitingForTheConsumerSoTheMpvCallbackThreadIsNeverBlocked() = runTest {
        // 消费协程挂在一个**从不推进**的调度器上，故它一条都处理不了。write 仍必须立即返回。
        // 这条把「不得阻塞 mpv 事件循环线程」钉成断言——阻塞会让 libmpv 客户端事件队列溢出、
        // 静默丢弃 property-change 事件，直接表现为播放状态/进度失准。
        val stalled = CoroutineScope(StandardTestDispatcher(testScheduler))
        val store = MpvLogStore(scope = stalled, maxEntries = 2)
        try {
            repeat(1000) { index -> store.write(MpvLogLevels.VERBOSE, "cplayer", "line$index", 1L) }
            store.beginSession("never consumed")
            // 走到这里即证明 1000 次写入全部没有挂起，尽管消费方一步都没跑。
            assertEquals(0, store.snapshot().totalCount)
        } finally {
            stalled.cancel()
        }
    }

    @Test
    fun burstIsDrainedWithoutLosingTheNewestEntries() = storeTest(maxEntries = 2) { store ->
        // 无界队列 + 事后淘汰：爆发段不在入队处静默丢弃，最终保留的是**最新**的两条。
        repeat(1000) { index -> store.write(MpvLogLevels.VERBOSE, "cplayer", "line$index", 1L) }

        assertEquals(listOf("line999", "line998"), store.snapshot().entries.map { it.line })
    }

    @Test
    fun flushSnapshotToDiskWritesRedactedMpvLogFile() = storeTest { store ->
        val tempDir = Files.createTempDirectory("yanamix-mpv-snapshot-test").toFile()
        try {
            store.beginSession("Episode 1")
            store.write(
                MpvLogLevels.INFO,
                "ffmpeg",
                "Opening https://user:pw123@media.local/stream?api_key=MPV_SECRET_KEY&x-mediabrowser-token=MB_TOK_1 from C:\\Users\\Alice\\cache",
                1L,
            )
            store.write(
                MpvLogLevels.INFO,
                "ffmpeg",
                "Opening rtsp://host/stream?auth=sampleA&ticket=sampleB at /home/bob/video.mkv",
                1L,
            )

            val file = store.flushSnapshotToDisk(tempDir)
            assertNotNull(file)
            assertTrue(file.isFile)
            assertTrue(file.name.startsWith("mpv-log-") && file.name.endsWith(".txt"))

            val content = file.readText(StandardCharsets.UTF_8)
            assertTrue(content.contains("Episode 1"))
            assertTrue(content.contains("ffmpeg"))
            assertFalse(content.contains("MPV_SECRET_KEY"))
            assertFalse(content.contains("MB_TOK_1"))
            assertFalse(content.contains("user:pw123"))
            assertFalse(content.contains("Alice"))
            assertFalse(content.contains("bob"))
            assertFalse(content.contains("sampleA"))
            assertFalse(content.contains("sampleB"))
            assertTrue(content.contains("C:\\Users\\${LogRedactor.REDACTED}\\cache"))
            assertTrue(content.contains("/home/${LogRedactor.REDACTED}/video.mkv"))
            assertTrue(
                content.contains("rtsp://host/stream?auth=${LogRedactor.REDACTED}&ticket=${LogRedactor.REDACTED}"),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun concurrentFlushesWithSameTimestampProduceDistinctIntactSnapshotFiles() = runTest {
        val tempDir = Files.createTempDirectory("yanamix-mpv-concurrent-snapshot-test").toFile()
        val fixedTimestamp = 1_700_000_000_000L
        val concurrency = 8
        val storeScopes = List(concurrency) { CoroutineScope(UnconfinedTestDispatcher(testScheduler)) }
        try {
            val stores = storeScopes.mapIndexed { index, scope ->
                MpvLogStore(scope = scope).also { store ->
                    store.beginSession("Session-$index")
                    store.write(
                        MpvLogLevels.INFO,
                        "ffmpeg",
                        "marker-$index opening rtsp://host/stream?auth=sampleA$index&ticket=sampleB$index",
                        index.toLong(),
                    )
                }
            }

            val readyLatch = CountDownLatch(concurrency)
            val startLatch = CountDownLatch(1)
            val writtenFiles = withContext(Dispatchers.IO) {
                val tasks = stores.map { store ->
                    async(Dispatchers.IO) {
                        readyLatch.countDown()
                        startLatch.await()
                        store.flushSnapshotToDisk(
                            directory = tempDir,
                            timestampMillis = fixedTimestamp,
                        )
                    }
                }
                readyLatch.await()
                startLatch.countDown()
                tasks.awaitAll()
            }

            val nonNullFiles = writtenFiles.map { file ->
                assertNotNull(file)
                assertTrue(file.isFile)
                file
            }
            assertEquals(concurrency, nonNullFiles.map { it.name }.toSet().size)

            val allContents = nonNullFiles.map { it.readText(StandardCharsets.UTF_8) }
            repeat(concurrency) { index ->
                assertTrue(
                    allContents.any { it.contains("marker-$index") },
                    "Expected snapshot content for marker-$index to survive concurrent flush",
                )
                assertTrue(allContents.none { it.contains("sampleA$index") })
                assertTrue(allContents.none { it.contains("sampleB$index") })
            }

            val leftoverTmpFiles = tempDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftoverTmpFiles.isEmpty(), "Expected no leftover .tmp files, found: $leftoverTmpFiles")
        } finally {
            storeScopes.forEach { it.cancel() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun renameFailureFallbackOverwritesReservedFileInPlaceWithoutDeletingPlaceholder() = storeTest { store ->
        val tempDir = Files.createTempDirectory("yanamix-mpv-rename-fallback-test").toFile()
        val fixedTimestamp = 1_700_000_001_000L
        var pinnedStream: FileInputStream? = null
        var reservedKey: Any? = null
        var renameAttempted = false
        try {
            store.beginSession("FallbackSession")
            store.write(
                MpvLogLevels.INFO,
                "ffmpeg",
                "Opening rtsp://host/stream?auth=sampleA&ticket=sampleB",
                1L,
            )
            val snapshot = store.snapshot()

            val resultFile = writeRedactedSnapshotFile(
                snapshot = snapshot,
                directory = tempDir,
                timestampMillis = fixedTimestamp,
                renameFile = { _, target ->
                    renameAttempted = true
                    assertTrue(target.isFile, "Expected reserved placeholder to exist before rename")
                    reservedKey = Files.readAttributes(target.toPath(), BasicFileAttributes::class.java).fileKey()
                    pinnedStream = FileInputStream(target)
                    false
                },
            )

            assertTrue(renameAttempted)
            assertTrue(resultFile.isFile)
            val expectedContent = resultFile.readText(StandardCharsets.UTF_8)
            assertTrue(expectedContent.contains("FallbackSession"))
            assertFalse(expectedContent.contains("sampleA"))
            assertFalse(expectedContent.contains("sampleB"))
            assertTrue(
                expectedContent.contains("rtsp://host/stream?auth=${LogRedactor.REDACTED}&ticket=${LogRedactor.REDACTED}"),
            )

            // If fallback deleted and recreated the target (as File.copyTo(overwrite = true) does),
            // the stream opened on the original placeholder would read empty (EOF) and the fileKey would differ.
            val streamContent = checkNotNull(pinnedStream).readBytes().toString(StandardCharsets.UTF_8)
            assertEquals(expectedContent, streamContent)
            val finalKey = Files.readAttributes(resultFile.toPath(), BasicFileAttributes::class.java).fileKey()
            if (reservedKey != null) {
                assertEquals(reservedKey, finalKey)
            }

            val leftoverTmpFiles = tempDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftoverTmpFiles.isEmpty(), "Expected no leftover .tmp files, found: $leftoverTmpFiles")
        } finally {
            pinnedStream?.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun renameFailureFallbackCleansUpReservedAndTempFilesOnWriteError() = storeTest { store ->
        val tempDir = Files.createTempDirectory("yanamix-mpv-rename-fallback-cleanup-test").toFile()
        val fixedTimestamp = 1_700_000_002_000L
        try {
            store.beginSession("CleanupSession")
            store.write(MpvLogLevels.INFO, "ffmpeg", "line-before-error", 1L)
            val snapshot = store.snapshot()

            assertFailsWith<IOException> {
                writeRedactedSnapshotFile(
                    snapshot = snapshot,
                    directory = tempDir,
                    timestampMillis = fixedTimestamp,
                    renameFile = { source, _ ->
                        // Force tempFile.inputStream() in the fallback branch to fail with FileNotFoundException.
                        assertTrue(source.delete())
                        false
                    },
                )
            }

            val remainingFiles = tempDir.listFiles().orEmpty().toList()
            assertTrue(
                remainingFiles.isEmpty(),
                "Expected failed fallback write to clean up temp and reserved files, found: $remainingFiles",
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun concurrentFlushesThroughRenameFailureFallbackWithSameTimestampProduceDistinctIntactFiles() = runTest {
        val tempDir = Files.createTempDirectory("yanamix-mpv-concurrent-fallback-test").toFile()
        val fixedTimestamp = 1_700_000_003_000L
        val concurrency = 8
        val storeScopes = List(concurrency) { CoroutineScope(UnconfinedTestDispatcher(testScheduler)) }
        try {
            val snapshots = storeScopes.mapIndexed { index, scope ->
                MpvLogStore(scope = scope).let { store ->
                    store.beginSession("FallbackConcurrent-$index")
                    store.write(
                        MpvLogLevels.INFO,
                        "ffmpeg",
                        "fallback-marker-$index rtsp://host/stream?auth=sampleA$index&ticket=sampleB$index",
                        index.toLong(),
                    )
                    store.snapshot()
                }
            }

            val readyLatch = CountDownLatch(concurrency)
            val startLatch = CountDownLatch(1)
            val writtenFiles = withContext(Dispatchers.IO) {
                val tasks = snapshots.map { snapshot ->
                    async(Dispatchers.IO) {
                        readyLatch.countDown()
                        startLatch.await()
                        writeRedactedSnapshotFile(
                            snapshot = snapshot,
                            directory = tempDir,
                            timestampMillis = fixedTimestamp,
                            renameFile = { _, _ -> false },
                        )
                    }
                }
                readyLatch.await()
                startLatch.countDown()
                tasks.awaitAll()
            }

            assertEquals(concurrency, writtenFiles.map { it.name }.toSet().size)
            val allContents = writtenFiles.map { file ->
                assertTrue(file.isFile)
                file.readText(StandardCharsets.UTF_8)
            }
            repeat(concurrency) { index ->
                assertTrue(
                    allContents.any { it.contains("fallback-marker-$index") },
                    "Expected fallback-marker-$index to survive concurrent rename-fallback flush",
                )
                assertTrue(allContents.none { it.contains("sampleA$index") })
                assertTrue(allContents.none { it.contains("sampleB$index") })
            }

            val leftoverTmpFiles = tempDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftoverTmpFiles.isEmpty(), "Expected no leftover .tmp files, found: $leftoverTmpFiles")
        } finally {
            storeScopes.forEach { it.cancel() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun redactorRunsAsynchronouslyInConsumerAndNotOnWriteThread() = runTest {
        val stalled = CoroutineScope(StandardTestDispatcher(testScheduler))
        var redactorCalls = 0
        val store = MpvLogStore(
            scope = stalled,
            maxEntries = 10,
            redactor = { input ->
                redactorCalls += 1
                input.replace("secret-token", "[REDACTED]")
            },
        )
        try {
            store.beginSession("https://example.test/video?api_key=secret-token")
            store.write(MpvLogLevels.INFO, "ffmpeg", "Opening https://example.test/stream?api_key=secret-token", 1L)
            // Consumer has not advanced yet, so write/beginSession must NOT have invoked redactor synchronously.
            assertEquals(0, redactorCalls)

            testScheduler.advanceUntilIdle()
            assertEquals(2, redactorCalls)
            val snapshot = store.snapshot()
            assertEquals("https://example.test/video?api_key=[REDACTED]", snapshot.sessions.single().label)
            assertEquals("Opening https://example.test/stream?api_key=[REDACTED]", snapshot.entries.single().line)
        } finally {
            stalled.cancel()
        }
    }

    @Test
    fun snapshotFlushesPruneOldMpvLogsByCountAndBytesWithoutTouchingAppLogs() = runTest {
        val tempDir = Files.createTempDirectory("yanamix-mpv-retention-test").toFile()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val failures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        try {
            val existingAppLog = File(tempDir, "app-log-20260101-000001.txt").apply {
                writeText("app-log-must-stay\n", StandardCharsets.UTF_8)
                setLastModified(500L)
            }
            val oldMpvFiles = (1..4).map { idx ->
                File(tempDir, "mpv-log-20260101-00000$idx.txt").apply {
                    writeText("m".repeat(120), StandardCharsets.UTF_8)
                    setLastModified(idx * 10_000L)
                }
            }

            val store = MpvLogStore(
                scope = scope,
                initialLogsDirectory = tempDir,
                maxRetentionFiles = 3,
                maxRetentionBytes = 300L,
                ioDispatcher = dispatcher,
                onFailure = { message, error -> failures += message to error },
            )
            store.beginSession("Latest")
            store.write(MpvLogLevels.INFO, "cplayer", "latest-line", 1L)

            val newest = store.flushSnapshotToDisk(
                directory = tempDir,
                timestampMillis = 1_700_000_000_000L,
            )
            assertNotNull(newest)
            assertTrue(newest.exists(), "Newly flushed mpv snapshot must be protected")
            assertFalse(oldMpvFiles[0].exists(), "Oldest mpv snapshot #1 should be pruned")
            assertFalse(oldMpvFiles[1].exists(), "Oldest mpv snapshot #2 should be pruned")
            assertFalse(oldMpvFiles[2].exists(), "Oldest mpv snapshot #3 should be pruned to meet byte cap")

            val remainingMpv = tempDir.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith("mpv-log-") && it.name.endsWith(".txt") }
            assertTrue(remainingMpv.size <= 3, "Expected <= 3 mpv logs, got ${remainingMpv.map { it.name }}")
            assertTrue(
                remainingMpv.sumOf { it.length() } <= 300L,
                "Expected <= 300 bytes of mpv logs, got ${remainingMpv.sumOf { it.length() }}",
            )
            assertTrue(existingAppLog.exists(), "MpvLogStore retention must not delete app-log-*.txt")
            assertTrue(failures.isEmpty(), "Expected no failures, got $failures")
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sessionAutoFlushFailureInvokesFailureCallbackInsteadOfSwallowing() = runTest {
        val tempRoot = Files.createTempDirectory("yanamix-mpv-failure-test").toFile()
        val blockedDir = File(tempRoot, "not-a-directory").apply {
            writeText("blocking file", StandardCharsets.UTF_8)
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val failures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        try {
            val store = MpvLogStore(
                scope = scope,
                initialLogsDirectory = blockedDir,
                ioDispatcher = dispatcher,
                onFailure = { message, error -> failures += message to error },
            )
            store.beginSession("First")
            store.write(MpvLogLevels.INFO, "cplayer", "entry-1", 1L)
            testScheduler.advanceUntilIdle()

            store.beginSession("Second")
            testScheduler.advanceUntilIdle()

            assertEquals(1, failures.size, "Expected auto-flush failure to be reported once, got $failures")
            assertTrue(failures.single().first.contains("Failed to flush mpv log snapshot"))
            assertTrue(failures.single().second is IllegalStateException)
        } finally {
            scope.cancel()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun cancellationExceptionPropagatesFromSnapshotFlushWithoutReportingFailure() = storeTest { store ->
        val tempDir = Files.createTempDirectory("yanamix-mpv-cancel-test").toFile()
        val failures = CopyOnWriteArrayList<Pair<String, Throwable>>()
        val cancelScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val monitoredStore = MpvLogStore(
                scope = cancelScope,
                initialLogsDirectory = tempDir,
                onFailure = { message, error -> failures += message to error },
            )
            monitoredStore.beginSession("CancelSession")
            monitoredStore.write(MpvLogLevels.INFO, "cplayer", "line", 1L)
            val snapshot = monitoredStore.snapshot()

            assertFailsWith<CancellationException> {
                monitoredStore.flushSnapshotOrReport(
                    snapshot = snapshot,
                    directory = tempDir,
                    timestampMillis = 1_700_000_000_000L,
                    writer = { _, _, _ -> throw CancellationException("cancelled flush") },
                )
            }
            assertTrue(failures.isEmpty(), "CancellationException must not be reported as a failure: $failures")
        } finally {
            cancelScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    /**
     * 用 [UnconfinedTestDispatcher] 承载 store 的消费协程：`write` 是非挂起的 `trySend`，入队后
     * 消费方在 Unconfined 下就地续跑并排空，故断言前不需要任何 `advanceUntilIdle`。
     *
     * 不用 `backgroundScope`（默认 [StandardTestDispatcher]）：那样必须显式推进虚拟时间，而消费协程是
     * 「for 循环 + 挂起接收」的常驻结构，`advanceUntilIdle` 实测驱动不到它，全部功能断言都会读到空缓冲。
     */
    private fun storeTest(
        maxEntries: Int = 5000,
        body: suspend TestScope.(MpvLogStore) -> Unit,
    ) = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = MpvLogStore(scope = scope, maxEntries = maxEntries)
        try {
            body(store)
        } finally {
            scope.cancel()
        }
    }
}
