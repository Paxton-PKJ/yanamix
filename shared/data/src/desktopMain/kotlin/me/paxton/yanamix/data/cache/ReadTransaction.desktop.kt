package me.paxton.yanamix.data.cache

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.SqlDriver
import java.lang.reflect.Field
import java.lang.reflect.Method

private val transacterDriverAccessor: (TransacterImpl) -> SqlDriver? = run {
    var clazz: Class<*>? = TransacterImpl::class.java
    var method: Method? = null
    var field: Field? = null
    while (clazz != null && method == null && field == null) {
        method = runCatching { clazz.getDeclaredMethod("getDriver") }.getOrNull()
        if (method == null) {
            field = runCatching { clazz.getDeclaredField("driver") }.getOrNull()
        }
        clazz = clazz.superclass
    }
    when {
        method != null -> {
            method.isAccessible = true
            { transacter -> method.invoke(transacter) as? SqlDriver }
        }
        field != null -> {
            field.isAccessible = true
            { transacter -> field.get(transacter) as? SqlDriver }
        }
        else -> { _ -> null }
    }
}

internal actual fun <R> Transacter.withReadTransaction(body: () -> R): R {
    val driver = (this as? TransacterImpl)?.let(transacterDriverAccessor)
    return if (driver is ReadSnapshotSqlDriver) {
        driver.withReadTransaction(body)
    } else {
        transactionWithResult { body() }
    }
}
