package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import java.io.File

actual fun createCacheDriver(cacheDirPath: String): SqlDriver {
    val dir = File(cacheDirPath)
    if (!dir.exists()) dir.mkdirs()
    val dbPath = File(dir, "yanamix_cache.db").absolutePath
    return AndroidSqliteDriver(
        schema = YanamixCache.Schema,
        name = dbPath,
    )
}
