package me.paxton.yanamix.videoplayer.backend.mediamp

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 测试作用域的 localhost HTTP Range 服务器，用于给「网络片源」提供**受控**的下载节奏。
 *
 * 为什么不用现成的公网/局域网 URL：速率语义只有在下载**仍在进行**时才可观测。本机环回把上百 MB
 * 瞬间读完，mpv 的缓存一旦填满就进入 idle、速率归零，测试无从分辨「正速率」和「空闲 0」。
 * 这里按 [bytesPerSecond] 节流写响应体，让下载持续足够长（[throttleBytesPerSecond] 远高于样片
 * 码率，不饿死播放）。
 *
 * 边界说明：
 * - 服务器只绑定环回地址与随机空闲端口，只服务 [file] 一个文件；每个用例独占一个实例并随用例关闭。
 * - 节流是**夹具属性**，不是产品限制：产品侧没有任何超时、速率上限或重试预算来自这里。
 * - 节流按**每条连接**计算。mpv 可能并发开多条连接，聚合速率因此可能高于单条目标值；测试只依赖
 *   「下载仍在进行」这一事实，不把该值当作被测对象的期望速率。
 * - 节流用 `Thread.sleep` 对齐「已写字节 / 目标速率」的进度，只影响服务端出字节的节奏；
 *   测试自身的等待一律由事件信号驱动，不用 sleep 掩盖竞态。
 *
 * ## 失败分类（[requests] / [errors]）
 *
 * - **客户端提前断开**（seek / 关闭播放器时 mpv 关闭连接）是正常路径：只有**响应体写入**抛出的
 *   IOException 归入此项，记为对应请求的 [ServedHttpRequest.aborted]。
 * - **服务端失败**（本地样片打开/读取失败、响应头或响应体建立失败）不冒充客户端断开，进入
 *   [errors]，并由测试显式断言为空，避免把夹具自身故障记成「播放完成」。
 */
