package me.paxton.yanamix.platform.api.logging

interface AppLogger {
    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable? = null,
        context: LogContext? = null,
    )
}
