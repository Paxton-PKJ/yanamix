package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.SqlDriver

internal fun SqlDriver.ensureGenreCacheTable() {
    // Existing cache databases may predate CachedGenre. The table is additive and only stores
    // disposable directory cache data, so creating it idempotently keeps old cache files readable.
    execute(
        identifier = null,
        sql = """
            CREATE TABLE IF NOT EXISTS CachedGenre (
                server_id TEXT NOT NULL,
                library_id TEXT NOT NULL,
                genre_id TEXT NOT NULL,
                name TEXT NOT NULL,
                cached_at_epoch_ms INTEGER NOT NULL,
                PRIMARY KEY (server_id, library_id, genre_id)
            )
        """.trimIndent(),
        parameters = 0,
        binders = null,
    )
}

