package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

/** 测试用记录型 AppLogger：捕获完整字段（level/operation/message），供应用层日志断言。 */
internal class RecordingAppLogger : AppLogger {
    data class Record(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val operation: String?,
    )

    val records = mutableListOf<Record>()

    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        records += Record(level, tag, message, context?.operation)
    }
}
