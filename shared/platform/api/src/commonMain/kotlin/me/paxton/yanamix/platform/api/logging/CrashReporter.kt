package me.paxton.yanamix.platform.api.logging

interface CrashReporter {
    fun record(error: Throwable, context: Map<String, String> = emptyMap())
}

object NoopCrashReporter : CrashReporter {
    override fun record(error: Throwable, context: Map<String, String>) = Unit
}
