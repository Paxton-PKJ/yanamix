package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Transacter

internal actual fun <R> Transacter.withReadTransaction(body: () -> R): R =
    transactionWithResult { body() }
