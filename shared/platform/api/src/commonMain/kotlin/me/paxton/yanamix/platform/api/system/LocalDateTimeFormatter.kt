package me.paxton.yanamix.platform.api.system

import kotlin.time.Instant

/**
 * 把 UTC [Instant]（如 Emby DateCreated）按**当前系统时区**格式化为「年-月-日 时:分:秒」。
 *
 * 为何必须做平台实现：项目无 kotlinx-datetime，`kotlin.time.Instant` 不提供到本地时区的转换；
 * 各平台用各自原生 API（JVM `ZonedDateTime` / Android `java.util.Calendar` 或同 JVM 栈）完成 UTC→本地时区换算，
 * 单一 common 实法只能切片显示 UTC 原 string，不符合用户所在时区。
 *
 * 失败（无法解析）返回 null，不伪造时间——调用方按缺失处理。
 */
expect fun Instant.formatLocalDateTime(): String?
