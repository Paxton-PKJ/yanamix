package me.paxton.yanamix.appshell.diagnostics

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** 启动探针的具名配置属性。未设置开关时保持生产默认关闭。 */
object LibraryStartupProbeProperties {
    const val Enabled = "yanamix.probe.libraryStartup"
    const val OutputDir = "yanamix.probe.libraryStartup.outputDir"
}

/** 开关已启用但输出目录缺失/为空白时的显式配置错误（不静默关闭探针）。 */
class LibraryStartupProbeConfigurationException(message: String) : IllegalStateException(message)

/**
 * 从进程系统属性解析探针配置。
 *
 * - 仅 `yanamix.probe.libraryStartup=true`（忽略大小写）启用；未设置、空值或其他值都保持关闭。
 * - 关闭时不读取 `outputDir`，也不创建/访问任何目录（属性存在不等于启用）。
 * - 启用但 `outputDir` 缺失/空白时抛 [LibraryStartupProbeConfigurationException]。
 */
fun resolveDesktopLibraryStartupProbe(
    readProperty: (String) -> String? = System::getProperty,
    clock: () -> Long = System::nanoTime,
    wallClockMillis: () -> Long = System::currentTimeMillis,
): DesktopLibraryStartupProbe? {
    val enabledRaw = readProperty(LibraryStartupProbeProperties.Enabled)
    if (enabledRaw?.trim()?.equals("true", ignoreCase = true) != true) return null
    val outputRaw = readProperty(LibraryStartupProbeProperties.OutputDir)
    if (outputRaw.isNullOrBlank()) {
        throw LibraryStartupProbeConfigurationException(
            "${LibraryStartupProbeProperties.Enabled}=true requires " +
                "${LibraryStartupProbeProperties.OutputDir} to name an output directory",
        )
    }
    return DesktopLibraryStartupProbe(
        outputDir = Path.of(outputRaw),
        enabledPropertyValue = enabledRaw,
        outputDirPropertyValue = outputRaw,
        clock = clock,
        wallClockMillis = wallClockMillis,
    )
}

private data class ClockCorrelation(
    val beforeNanos: Long,
    val wallTimeEpochMillis: Long,
    val afterNanos: Long,
)

private fun captureClockCorrelation(clock: () -> Long, wallClockMillis: () -> Long): ClockCorrelation {
    val beforeNanos = clock()
    val wallTimeEpochMillis = wallClockMillis()
    val afterNanos = clock()
    return ClockCorrelation(beforeNanos, wallTimeEpochMillis, afterNanos)
}

/**
 * 桌面启动探针：`System.nanoTime` 单一原点 + 并发安全内存队列。
 *
 * 记录路径只做 `ConcurrentLinkedQueue.add`，不写日志、不落盘、不进 Compose state。
 * 导出在应用关闭/取消/失败之后由入口调用一次；不覆盖旧证据（唯一文件名 + `CREATE_NEW`）。
 */
