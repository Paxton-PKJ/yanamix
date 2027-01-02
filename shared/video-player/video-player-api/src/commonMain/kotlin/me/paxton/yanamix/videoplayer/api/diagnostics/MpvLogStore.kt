package me.paxton.yanamix.videoplayer.api.diagnostics

import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.diagnostics.BoundedFileRetention
import me.paxton.yanamix.platform.api.diagnostics.BoundedFileRetentionPolicy
import me.paxton.yanamix.platform.api.diagnostics.LogRedactor
import me.paxton.yanamix.platform.api.logging.reportDiagnosticStorageFailureToStderr
import me.paxton.yanamix.platform.api.system.formatLocalTimeOfDay
import me.paxton.yanamix.platform.api.system.formatLogFileTimestamp

/**
 * mpv 日志的进程内环形缓冲，实现 [MpvLogSink]。
 *
 * 与应用日志的 `InMemoryLogStorage` 是**两条独立的流**（ADR-0048 决策 27f 已裁定 mpv 日志不并入应用日志
 * 时间线），但对外契约刻意做成同构，使日志查看器的实时追加逻辑可以逐字复用：
 * - [changes] 同样是「订阅即得一次」+ `DROP_OLDEST`（消费方按自己的节奏合并重读）。
 * - 读取同样是 suspend + 单一 [Mutex]，写入永不阻塞。
 *
 * ## 为什么写入路径是 Channel 而不是直接加锁
 *
 * [write] 由 **mpv 的日志回调线程**调用，与解码/渲染可能同线程；mpv 在 verbose 及以上级别每帧可发多条。
 * 若在该线程上取协程 [Mutex]（须挂起）或做排序、淘汰、通知，任何一次争用都会直接表现为播放卡顿。
 * 改为 `trySend` 入队后，回调线程的全部工作就是「构造一个小对象 + 一次无锁入队」，代价与它原先那句
 * `System.err.println` 相比反而更低。
 *
 * 用 [Channel.UNLIMITED] 而非有界容量：有界必然要在满时**静默丢日志**，而丢的正是排查最需要的爆发段
 * （AGENTS.md 禁止无依据的静默降级）。真正的保留上限是 [maxEntries] 这个显式、可见、可调的环形缓冲，
 * 而不是一个藏在队列里的隐形阈值。无界在此不构成风险：消费协程只做「入缓冲 + 淘汰」，不做 IO，
 * 排空速度远高于任何日志产生速率。
 *
 * @param maxEntries 环形缓冲保留的条数上限。**这是本类唯一的容量限制**，用于让「日志量无限增长」受控。
 * 默认沿用项目既有 `InMemoryLogStorage` 的类默认值 5000（不另造数量级）；mpv 日志比业务日志密集得多，
 * 故不沿用应用日志实际装配的 2000。超限时按到达顺序淘汰最旧的一条，并连带清掉已无条目的会话记录。
 */
