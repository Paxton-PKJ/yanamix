package me.paxton.yanamix.platform.desktop

import jdk.jfr.Event
import jdk.jfr.Name
import me.paxton.yanamix.platform.api.logging.currentPageScope
import me.paxton.yanamix.platform.api.logging.currentRequestId
import me.paxton.yanamix.platform.api.logging.currentTraceId

@Name("yanamix.AppLog")
internal class DiagnosticAppLog : Event() {
    @JvmField var tag = ""
    @JvmField var level = ""
    @JvmField var message = ""
    @JvmField var traceId: String? = null
    @JvmField var requestId: String? = null
    @JvmField var pageScope: String? = null
    @JvmField var nano = 0L
}

internal object DiagnosticAppLogs {
    private val enabled = System.getProperty("yanamix.diagnostics.captureDir") != null

    fun record(level: String, tag: String, message: String) {
        if (!enabled) return
        DiagnosticAppLog().also {
            it.nano = System.nanoTime()
            it.tag = tag
            it.level = level
            it.message = message
            it.traceId = currentTraceId()
            it.requestId = currentRequestId()
            it.pageScope = currentPageScope()?.toString()
            it.commit()
        }
    }
}
