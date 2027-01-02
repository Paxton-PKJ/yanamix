package me.paxton.yanamix.platform.android

import android.content.ContextWrapper
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.FileCrashReporter
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.storage.CachingTokenStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.koin.core.annotation.KoinInternalApi
import org.koin.dsl.koinApplication

class AndroidAppFileSystemTest {
    @OptIn(KoinInternalApi::class)
    @Test
    fun productionPlatformLifecycleRootIsCreatedAtApplicationStart() {
        // PlatformServices resolves Android appearance/network callbacks, persistent logging and the
        // filesystem initializer; the production root itself must therefore be eager.
        val root = createTempDirectory("yanamix-android-module").toFile()
        val module = androidPlatformModule(TestContext(root.resolve("files"), root.resolve("cache")))
        assertTrue(module.eagerInstances.any { it.beanDefinition.primaryType == AndroidPlatformServices::class })
        val tokenStoreFactory = module.mappings.values.firstOrNull { factory ->
            factory.beanDefinition.primaryType == CachingTokenStore::class &&
                TokenStore::class in factory.beanDefinition.secondaryTypes
        }
        assertTrue(
            tokenStoreFactory != null,
            "androidPlatformModule must wrap AndroidTokenStore with CachingTokenStore",
        )
        assertTrue(
            tokenStoreFactory.beanDefinition.callbacks.onClose != null,
            "androidPlatformModule must register onClose lifecycle hook for CachingTokenStore",
        )
    }

    @OptIn(KoinInternalApi::class)
    @Test
    fun crashReporterResolvesToFileCrashReporterInsteadOfNoop() {
        val root = createTempDirectory("yanamix-android-crash-binding").toFile()
        try {
            val module = androidPlatformModule(TestContext(root.resolve("files"), root.resolve("cache")))
            val crashFactory = module.mappings.values.firstOrNull { factory ->
                factory.beanDefinition.primaryType == FileCrashReporter::class &&
                    CrashReporter::class in factory.beanDefinition.secondaryTypes
            }
            assertTrue(
                crashFactory != null,
                "androidPlatformModule must bind FileCrashReporter to CrashReporter",
            )
            assertFalse(
                module.mappings.values.any { it.beanDefinition.primaryType == NoopCrashReporter::class },
                "androidPlatformModule must not bind NoopCrashReporter",
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun crashReporterUsesAndroidTvPlatformIdWhenIsTvIsTrueAndAndroidMobileOtherwise() {
        val mobileRoot = createTempDirectory("yanamix-android-mobile-crash").toFile()
        val tvRoot = createTempDirectory("yanamix-android-tv-crash").toFile()
        try {
            val mobileApp = koinApplication(createEagerInstances = false) {
                modules(androidPlatformModule(TestContext(mobileRoot.resolve("files"), mobileRoot.resolve("cache")), isTv = false))
            }
            try {
                val mobileReporter = mobileApp.koin.get<CrashReporter>()
                assertTrue(mobileReporter is FileCrashReporter)
                mobileReporter.record(IllegalStateException("mobile-boom"))
                val mobileCrash = mobileRoot.resolve("files/logs").listFiles()
                    ?.single { it.name.startsWith("crash-") && it.name.endsWith(".txt") }
                assertTrue(mobileCrash != null, "Expected mobile crash file to be written")
                assertTrue("platform: android-mobile" in mobileCrash.readText(Charsets.UTF_8))
            } finally {
                mobileApp.close()
            }

            val tvApp = koinApplication(createEagerInstances = false) {
                modules(androidPlatformModule(TestContext(tvRoot.resolve("files"), tvRoot.resolve("cache")), isTv = true))
            }
            try {
                val tvReporter = tvApp.koin.get<CrashReporter>()
                assertTrue(tvReporter is FileCrashReporter)
                tvReporter.record(IllegalStateException("tv-boom"))
                val tvCrash = tvRoot.resolve("files/logs").listFiles()
                    ?.single { it.name.startsWith("crash-") && it.name.endsWith(".txt") }
                assertTrue(tvCrash != null, "Expected tv crash file to be written")
                assertTrue("platform: android-tv" in tvCrash.readText(Charsets.UTF_8))
            } finally {
                tvApp.close()
            }
        } finally {
            mobileRoot.deleteRecursively()
            tvRoot.deleteRecursively()
        }
    }

    @Test
    fun databaseDirectoryUsesPersistentFilesDirectory() {
        val root = createTempDirectory("yanamix-android-directories").toFile()
        val filesDir = root.resolve("files")
        val cacheDir = root.resolve("cache")
        val directories = AndroidAppFileSystem(TestContext(filesDir, cacheDir)).directories

        assertEquals(filesDir.resolve("database").absolutePath, directories.database.value)
        assertNotEquals(directories.cache, directories.database)
    }

    private class TestContext(
        private val files: File,
        private val cache: File,
    ) : ContextWrapper(null) {
        override fun getApplicationContext() = this

        override fun getFilesDir(): File = files

        override fun getCacheDir(): File = cache
    }
}