internal class MediampTestHttpMediaServer(
    private val file: Path,
    private val throttleBytesPerSecond: Long,
) : Closeable {
    private val fileSize: Long = Files.size(file)
    private val server: HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)

    /** 自建线程池（随 [close] 关闭）：不借用全局 executor，也不在进程级停线程。 */
    private val executor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mediamp-test-http").apply { isDaemon = true }
    }

    /** 供 mpv 直接 loadfile 的完整 URL（`http://127.0.0.1:<port>/media/<name>`）。 */
    val url: String

    /**
     * 实际收到的请求事实（方法、请求区间、响应状态、实际写出字节数、耗时）。
     *
     * 保留它是因为「回访是否真的重新发请求」「seek 是否真的触发新的网络读取」「截止后是否仍有未服务完
     * 的数据」只能由服务端请求事实回答：客户端侧的 `seekable-ranges` 非空既不证明没有重新下载，也不
     * 证明回访零请求。
     */
    val requests: MutableList<ServedHttpRequest> = CopyOnWriteArrayList()

    /**
     * 服务端侧的失败（非客户端断开）：本地文件打开/读取失败、响应建立失败等。测试用例应断言为空，
     * 否则说明夹具自身出错而不是被测对象的行为。
     */
    val errors: MutableList<Throwable> = CopyOnWriteArrayList()

    init {
        server.createContext("/media/") { exchange -> serve(exchange) }
        server.executor = executor
        server.start()
        url = "http://127.0.0.1:${server.address.port}/media/${file.fileName}"
    }

    override fun close() {
        server.stop(0)
        // 关闭本实例自建的线程池，不留后台线程；不触碰进程内其它 executor / 线程。
        executor.shutdownNow()
    }

    private fun serve(exchange: HttpExchange) {
        var registered: ServedHttpRequest? = null
        var startedAt = 0L
        try {
            startedAt = System.nanoTime()
            val request = parseRange(exchange.requestHeaders.getFirst("Range"))
            if (request == null) {
                exchange.sendResponseHeaders(416, -1)
                return
            }
            val (start, end, partial) = request
            val length = end - start + 1
            // 请求头必须在 sendResponseHeaders 之前加完。
            exchange.responseHeaders.add("Content-Type", "video/mp4")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            if (partial) {
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/$fileSize")
            }
            val isHead = exchange.requestMethod?.equals("HEAD", ignoreCase = true) == true
            exchange.sendResponseHeaders(if (partial) 206 else 200, if (isHead) -1 else length)
            // 在**开始**响应时就登记：mpv 对整段片源常常是一条长响应（seek 时丢弃字节前进），
            // 若等到写完才登记，长连接期间的请求事实就完全看不到。
            val record = ServedHttpRequest(
                method = exchange.requestMethod.orEmpty(),
                startByte = start,
                endByte = end,
                status = if (partial) 206 else 200,
            )
            registered = record
            requests.add(record)
            if (!isHead) {
                try {
                    writeThrottled(exchange.responseBody, start, length) { written ->
                        record.servedBytes = written
                    }
                } catch (disconnected: ClientDisconnected) {
                    // 客户端（mpv）在 seek / 关闭播放器时提前断开是本用例的正常路径，不是服务故障；
                    // 如实记为 aborted，便于区分「读完了」与「被中断」。
                    record.aborted = true
                } finally {
                    record.elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000
                }
            }
        } catch (serverFailure: IOException) {
            // 非客户端断开：本地样片打开/读取失败、响应头或响应体建立失败。如实记录并显式暴露，
            // 不冒充正常路径（用例断言 [errors] 为空）。异常不向 HttpServer 线程外逃逸。
            errors.add(serverFailure)
            System.err.println(
                "[mediamp-test-http] server-side failure while serving " +
                    "${registered ?: exchange.requestURI}: $serverFailure",
            )
            serverFailure.printStackTrace()
        } finally {
            exchange.close()
        }
    }

    /** `bytes=a-b`（两端都可省略）→ 规范化区间；不可满足时返回 null（由调用方回 416）。 */
    private fun parseRange(header: String?): Triple<Long, Long, Boolean>? {
        if (header == null) return Triple(0L, fileSize - 1, false)
        val match = RANGE_HEADER.matchEntire(header.trim()) ?: return null
        val (rawStart, rawEnd) = match.destructured
        var start = rawStart.takeIf { it.isNotEmpty() }?.toLong() ?: 0L
        var end = rawEnd.takeIf { it.isNotEmpty() }?.toLong() ?: (fileSize - 1)
        if (rawStart.isEmpty()) {
            // 后缀区间 `bytes=-N`：取末尾 N 字节。
            start = (fileSize - end).coerceAtLeast(0L)
            end = fileSize - 1
        }
        if (start >= fileSize || start > end) return null
        return Triple(start, end.coerceAtMost(fileSize - 1), true)
    }

    /**
     * 节流写出 [length] 字节。**只有响应体写入**失败被转换为 [ClientDisconnected]（客户端提前断开）；
     * 样片打开/读取失败原样冒泡，由 [serve] 记入 [errors]，不会被当成正常断开。
     */
    private fun writeThrottled(
        out: OutputStream,
        start: Long,
        length: Long,
        onProgress: (Long) -> Unit,
    ) {
        RandomAccessFile(file.toFile(), "r").use { source ->
            source.seek(start)
            val buffer = ByteArray(CHUNK_BYTES)
            val startedAt = System.nanoTime()
            var written = 0L
            while (written < length) {
                val wanted = minOf(CHUNK_BYTES.toLong(), length - written).toInt()
                val read = source.read(buffer, 0, wanted)
                if (read <= 0) break
                writeOrClientDisconnect(out, buffer, read)
                written += read
                onProgress(written)
                val targetNanos = written * 1_000_000_000L / throttleBytesPerSecond
                val sleepNanos = targetNanos - (System.nanoTime() - startedAt)
                if (sleepNanos > 0) {
                    Thread.sleep(sleepNanos / 1_000_000L, (sleepNanos % 1_000_000L).toInt())
                }
            }
            flushOrClientDisconnect(out)
        }
    }

    private fun writeOrClientDisconnect(out: OutputStream, buffer: ByteArray, length: Int) {
        try {
            out.write(buffer, 0, length)
        } catch (disconnect: IOException) {
            throw ClientDisconnected(disconnect)
        }
    }

    private fun flushOrClientDisconnect(out: OutputStream) {
        try {
            out.flush()
        } catch (disconnect: IOException) {
            throw ClientDisconnected(disconnect)
        }
    }

    /** 响应体写入失败＝客户端提前断开；仅供 [serve] 与 [writeThrottled] 内部区分，不外泄语义。 */
    private class ClientDisconnected(cause: IOException) : IOException(cause)

    private companion object {
        const val CHUNK_BYTES = 64 * 1024
        val RANGE_HEADER = Regex("bytes=(\\d*)-(\\d*)")
    }
}

/**
 * 一次 HTTP 请求的服务端事实（见 [MediampTestHttpMediaServer.requests]）。
 *
 * 在响应开始时登记、随写出过程更新，因此长连接的进度在测试期间即可读；[aborted] 区分「完整写完」
 * 与「客户端提前断开」（seek 或关闭播放器）。
 */
internal class ServedHttpRequest(
    val method: String,
    /** 本次响应实际发送的起始字节（`Range` 解析后的绝对值）。 */
    val startByte: Long,
    val endByte: Long,
    val status: Int,
) {
    @Volatile
    var servedBytes: Long = 0

    @Volatile
    var elapsedMillis: Long = 0

    @Volatile
    var aborted: Boolean = false

    /** 本响应体尚需发送的字节数（完整写完则为 0）。用于「截止时服务端仍有未完成响应」判定。 */
    val remainingBytes: Long get() = (endByte - startByte + 1) - servedBytes

    override fun toString(): String =
        "ServedHttpRequest($method bytes=$startByte-$endByte status=$status " +
            "served=$servedBytes remaining=$remainingBytes elapsedMs=$elapsedMillis aborted=$aborted)"
}