class DesktopLibraryStartupProbe(
    val outputDir: Path,
    private val enabledPropertyValue: String,
    private val outputDirPropertyValue: String,
    private val clock: () -> Long = System::nanoTime,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
) : LibraryStartupProbe {
    private val startCorrelation = captureClockCorrelation(clock, wallClockMillis)

    override val originNanos: Long = startCorrelation.beforeNanos

    private val events = ConcurrentLinkedQueue<LibraryStartupEvent>()
    private val exported = AtomicBoolean(false)

    override fun nowNanos(): Long = clock()

    override fun recordSpan(phase: String, startNanos: Long, endNanos: Long) {
        events.add(LibraryStartupEvent.Span(LibraryStartupSpan(phase, startNanos, endNanos)))
    }

    override fun recordFrame(frameTimeNanos: Long) {
        events.add(LibraryStartupEvent.Frame(LibraryStartupFrame(frameTimeNanos, clock())))
    }

    override fun snapshot(): LibraryStartupSnapshot = snapshotOf(events)

    /**
     * 恰导出一次。第二次调用显式抛错，不覆盖第一次的文件、也不静默成功。
     * IO 失败原样抛出，由入口决定与原始业务异常的关系。
     */
    fun exportOnce(): Path {
        check(exported.compareAndSet(false, true)) {
            "library startup probe has already been exported"
        }
        val endCorrelation = captureClockCorrelation(clock, wallClockMillis)
        val snapshot = snapshot()
        Files.createDirectories(outputDir)
        val file = outputDir.resolve("library-startup-${UUID.randomUUID()}.json")
        val json = renderJson(snapshot, endCorrelation)
        Files.write(
            file,
            json.toByteArray(StandardCharsets.UTF_8),
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
        )
        return file
    }

    private fun renderJson(
        snapshot: LibraryStartupSnapshot,
        endCorrelation: ClockCorrelation,
    ): String = buildString {
        append("{\n")
        append("  \"schemaVersion\": ").append(jsonString(LibraryStartupProbeSchemaVersion)).append(",\n")
        append("  \"originNanos\": ").append(snapshot.originNanos).append(",\n")
        append("  \"clockCorrelation\": ")
        appendClockCorrelation(startCorrelation, endCorrelation)
        append(",\n")
        append("  \"enabledProperty\": {\"name\": ")
            .append(jsonString(LibraryStartupProbeProperties.Enabled))
            .append(", \"value\": ").append(jsonString(enabledPropertyValue)).append("},\n")
        append("  \"outputDirProperty\": {\"name\": ")
            .append(jsonString(LibraryStartupProbeProperties.OutputDir))
            .append(", \"value\": ").append(jsonString(outputDirPropertyValue)).append("},\n")
        append("  \"eventCount\": ").append(snapshot.events.size).append(",\n")
        append("  \"spanCount\": ").append(snapshot.spanCount).append(",\n")
        append("  \"frameCount\": ").append(snapshot.frameCount).append(",\n")
        append("  \"frameTiming\": ")
            .append(jsonString("Compose withFrameNanos callback timestamp and probe now; not GPU present"))
            .append(",\n")
        append("  \"notCovered\": [")
        append(jsonString("db-open"))
        append(", ").append(jsonString("real image decode / GPU upload"))
        append(", ").append(jsonString("theme seed commit"))
        append(", ").append(jsonString("input consumption acknowledgement"))
        append("],\n")
        append("  \"events\": [\n")
        snapshot.events.forEachIndexed { index, event ->
            append("    ")
            when (event) {
                is LibraryStartupEvent.Span -> {
                    append("{\"type\": \"span\", \"phase\": ").append(jsonString(event.value.phase))
                    append(", \"startNanos\": ").append(event.value.startNanos)
                    append(", \"endNanos\": ").append(event.value.endNanos).append("}")
                }
                is LibraryStartupEvent.Frame -> {
                    append("{\"type\": \"frame\", \"frameTimeNanos\": ").append(event.value.frameTimeNanos)
                    append(", \"observedNanos\": ").append(event.value.observedNanos).append("}")
                }
            }
            if (index != snapshot.events.lastIndex) append(',')
            append('\n')
        }
        append("  ]\n")
        append("}\n")
    }

    /**
     * Wall time is sampled between monotonic reads. Its millisecond unit does not imply nanosecond
     * synchronization or fixed 1 ms precision.
     */
    private fun StringBuilder.appendClockCorrelation(
        start: ClockCorrelation,
        end: ClockCorrelation,
    ) {
        append("{\"start\": ")
        appendClockCorrelationPoint(start)
        append(", \"end\": ")
        appendClockCorrelationPoint(end)
        append('}')
    }

    private fun StringBuilder.appendClockCorrelationPoint(correlation: ClockCorrelation) {
        append("{\"probeNanosBefore\": ").append(correlation.beforeNanos)
        append(", \"wallTimeEpochMillis\": ").append(correlation.wallTimeEpochMillis)
        append(", \"probeNanosAfter\": ").append(correlation.afterNanos).append('}')
    }

    private fun snapshotOf(queue: ConcurrentLinkedQueue<LibraryStartupEvent>): LibraryStartupSnapshot =
        LibraryStartupSnapshot(originNanos = originNanos, events = queue.toList())

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (character in value) {
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character < ' ') {
                    append("\\u")
                    append(character.code.toString(16).padStart(4, '0'))
                } else {
                    append(character)
                }
            }
        }
        append('"')
    }
}