class MpvLogStore(
    private val scope: CoroutineScope,
    private val maxEntries: Int = 5000,
    initialLogsDirectory: File? = null,
    private val redactor: (String) -> String = { it },
    private val maxRetentionFiles: Int = DEFAULT_MAX_RETENTION_FILES,
    private val maxRetentionBytes: Long = DEFAULT_MAX_RETENTION_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onFailure: (String, Throwable) -> Unit = ::reportMpvLogFailureToStderr,
) : MpvLogSink {

    @Volatile
    private var logsDirectory: File? = initialLogsDirectory

    private sealed interface Signal {
        data class Begin(val label: String?, val at: Long) : Signal
        data class Line(
            val rawLevel: Int,
            val prefix: String,
            val line: String,
            val instanceHandle: Long,
            val at: Long,
        ) : Signal
    }

    private val incoming = Channel<Signal>(Channel.UNLIMITED)

    private val mutex = Mutex()
    private val buffer = ArrayDeque<MpvLogEntry>(maxEntries.coerceAtMost(5000))
    private val sessions = ArrayDeque<MpvLogSession>()
    private var sequenceCounter = 0L
    private var sessionCounter = 0L
    private var currentSessionId = 0L

    // 与 InMemoryLogStorage.changes 同一契约：replay = 1 且构造时预置一条，使「订阅即得一次」成立——
    // 消费方只需 collect 一处，不必在「先读一次」与「订阅上」之间留下会丢信号的窗口。
    // DROP_OLDEST 使发射永不挂起；被丢弃的只是重复的「该刷新了」提示，条目本身已在缓冲里。
    private val _changes = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(Unit) }

    /** 缓冲变更信号。订阅即得一条（含「补上订阅之前已有内容」那一次）。 */
    val changes: Flow<Unit> = _changes.asSharedFlow()

    init {
        require(maxRetentionFiles > 0) { "maxRetentionFiles must be positive, got $maxRetentionFiles" }
        require(maxRetentionBytes > 0L) { "maxRetentionBytes must be positive, got $maxRetentionBytes" }
        scope.launch {
            val batch = mutableListOf<Signal>()
            // 每醒来一次就把队列**贪心排空**，整批在一次加锁内落缓冲，并只发一条变更信号。
            // 这使高频日志天然成批处理：一帧内涌入的十几条只产生一次锁争用与一次 UI 唤醒。
            for (first in incoming) {
                batch.clear()
                batch += first
                while (true) {
                    val next = incoming.tryReceive().getOrNull() ?: break
                    batch += next
                }
                val flushPreviousSessionSnapshot = mutex.withLock {
                    var shouldFlush = false
                    for (signal in batch) {
                        if (signal is Signal.Begin && buffer.isNotEmpty() && logsDirectory != null) {
                            shouldFlush = true
                        }
                        applyLocked(signal)
                    }
                    if (shouldFlush) {
                        MpvLogSnapshot(
                            entries = buffer.asReversed().toList(),
                            sessions = sessions.toList(),
                            totalCount = buffer.size,
                        )
                    } else {
                        null
                    }
                }
                _changes.tryEmit(Unit)
                val targetDir = logsDirectory
                if (flushPreviousSessionSnapshot != null && targetDir != null) {
                    scope.launch(ioDispatcher) {
                        flushSnapshotOrReport(
                            snapshot = flushPreviousSessionSnapshot,
                            directory = targetDir,
                            timestampMillis = nowMillis(),
                        )
                    }
                }
            }
        }
    }

    /** Configures the directory used when flushing mpv log snapshots to disk. */
    fun configureSnapshotDirectory(directory: File?) {
        logsDirectory = directory
    }

    /**
     * Flushes a redacted snapshot of the current mpv log buffer to [directory] (`mpv-log-<yyyyMMdd-HHmmss>.txt`)
     * on [Dispatchers.IO]. Returns null if the buffer is empty or no target directory is configured.
     */
    suspend fun flushSnapshotToDisk(
        directory: File? = logsDirectory,
        timestampMillis: Long = nowMillis(),
    ): File? {
        val targetDir = directory ?: return null
        val currentSnapshot = snapshot()
        if (currentSnapshot.entries.isEmpty()) return null
        return withContext(ioDispatcher) {
            val written = writeRedactedSnapshotFile(
                snapshot = currentSnapshot,
                directory = targetDir,
                timestampMillis = timestampMillis,
            )
            pruneSnapshotRetention(directory = targetDir, protectedFile = written)
            written
        }
    }

    internal fun flushSnapshotOrReport(
        snapshot: MpvLogSnapshot,
        directory: File,
        timestampMillis: Long,
        writer: (MpvLogSnapshot, File, Long) -> File = { snap, dir, ts ->
            writeRedactedSnapshotFile(snapshot = snap, directory = dir, timestampMillis = ts)
        },
    ): File? {
        return try {
            val written = writer(snapshot, directory, timestampMillis)
            pruneSnapshotRetention(directory = directory, protectedFile = written)
            written
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("Failed to flush mpv log snapshot in ${directory.absolutePath}", error)
            null
        }
    }

    private fun pruneSnapshotRetention(directory: File, protectedFile: File?) {
        BoundedFileRetention.prune(
            directory = directory,
            policy = BoundedFileRetentionPolicy(
                maxFiles = maxRetentionFiles,
                maxTotalBytes = maxRetentionBytes,
            ),
            matches = ::isManagedMpvLogFile,
            protectedFile = protectedFile,
            onFailure = onFailure,
        )
    }

    override fun beginSession(label: String?) {
        // 会话边界也走同一条队列：与日志共用单一消费者后，「这条日志属于哪次播放」的判定天然有序，
        // 不需要在写入侧做任何同步。
        incoming.trySend(Signal.Begin(label = label, at = nowMillis()))
    }

    override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
        // 时间戳必须在**回调线程**取：消费协程可能落后一整批，在那里取会把同一帧的日志压成同一时刻，
        // 也会与播放器时钟对不上。
        incoming.trySend(
            Signal.Line(
                rawLevel = rawLevel,
                prefix = prefix,
                line = line,
                instanceHandle = instanceHandle,
                at = nowMillis(),
            ),
        )
    }

    /** 读取当前全部内容（条目**新的在前**，与应用日志读取口径一致）。 */
    suspend fun snapshot(): MpvLogSnapshot = mutex.withLock {
        MpvLogSnapshot(
            entries = buffer.asReversed().toList(),
            sessions = sessions.toList(),
            totalCount = buffer.size,
        )
    }

    /**
     * 清空缓冲与会话表。
     *
     * 计数器**不重置**：会话号全局单调，清空后新会话不会与被清掉的会话撞号。这与图片日志批次号的既有
     * 取舍同理（ADR-0048 决策 24——每组各自计数会在清理后撞键，把两批日志合回同一棵树）。
     */
    suspend fun clear() {
        mutex.withLock {
            buffer.clear()
            sessions.clear()
        }
        _changes.tryEmit(Unit)
    }

    private fun applyLocked(signal: Signal) {
        when (signal) {
            is Signal.Begin -> {
                currentSessionId = ++sessionCounter
                sessions.addLast(
                    MpvLogSession(
                        id = currentSessionId,
                        label = signal.label?.let(redactor),
                        startedAt = signal.at,
                    ),
                )
            }
            is Signal.Line -> {
                if (buffer.size >= maxEntries) {
                    buffer.removeFirst()
                }
                buffer.addLast(
                    MpvLogEntry(
                        sequence = ++sequenceCounter,
                        timestamp = signal.at,
                        sessionId = currentSessionId,
                        level = MpvLogLevels.normalize(signal.rawLevel),
                        rawLevel = signal.rawLevel,
                        prefix = signal.prefix,
                        line = redactor(signal.line),
                        instanceHandle = signal.instanceHandle,
                    ),
                )
                pruneSessionsLocked()
            }
        }
    }

    /**
     * 淘汰已无任何条目的会话记录。
     *
     * 必须做：条目按 FIFO 淘汰，最旧的会话会先被掏空，但它的会话记录若留着，查看器就会显示一个永远
     * 空着的「播放会话 #1」。反过来也不能简单地给会话表设条数上限——那与条目淘汰不同步，会出现
     * 「有条目但没有会话记录」的孤儿。以缓冲里**实际最旧条目的会话号**为界最准确。
     *
     * 不需要给「当前会话」加保护分支：会话号单调递增，故 [currentSessionId] 恒为最大值，而
     * `oldestSessionId` 取自缓冲内的条目、必然 `<= currentSessionId`——判据 `id < oldestSessionId`
     * 对当前会话永远不成立。曾写过这样一条守卫，经变异验证确认**不可达**（删掉后全部用例照常通过），
     * 按 AGENTS「禁止无依据的防御性编程」移除。
     * 另注：本函数只在 [Signal.Line] 分支调用，故「刚 beginSession、还没有任何条目」的会话根本不会
     * 经历剪枝。
     */
    private fun pruneSessionsLocked() {
        val oldestSessionId = buffer.firstOrNull()?.sessionId ?: return
        while (sessions.isNotEmpty()) {
            val first = sessions.first()
            if (first.id < oldestSessionId) {
                sessions.removeFirst()
            } else {
                break
            }
        }
    }

    companion object {
        /**
         * Independent retention limits for `mpv-log-*.txt` snapshots, matching the established
         * `LaunchLogFileStore` scale (10 files / 20 MiB) while keeping MPV logs isolated from
         * application logs.
         */
        const val DEFAULT_MAX_RETENTION_FILES = 10
        const val DEFAULT_MAX_RETENTION_BYTES = 20L * 1024L * 1024L

        private const val MPV_LOG_FILE_PREFIX = "mpv-log-"
        private const val MPV_LOG_FILE_SUFFIX = ".txt"

        private fun isManagedMpvLogFile(file: File): Boolean =
            file.isFile &&
                file.name.startsWith(MPV_LOG_FILE_PREFIX) &&
                file.name.endsWith(MPV_LOG_FILE_SUFFIX)
    }
}

