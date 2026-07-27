package me.paxton.yanamix.platform.api.logging

data class LogEntry(
    val timestamp: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val throwableMessage: String? = null,
    val context: LogContext? = null,
)

/**
 * 日志上下文:用于标识日志的来源组件和操作目的
 *
 * @property component 发起组件(必需),如 HomeScreen, DetailScreen, PlayerController
 * @property operation 操作目的(可选),如 loadData, playVideo, updateSettings
 * @property extras 其他自定义上下文信息(可选)
 */
data class LogContext(
    val component: String,
    val operation: String? = null,
    val extras: Map<String, String>? = null,
)
