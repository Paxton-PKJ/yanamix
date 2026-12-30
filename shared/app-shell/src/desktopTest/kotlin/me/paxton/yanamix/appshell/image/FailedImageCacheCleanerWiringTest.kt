package me.paxton.yanamix.appshell.image

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheCleaner
import me.paxton.yanamix.data.cache.CacheComponent
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.ui.foundation.image.FailedImageRegistry
import me.paxton.yanamix.ui.foundation.image.ImageDecodeClass
import me.paxton.yanamix.ui.foundation.image.ImageRequestIdentity

class FailedImageCacheCleanerWiringTest {
    @Test
    fun manualCacheCleanerStillClearsFailedImageRegistry() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
            YanamixCache.Schema.create(it)
        }
        try {
            val registry = FailedImageRegistry()
            val failureKey = ImageRequestIdentity.authenticated(
                url = "https://emby.example.test/Items/movie-2/Images/Primary",
                serverId = "server-1",
                userId = "user-1",
                decodeClass = ImageDecodeClass.Constrained,
            ).failureKey
            while (!registry.isGivenUp(failureKey)) {
                registry.increment(failureKey)
            }
            assertTrue(registry.isGivenUp(failureKey))

            val cleaner = CacheCleaner(
                sqlCacheLifecycle = SqlCacheLifecycle(YanamixCache(driver)),
                sqlCacheSizeBytes = { 0L },
                imageDiskCacheSizeBytes = { 0L },
                playerDiskCacheSizeBytes = { 0L },
                serverCardDetailsCacheSizeBytes = { 0L },
                danmakuFontSizeBytes = { 0L },
                iconPackSizeBytes = { 0L },
                clearImageMemoryCache = {},
                clearImageDiskCache = {},
                clearFailedImageState = { registry.clearAll() },
            )

            val result = cleaner.clearAll()

            assertTrue(CacheComponent.IMAGE_FAILURE_STATE in result.clearedComponents)
            assertEquals(0, registry.count(failureKey))
            assertFalse(registry.isGivenUp(failureKey))
        } finally {
            driver.close()
        }
    }
}
