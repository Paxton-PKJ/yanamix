package me.paxton.yanamix.platform.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.FileCrashReporter
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import org.koin.core.annotation.KoinInternalApi

class DesktopAppFileSystemTest {
    @Test
    fun productionPlatformLifecycleRootIsCreatedAtApplicationStart() {
        // Not a coverage assertion: production listeners and the persistent log consumer live under
        // PlatformServices, so a lazy root would let tests construct them while the app never does.
        assertTrue(
            desktopPlatformModule().eagerInstances.any {
                it.beanDefinition.primaryType == DesktopPlatformServices::class
            },
        )
    }

    @OptIn(KoinInternalApi::class)
    @Test
    fun crashReporterResolvesToFileCrashReporterInsteadOfNoop() {
        val module = desktopPlatformModule()
        val crashFactory = module.mappings.values.firstOrNull { factory ->
            factory.beanDefinition.primaryType == FileCrashReporter::class &&
                CrashReporter::class in factory.beanDefinition.secondaryTypes
        }
        assertTrue(
            crashFactory != null,
            "desktopPlatformModule must bind FileCrashReporter to CrashReporter",
        )
        assertFalse(
            module.mappings.values.any { it.beanDefinition.primaryType == NoopCrashReporter::class },
            "desktopPlatformModule must not bind NoopCrashReporter",
        )
    }

    @Test
    fun databaseDirectoryUsesPersistentConfigDirectory() {
        val paths = DesktopAppPaths()
        val directories = DesktopAppFileSystem(paths).directories

        assertEquals(
            paths.configDirectory.resolve("database").absolutePath,
            directories.database.value,
        )
        assertNotEquals(directories.cache, directories.database)
    }
}
