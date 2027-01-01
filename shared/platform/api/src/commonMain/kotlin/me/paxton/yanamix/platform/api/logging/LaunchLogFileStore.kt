package me.paxton.yanamix.platform.api.logging

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.system.formatLogFileTimestamp

/**
 * 按应用启动分文件的有界日志文件存储：把 [LogEntry] 以一行一条追加写入磁盘。
 *
 * ## 每次启动独立成文件与单文件滚动
 *
 * 每次启动生成独立文件 `app-log-<yyyyMMdd-HHmmss>.txt`（本地时区）。
 * 同一秒内发生多次启动时，追加 `-1`/`-2` 后缀，不覆盖已有文件。
 * 活跃文件达到 [maxFileBytes]（默认 2 MiB）时，滚动到同启动编号段
 * `app-log-<timestamp>-part<n>.txt`，并触发保留期清理。
 *
 * ## 启动与滚动留存清理
 *
 * 启动时与新建/滚动文件或目录总字节超出预算时，在 [ioDispatcher]（默认 [Dispatchers.IO]）上
 * 仅枚举 `directory` 内匹配 `app-log-*.txt` 的常规文件，按从旧到新顺序删除最旧文件，直至
 * 文件数不超过 [maxRetentionFiles]（默认 10）且总字节数不超过 [maxRetentionBytes]（默认 20 MiB）。
 * 不触碰不匹配的文件（如旧格式 `app-log.txt`）或子目录，也不删除当前正在写入的文件。
 *
 * ## 有界队列与非阻塞写入
 *
 * [enqueue] 只做一次非阻塞 [Channel.trySend]（有界通道，默认容量 [DEFAULT_QUEUE_CAPACITY] = 2048）
 * 后立即返回；队列满时丢弃条目并原子累计 [droppedCount]，按 [dropReportIntervalMs] 节流经
 * [onFailure] 上报摘要，绝不阻塞调用方，也绝不经过 [AppLogger] 以免递归。
 */
