package me.paxton.yanamix.data.cache

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import java.io.File
import org.koin.core.scope.Scope

actual fun Scope.createCacheDriver(cacheDirPath: String): SqlDriver {
    val dir = File(cacheDirPath)
    if (!dir.exists()) dir.mkdirs()
    return AndroidSqliteDriver(
        schema = YanamixCache.Schema,
        context = get<Context>(),
        name = File(dir, "yanamix_cache.db").absolutePath,
    ).also { it.ensureCacheSchemaMaintenance() }
}
