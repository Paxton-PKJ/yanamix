package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.system.formatLogFileTimestamp
import java.io.File

/**
 * 按应用启动分文件的日志文件存储：把 [LogEntry] 以一行一条追加写入磁盘。
 *
 * ## 每次启动独立成文件（ADR-0071 决策 8）
 *
 * 每次启动生成独立文件 `app-log-<yyyyMMdd-HHmmss>.txt`（本地时区）。
 * 同一秒内发生多次启动时，追加 `-1`/`-2` 后缀，不覆盖已有文件。
 *
 * ## 一次运行内不滚动、不限大小、不自动清理
 *
 * 实测一次典型会话约 480 KB（MB/天量级），磁盘客观限制远大于此。
 * 不进行段内滚动，不限文件大小，不自动清理历史文件，完整保留本次启动的全部日志档案。
 *
 * ## 写入路径不阻塞调用方
 *
 * [enqueue] 只做一次 [Channel.trySend]（无界通道，恒成功且不挂起）后立即返回；真正的
 * 文件写入在 [scope] 的单个消费协程里成批进行。这落地 [LogSink.append] 的「不得让调用方等待 IO」契约。
 *
 * ## 落盘失败不经过 AppLogger
 *
 * 失败必须走 [onFailure]（默认打到平台 stderr）。**不得通过 AppLogger 报告**：
 * 那条错误日志会再次走到这里，落盘再次失败，无限递归。同时也不静默吞掉。
 */
internal class LaunchLogFileStore(
    private val directory: File,
    private val scope: CoroutineScope,
    launchTimestamp: Long = System.currentTimeMillis(),
    private val onFailure: (String, Throwable) -> Unit = ::reportLogStorageFailureToStderr,
) {
    internal val currentFile: File = resolveLaunchFile(directory, launchTimestamp)

    /**
     * 无界通道 + [Channel.trySend]：写入侧恒不挂起、恒不丢条目。
     */
    private val queue = Channel<LogEntry>(Channel.UNLIMITED)

    /** 已入队 / 已写盘条数。仅供 [flush] 判断「积压是否已清空」。 */
    private val enqueued = MutableStateFlow(0L)
    private val written = MutableStateFlow(0L)

    private var directoryReady = false

    private val worker = scope.launch(Dispatchers.IO) { drainForever() }

    suspend fun close() {
        queue.close()
        worker.join()
    }

    /** 入队一条日志。不挂起、不做 IO。 */
    fun enqueue(entry: LogEntry) {
        val accepted = queue.trySend(entry).isSuccess
        if (accepted) {
            enqueued.update { it + 1 }
        } else {
            onFailure("日志落盘队列已关闭，该条日志未能写入磁盘", IllegalStateException("log queue closed"))
        }
    }

    /**
     * 等待当前积压全部落盘。供测试与关停使用；正常写入路径不调用它。
     */
    suspend fun flush() {
        val target = enqueued.value
        written.first { it >= target }
    }

    /**
     * 读取**本进程**已落盘的日志，按时间正序（最旧在前），最多 [maxCount] 条（超出时保留最新的）。
     *
     * 生产读路径不调用它（查看器只读内存）；本方法保留给测试验证「确实落盘」。
     */
    suspend fun readThisSession(maxCount: Int): List<LogEntry> = read(listOf(currentFile), maxCount)

    private suspend fun read(files: List<File>, maxCount: Int): List<LogEntry> = withContext(Dispatchers.IO) {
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
        for (first in queue) {
            val batch = ArrayList<LogEntry>()
            batch += first
            while (true) {
                val next = queue.tryReceive().getOrNull() ?: break
                batch += next
            }
            writeBatch(batch)
            written.update { it + batch.size }
        }
    }

    private fun writeBatch(batch: List<LogEntry>) {
        try {
            ensureDirectory()
            val text = buildString {
                for (entry in batch) {
                    append(LogEntryLineCodec.encode(entry))
                    append('\n')
                }
            }
            currentFile.appendText(text)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("写入日志文件失败：${currentFile.absolutePath}（本批 ${batch.size} 条）", error)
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
         * 算术平均 171 字节，取 256 留约 1.5 倍余量。虽然单段滚动上限已退场，但本常量保留作为
         * 单条尺寸基线与测试闸门参考。
         */
        const val MEASURED_ENTRY_BYTES = 256L

        private fun resolveLaunchFile(directory: File, launchTimestamp: Long): File {
            val timestampStr = formatLogFileTimestamp(launchTimestamp)
            val baseName = "app-log-$timestampStr"
            val primary = File(directory, "$baseName.txt")
            if (!primary.exists()) return primary
            var suffix = 1
            while (true) {
                val candidate = File(directory, "$baseName-$suffix.txt")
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