internal class LaunchLogFileStore(
    private val directory: File,
    private val scope: CoroutineScope,
    launchTimestamp: Long = System.currentTimeMillis(),
    private val queueCapacity: Int = DEFAULT_QUEUE_CAPACITY,
    private val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    private val maxRetentionFiles: Int = DEFAULT_MAX_RETENTION_FILES,
    private val maxRetentionBytes: Long = DEFAULT_MAX_RETENTION_BYTES,
    private val dropReportIntervalMs: Long = DEFAULT_DROP_REPORT_INTERVAL_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onFailure: (String, Throwable) -> Unit = ::reportLogStorageFailureToStderr,
) {
    init {
        require(queueCapacity > 0) { "queueCapacity must be positive, got $queueCapacity" }
        require(maxFileBytes > 0L) { "maxFileBytes must be positive, got $maxFileBytes" }
        require(maxRetentionFiles > 0) { "maxRetentionFiles must be positive, got $maxRetentionFiles" }
        require(maxRetentionBytes > 0L) { "maxRetentionBytes must be positive, got $maxRetentionBytes" }
        require(dropReportIntervalMs >= 0L) { "dropReportIntervalMs must be non-negative, got $dropReportIntervalMs" }
    }

    private val initialFile: File = resolveLaunchFile(directory, launchTimestamp)
    private val sessionBaseName: String = initialFile.name.removeSuffix(LOG_FILE_SUFFIX)

    @Volatile
    var currentFile: File = initialFile
        private set

    private val sessionFiles = CopyOnWriteArrayList<File>(listOf(initialFile))

    /**
     * 有界通道 + 非挂起 [Channel.trySend]：队列满时立即拒绝并计入丢弃统计，
     * 既不阻塞写入方也不无限增长内存。
     */
    private val queue = Channel<LogEntry>(capacity = queueCapacity)

    /** 已入队 / 已处理（成功落盘 + 失败批次）条数；[flush] 依赖 [processed] 避免写盘失败时挂死。 */
    private val enqueued = MutableStateFlow(0L)
    private val processed = MutableStateFlow(0L)
    private val startupPruneCompleted = MutableStateFlow(false)

    private val persisted = AtomicLong(0L)
    private val failedWrites = AtomicLong(0L)
    private val droppedEntries = AtomicLong(0L)
    private val unreportedDrops = AtomicLong(0L)
    private val lastDropReportMs = AtomicLong(Long.MIN_VALUE)

    internal val persistedCount: Long
        get() = persisted.get()

    internal val failedWriteCount: Long
        get() = failedWrites.get()

    internal val droppedCount: Long
        get() = droppedEntries.get()

    private var directoryReady = false
    private var currentFileCreated = false
    private var currentFileBytes = 0L
    private var currentPartNumber = 1
    private var estimatedDirectoryBytes = 0L

    private val worker = scope.launch(ioDispatcher) { drainForever() }

    suspend fun close() {
        queue.close()
        worker.join()
        maybeReportDrops(force = true)
    }

    /** 入队一条日志。不挂起、不做 IO。 */
    fun enqueue(entry: LogEntry) {
        val result = queue.trySend(entry)
        when {
            result.isSuccess -> {
                enqueued.update { it + 1 }
            }
            result.isClosed -> {
                onFailure("日志落盘队列已关闭，该条日志未能写入磁盘", IllegalStateException("log queue closed"))
            }
            else -> {
                droppedEntries.incrementAndGet()
                unreportedDrops.incrementAndGet()
                maybeReportDrops(force = false)
            }
        }
    }

    /**
     * 等待启动清理及当前积压全部处理完成。供测试与关停使用；正常写入路径不调用它。
     */
    suspend fun flush() {
        startupPruneCompleted.first { it }
        val target = enqueued.value
        processed.first { it >= target }
    }

    /**
     * 读取**本进程**已落盘的日志（跨当前启动的所有滚动段），按时间正序（最旧在前），
     * 最多 [maxCount] 条（超出时保留最新的）。
     *
     * 生产读路径不调用它（查看器只读内存）；本方法保留给测试验证「确实落盘」。
     */
    suspend fun readThisSession(maxCount: Int): List<LogEntry> = read(sessionFiles.toList(), maxCount)

    private suspend fun read(files: List<File>, maxCount: Int): List<LogEntry> = withContext(ioDispatcher) {
        val entries = ArrayDeque<LogEntry>()
        var unparsableLines = 0
        for (file in files) {
            if (!file.isFile) continue
            try {
                file.forEachLine { line ->
                    if (line.isEmpty()) return@forEachLine
                    val entry = LogEntryLineCodec.decode(line)
                    if (entry == null) {
                        unparsableLines += 1
                        return@forEachLine
                    }
                    entries.addLast(entry)
                    while (entries.size > maxCount) {
                        entries.removeFirst()
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onFailure("读取日志文件失败：${file.absolutePath}", error)
            }
        }
        if (unparsableLines > 0) {
            onFailure(
                "跳过 $unparsableLines 行无法解析的日志（进程被杀导致的尾行截断属正常，数量大则需排查）",
                IllegalStateException("unparsable log lines: $unparsableLines"),
            )
        }
        entries.toList()
    }

    private suspend fun drainForever() {
        pruneRetentionOnStartup()
        for (first in queue) {
            val batch = ArrayList<LogEntry>()
            batch += first
            while (true) {
                val next = queue.tryReceive().getOrNull() ?: break
                batch += next
            }
            val succeeded = writeBatch(batch)
            if (succeeded) {
                persisted.addAndGet(batch.size.toLong())
            } else {
                failedWrites.addAndGet(batch.size.toLong())
            }
            processed.update { it + batch.size }
        }
    }

    private fun pruneRetentionOnStartup() {
        try {
            if (directory.isDirectory) {
                pruneRetention()
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("启动清理历史日志文件失败：${directory.absolutePath}", error)
        } finally {
            startupPruneCompleted.value = true
        }
    }

    private fun writeBatch(batch: List<LogEntry>): Boolean {
        try {
            ensureDirectory()
            var needsPrune = false
            val chunk = StringBuilder()
            var chunkBytes = 0L

            fun flushChunk() {
                if (chunk.isEmpty()) return
                val wasCreated = currentFileCreated
                currentFile.appendText(chunk.toString(), Charsets.UTF_8)
                currentFileCreated = true
                currentFileBytes += chunkBytes
                estimatedDirectoryBytes += chunkBytes
                if (!wasCreated) {
                    needsPrune = true
                }
                chunk.setLength(0)
                chunkBytes = 0L
            }

            for (entry in batch) {
                val line = LogEntryLineCodec.encode(entry) + "\n"
                val lineBytes = line.toByteArray(Charsets.UTF_8).size.toLong()
                if ((currentFileBytes + chunkBytes) > 0L && (currentFileBytes + chunkBytes + lineBytes) > maxFileBytes) {
                    flushChunk()
                    rotateToNextSegment()
                    needsPrune = true
                }
                chunk.append(line)
                chunkBytes += lineBytes
            }
            flushChunk()

            if (needsPrune || estimatedDirectoryBytes > maxRetentionBytes) {
                pruneRetention()
            }
            return true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("写入日志文件失败：${currentFile.absolutePath}（本批 ${batch.size} 条）", error)
            return false
        }
    }

    private fun rotateToNextSegment() {
        var nextPart = currentPartNumber + 1
        var candidate = File(directory, "$sessionBaseName-part$nextPart$LOG_FILE_SUFFIX")
        while (candidate.exists()) {
            nextPart += 1
            candidate = File(directory, "$sessionBaseName-part$nextPart$LOG_FILE_SUFFIX")
        }
        currentPartNumber = nextPart
        currentFile = candidate
        currentFileBytes = 0L
        currentFileCreated = false
        sessionFiles += candidate
    }

    private fun pruneRetention() {
        try {
            if (!directory.isDirectory) return
            val managedFiles = directory.listFiles()
                ?.filter(::isManagedLogFile)
                ?.sortedWith(MANAGED_LOG_FILE_COMPARATOR)
                ?: return

            var remainingFiles = managedFiles.size
            var remainingBytes = managedFiles.sumOf { it.length() }
            val activeFile = currentFile

            for (candidate in managedFiles) {
                if (remainingFiles <= maxRetentionFiles && remainingBytes <= maxRetentionBytes) {
                    break
                }
                if (candidate == activeFile) {
                    continue
                }
                val candidateBytes = candidate.length()
                if (candidate.delete() || !candidate.exists()) {
                    remainingFiles -= 1
                    remainingBytes = (remainingBytes - candidateBytes).coerceAtLeast(0L)
                } else {
                    onFailure(
                        "删除过期日志文件失败：${candidate.absolutePath}",
                        IllegalStateException("failed to delete expired log file"),
                    )
                }
            }
            estimatedDirectoryBytes = remainingBytes
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("清理历史日志文件失败：${directory.absolutePath}", error)
        }
    }

    private fun maybeReportDrops(force: Boolean) {
        val pending = unreportedDrops.get()
        if (pending <= 0L) return
        val now = clock()
        val last = lastDropReportMs.get()
        val intervalElapsed = last == Long.MIN_VALUE || (now - last) >= dropReportIntervalMs
        if (!force && !intervalElapsed) return
        if (!force && !lastDropReportMs.compareAndSet(last, now)) return
        if (force) {
            lastDropReportMs.set(now)
        }
        val reported = unreportedDrops.getAndSet(0L)
        if (reported > 0L) {
            val total = droppedEntries.get()
            onFailure(
                "日志落盘队列已满，已丢弃 $reported 条日志（累计丢弃 $total 条）",
                IllegalStateException("log queue overflow: dropped=$reported, totalDropped=$total"),
            )
        }
    }

    private fun ensureDirectory() {
        if (directoryReady && directory.isDirectory) return
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IllegalStateException("无法创建日志目录：${directory.absolutePath}")
        }
        directoryReady = true
    }

    companion object {
        /**
         * 单条日志编码后的**实测**平均字节数。
         *
         * 依据（AGENTS.md「新增长度/超时/上限时的强制要求」）：取仓内三类真实日志形状编码后实测，
         * 算术平均 171 字节，取 256 留约 1.5 倍余量。本常量保留作为单条尺寸基线与测试闸门参考。
         */
        const val MEASURED_ENTRY_BYTES = 256L

        const val DEFAULT_QUEUE_CAPACITY = 2048
        const val DEFAULT_MAX_FILE_BYTES = 2L * 1024L * 1024L
        const val DEFAULT_MAX_RETENTION_FILES = 10
        const val DEFAULT_MAX_RETENTION_BYTES = 20L * 1024L * 1024L
        const val DEFAULT_DROP_REPORT_INTERVAL_MS = 5_000L

        private const val LOG_FILE_PREFIX = "app-log-"
        private const val LOG_FILE_SUFFIX = ".txt"
        private val PART_SUFFIX_REGEX = Regex("^(.*)-part(\\d+)$")

        private val MANAGED_LOG_FILE_COMPARATOR = compareBy<File>(
            { it.lastModified() },
            { parseManagedLogFileSortKey(it.name).baseName },
            { parseManagedLogFileSortKey(it.name).partNumber },
            { it.name },
        )

        private data class ManagedLogFileSortKey(
            val baseName: String,
            val partNumber: Int,
        )

        private fun parseManagedLogFileSortKey(fileName: String): ManagedLogFileSortKey {
            val stem = fileName.removeSuffix(LOG_FILE_SUFFIX)
            val match = PART_SUFFIX_REGEX.matchEntire(stem)
            return if (match != null) {
                ManagedLogFileSortKey(
                    baseName = match.groupValues[1],
                    partNumber = match.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE,
                )
            } else {
                ManagedLogFileSortKey(baseName = stem, partNumber = 1)
            }
        }

        private fun isManagedLogFile(file: File): Boolean =
            file.isFile && file.name.startsWith(LOG_FILE_PREFIX) && file.name.endsWith(LOG_FILE_SUFFIX)

        private fun resolveLaunchFile(directory: File, launchTimestamp: Long): File {
            val timestampStr = formatLogFileTimestamp(launchTimestamp)
            val baseName = "$LOG_FILE_PREFIX$timestampStr"
            val primary = File(directory, "$baseName$LOG_FILE_SUFFIX")
            if (!primary.exists()) return primary
            var suffix = 1
            while (true) {
                val candidate = File(directory, "$baseName-$suffix$LOG_FILE_SUFFIX")
                if (!candidate.exists()) return candidate
                suffix++
            }
        }
    }
}

/**
 * 落盘失败的默认报告通道：平台 stderr。
 *
 * **刻意不经过 [AppLogger]**：避免递归。
 */
internal fun reportLogStorageFailureToStderr(message: String, error: Throwable) {
    System.err.println("[LogStorage] $message: ${error::class.simpleName}: ${error.message}")
}
