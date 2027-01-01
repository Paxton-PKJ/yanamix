package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.SqlDriver

/**
 * Optional driver capability for executing a multi-query read snapshot inside a non-blocking
 * read-only transaction (for example SQLite `BEGIN DEFERRED` with `PRAGMA query_only = ON`
 * on Desktop).
 */
internal interface ReadSnapshotSqlDriver : SqlDriver {
    fun <R> withReadTransaction(body: () -> R): R
}

/**
 * Runs [body] inside a single SQLite read snapshot transaction.
 *
 * On Desktop (`SerializedWriteSqliteDriver`), this opens a non-blocking read-only transaction
 * without acquiring `writeLock` (reusing any enclosing read or write transaction on the current
 * thread). On Android and drivers without [ReadSnapshotSqlDriver], this falls back to
 * [Transacter.transactionWithResult].
 */
internal expect fun <R> Transacter.withReadTransaction(body: () -> R): R
