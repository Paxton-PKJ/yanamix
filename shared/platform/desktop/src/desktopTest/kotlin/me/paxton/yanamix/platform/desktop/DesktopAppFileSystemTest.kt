package me.paxton.yanamix.platform.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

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
