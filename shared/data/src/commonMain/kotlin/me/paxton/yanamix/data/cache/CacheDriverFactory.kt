package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.SqlDriver
import org.koin.core.scope.Scope

expect fun Scope.createCacheDriver(databaseDirPath: String): SqlDriver
