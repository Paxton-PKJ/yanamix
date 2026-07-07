package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import org.koin.core.scope.Scope

actual fun Scope.createCacheDriver(cacheDirPath: String): SqlDriver {
    val dir = File(cacheDirPath)
    if (!dir.exists()) dir.mkdirs()
    val dbFile = File(dir, "yanamix_cache.db")
    val url = "jdbc:sqlite:${dbFile.absolutePath}"
    return if (dbFile.exists()) {
        JdbcSqliteDriver(url)
    } else {
        JdbcSqliteDriver(url).also { YanamixCache.Schema.create(it) }
    }.also { it.ensureCacheSchemaMaintenance() }
}
