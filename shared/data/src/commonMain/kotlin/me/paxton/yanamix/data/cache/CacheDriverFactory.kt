package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.SqlDriver

expect fun createCacheDriver(cacheDirPath: String): SqlDriver