private fun reportMpvLogFailureToStderr(message: String, error: Throwable) {
    reportDiagnosticStorageFailureToStderr("MpvLogStore", message, error)
}

/**
 * 采集时刻。
 *
 * `commonMain` 里直接用 `System.currentTimeMillis()` 沿用项目既有做法（`StorageBackedLogger` 同样如此）：
 * 本模块两个 target（android / desktop）都是 JVM，故可编译。若将来引入非 JVM target，这一处改为
 * expect/actual 即可，与既有代码同一处理方式。
 */
internal fun writeRedactedSnapshotFile(
    snapshot: MpvLogSnapshot,
    directory: File,
    timestampMillis: Long,
    renameFile: (File, File) -> Boolean = { source, target -> source.renameTo(target) },
): File {
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        throw IllegalStateException("Cannot create mpv log snapshot directory: ${directory.absolutePath}")
    }
    val content = formatRedactedMpvSnapshot(snapshot)
    val tempFile = File.createTempFile("mpv-log-", ".tmp", directory)
    var targetFile: File? = null
    var committed = false
    try {
        tempFile.writeText(content, StandardCharsets.UTF_8)
        val reserved = reserveUniqueMpvSnapshotFile(directory, timestampMillis)
        targetFile = reserved
        if (!renameFile(tempFile, reserved)) {
            tempFile.inputStream().use { input ->
                reserved.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            tempFile.delete()
        }
        committed = true
        return reserved
    } catch (cancellation: CancellationException) {
        tempFile.delete()
        if (!committed) {
            targetFile?.delete()
        }
        throw cancellation
    } catch (error: Throwable) {
        tempFile.delete()
        if (!committed) {
            targetFile?.delete()
        }
        throw error
    }
}

