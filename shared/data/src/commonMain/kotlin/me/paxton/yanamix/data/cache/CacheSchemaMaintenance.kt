package me.paxton.yanamix.data.cache

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.QueryResult

internal fun SqlDriver.ensureCacheSchemaMaintenance() {
    ensureGenreCacheTable()
    ensureCachedMediaItemProductionEndYearColumn()
    ensureItemLibraryAttributionTable()
}

internal fun SqlDriver.ensureItemLibraryAttributionTable() {
    // Existing cache databases may predate ItemLibraryAttribution (ADR-0035). The table is additive
    // and only stores disposable itemId -> libraryId attribution, so creating it idempotently keeps
    // old cache files readable.
    execute(
        identifier = null,
        sql = """
            CREATE TABLE IF NOT EXISTS ItemLibraryAttribution (
                server_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                library_id TEXT NOT NULL,
                cached_at_epoch_ms INTEGER NOT NULL,
                PRIMARY KEY (server_id, item_id)
            )
        """.trimIndent(),
        parameters = 0,
        binders = null,
    )
}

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

private fun SqlDriver.ensureCachedMediaItemProductionEndYearColumn() {
    // Existing cache databases may predate the additive production_end_year column; without this
    // idempotent schema maintenance, the next cached media write would fail on old cache files.
    if (cachedMediaItemHasColumn("production_end_year")) return
    execute(
        identifier = null,
        sql = "ALTER TABLE CachedMediaItem ADD COLUMN production_end_year INTEGER",
        parameters = 0,
        binders = null,
    )
}

private fun SqlDriver.cachedMediaItemHasColumn(columnName: String): Boolean = executeQuery(
    identifier = null,
    sql = "PRAGMA table_info(CachedMediaItem)",
    mapper = { cursor ->
        var exists = false
        while (cursor.next().value) {
            if (cursor.getString(1) == columnName) {
                exists = true
            }
        }
        QueryResult.Value(exists)
    },
    parameters = 0,
    binders = null,
).value

