package me.paxton.yanamix.platform.api.logging

import java.io.File
import java.util.IdentityHashMap
import me.paxton.yanamix.platform.api.system.formatLogFileTimestamp

/**
 * File-backed [CrashReporter] that synchronously persists crash diagnostics to
 * `crash-<yyyyMMdd-HHmmss>.txt` inside the persistent logs directory.
 *
 * - Uses [formatLogFileTimestamp] (backed by `java.util.Calendar`) for Android `minSdk = 24`
 *   and Desktop compatibility without `java.time.*`.
 * - Appends `-1`, `-2`, ... suffixes on same-second filename collisions.
 * - Writes UTF-8 synchronously so fatal crashes are flushed before process termination.
 * - Never calls [AppLogger] and never throws from [record]; write failures go to [onFailure]
 *   (defaulting to `System.err`).
 */
class FileCrashReporter(
    private val logsDirectory: File,
    private val platformId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val threadNameProvider: () -> String = { Thread.currentThread().name },
    private val maxStackTraceLines: Int = StackTraceFormatter.DEFAULT_CRASH_MAX_LINES,
    private val maxStackTraceChars: Int = StackTraceFormatter.DEFAULT_CRASH_MAX_CHARS,
    private val onFailure: (String, Throwable) -> Unit = ::reportCrashWriterFailureToStderr,
) : CrashReporter {
    private val writeLock = Any()

    override fun record(error: Throwable, context: Map<String, String>) {
        try {
            val timestampMillis = clock()
            val timestampText = formatLogFileTimestamp(timestampMillis)
            val threadName = runCatching { threadNameProvider() }.getOrElse { "unknown" }
            val reportText = buildCrashReport(
                timestampMillis = timestampMillis,
                timestampText = timestampText,
                platformId = platformId,
                threadName = threadName,
                context = context,
                error = error,
                maxStackTraceLines = maxStackTraceLines,
                maxStackTraceChars = maxStackTraceChars,
            )
            synchronized(writeLock) {
                ensureDirectory(logsDirectory)
                val targetFile = resolveCrashFile(logsDirectory, timestampText)
                targetFile.writeText(reportText, Charsets.UTF_8)
            }
        } catch (writeFailure: Throwable) {
            runCatching {
                onFailure("Failed to write crash report in ${logsDirectory.absolutePath}", writeFailure)
            }
        }
    }

    companion object {
        private const val MAX_CAUSE_CHAIN_DEPTH = 16

        private fun ensureDirectory(directory: File) {
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                throw IllegalStateException("Cannot create crash logs directory: ${directory.absolutePath}")
            }
        }

        internal fun resolveCrashFile(directory: File, timestampText: String): File {
            val baseName = "crash-$timestampText"
            val primary = File(directory, "$baseName.txt")
            if (!primary.exists()) return primary
            var suffix = 1
            while (true) {
                val candidate = File(directory, "$baseName-$suffix.txt")
                if (!candidate.exists()) return candidate
                suffix++
            }
        }

        internal fun buildCrashReport(
            timestampMillis: Long,
            timestampText: String,
            platformId: String,
            threadName: String,
            context: Map<String, String>,
            error: Throwable,
            maxStackTraceLines: Int,
            maxStackTraceChars: Int,
        ): String = buildString {
            appendLine("=== Yanamix Crash Report ===")
            appendLine("timestamp: $timestampText ($timestampMillis)")
            appendLine("platform: $platformId")
            appendLine("thread: ${CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(threadName))}")
            if (context.isEmpty()) {
                appendLine("context: (none)")
            } else {
                appendLine("context:")
                context.entries.sortedBy { it.key }.forEach { (key, value) ->
                    val sanitizedKey = CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(key))
                    val sanitizedValue = CrashDiagnosticSanitizer.sanitizeContextValue(key, LogRedactor.redact(value))
                    appendLine("  $sanitizedKey=$sanitizedValue")
                }
            }
            val exceptionType = error::class.qualifiedName ?: error::class.simpleName ?: "Throwable"
            appendLine("exception: $exceptionType")
            val sanitizedMessage = error.message?.let { CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(it)) } ?: "(none)"
            appendLine("message: $sanitizedMessage")
            appendCauseChain(error)
            appendLine("stack_trace:")
            appendLine(
                StackTraceFormatter.formatBounded(
                    throwable = error,
                    maxLines = maxStackTraceLines,
                    maxChars = maxStackTraceChars,
                ),
            )
        }

        private fun StringBuilder.appendCauseChain(root: Throwable) {
            val visited = IdentityHashMap<Throwable, Boolean>()
            visited[root] = true
            var current = root.cause
            var depth = 0
            if (current == null) {
                appendLine("cause_chain: (none)")
                return
            }
            appendLine("cause_chain:")
            while (current != null && depth < MAX_CAUSE_CHAIN_DEPTH) {
                if (visited.put(current, true) != null) {
                    appendLine("  [cycle detected]")
                    break
                }
                depth += 1
                val type = current::class.qualifiedName ?: current::class.simpleName ?: "Throwable"
                val sanitizedCauseMessage = current.message?.let {
                    CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(it))
                } ?: "(none)"
                appendLine("  #$depth $type: $sanitizedCauseMessage")
                current = current.cause
            }
            if (current != null && depth >= MAX_CAUSE_CHAIN_DEPTH) {
                appendLine("  ... (cause chain truncated at $MAX_CAUSE_CHAIN_DEPTH)")
            }
        }
    }
}

/**
 * Default failure channel for crash reporting internals: writes directly to `System.err`
 * and deliberately bypasses [AppLogger] to avoid recursion.
 */
internal fun reportCrashWriterFailureToStderr(message: String, error: Throwable) {
    val sanitizedMessage = CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(message))
    val sanitizedErrorMessage = error.message?.let { CrashDiagnosticSanitizer.sanitizeText(LogRedactor.redact(it)) }
    System.err.println("[CrashReporter] $sanitizedMessage: ${error::class.simpleName}: $sanitizedErrorMessage")
}
