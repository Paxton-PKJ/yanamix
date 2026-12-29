package me.paxton.yanamix.appshell.image

import coil3.PlatformContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.paxton.yanamix.appshell.di.FakeSettingsStore
import me.paxton.yanamix.appshell.di.FakeTokenStore
import me.paxton.yanamix.data.image.ServerTokenResolver
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * Coil 3.5 的 DiskLruCache 构造时不读 journal，第一次 get/edit/size 时才在全局锁内解析。
 * runtime 必须在自己的构造期（owner 的后台 dispatcher、开屏期间）把它解析完，
 * 解析失败只记 Warning，不能让 runtime 构造失败。
 */
class AppImageRuntimeJournalPreloadTest {
    @Test
    fun productionRuntimeParsesTheDiskJournalBeforeItIsReturned() {
        val directory = Files.createTempDirectory("image-runtime-journal-")
        val logger = RecordingLogger()
        val runtime = createAppImageRuntime(input(directory, logger))
        try {
            assertTrue(
                Files.isRegularFile(directory.resolve("images").resolve("journal")),
                "The journal must already be initialized when the runtime is returned",
            )
            assertEquals(emptyList(), logger.entries.filter { it.level == LogLevel.Warning })
        } finally {
            runtime.close()
            deleteDirectory(directory)
        }
    }

    @Test
    fun journalFailureIsLoggedAndDoesNotFailRuntimeConstruction() {
        val directory = Files.createTempDirectory("image-runtime-journal-failure-")
        // A regular file where the cache directory must be: initializing the journal cannot write into it.
        Files.writeString(directory.resolve("images"), "not a directory")
        val logger = RecordingLogger()
        val runtime = createAppImageRuntime(input(directory, logger))
        try {
            val warnings = logger.entries.filter { it.level == LogLevel.Warning }
            assertEquals(1, warnings.size, "Exactly one warning for the failed journal preload: ${logger.entries}")
            assertEquals("AppImageRuntime", warnings.single().tag)
            assertEquals(LogDomain.Image, warnings.single().context?.domain)
            assertNotNull(warnings.single().cause)
        } finally {
            runtime.close()
            deleteDirectory(directory)
        }
    }

    private fun input(directory: Path, logger: AppLogger) = AppImageRuntimeInput(
        platformContext = PlatformContext.INSTANCE,
        cacheDirectory = directory.toString(),
        tokenResolver = ServerTokenResolver(FakeSettingsStore(), FakeTokenStore()),
        requestPolicy = TestImageRequestPolicy,
        logger = logger,
        startupProbe = null,
    )

    private class RecordingLogger : AppLogger {
        data class Entry(val level: LogLevel, val tag: String, val message: String, val cause: Throwable?, val context: LogContext?)

        val entries = mutableListOf<Entry>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            synchronized(entries) { entries += Entry(level, tag, message, cause, context) }
        }
    }

    private fun deleteDirectory(directory: Path) {
        Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach {
            check(it.toAbsolutePath().startsWith(directory.toAbsolutePath()))
            Files.delete(it)
        } }
    }
}