private fun reserveUniqueMpvSnapshotFile(directory: File, timestampMillis: Long): File {
    val baseName = "mpv-log-${formatLogFileTimestamp(timestampMillis)}"
    val primary = File(directory, "$baseName.txt")
    if (primary.createNewFile()) return primary
    var suffix = 1
    while (true) {
        val candidate = File(directory, "$baseName-$suffix.txt")
        if (candidate.createNewFile()) return candidate
        suffix++
    }
}

private fun formatRedactedMpvSnapshot(snapshot: MpvLogSnapshot): String {
    val sessionsById = snapshot.sessions.associateBy { it.id }
    val chronological = snapshot.entries.asReversed()
    return buildString {
        var lastSessionId: Long? = null
        for (entry in chronological) {
            if (entry.sessionId != lastSessionId) {
                lastSessionId = entry.sessionId
                val label = sessionsById[entry.sessionId]?.label?.let(LogRedactor::redactText)
                append("# session=")
                append(entry.sessionId)
                if (!label.isNullOrBlank()) {
                    append(" label=")
                    append(label)
                }
                append('\n')
            }
            val time = formatLocalTimeOfDay(entry.timestamp) ?: entry.timestamp.toString()
            val safePrefix = LogRedactor.redactText(entry.prefix)
            val safeLine = LogRedactor.redactText(entry.line)
            append(time)
            append(" [")
            append(entry.level.name.uppercase())
            append("] [")
            append(safePrefix)
            append("] ")
            append(safeLine)
            append('\n')
        }
    }
}

private fun nowMillis(): Long = System.currentTimeMillis()
