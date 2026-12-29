package me.paxton.yanamix.platform.api.system

import kotlin.time.Instant

/**
 * 把 UTC [Instant]（如 Emby DateCreated）按**当前系统时区**格式化为「年-月-日 时:分:秒」。
 *
 * 为何必须做平台实现：项目无 kotlinx-datetime，`kotlin.time.Instant` 不提供到本地时区的转换；
 * 各平台用各自原生 API（JVM `ZonedDateTime` / Android `java.util.Calendar` 或同 JVM 栈）完成 UTC→本地时区换算，
 * 单一 common 算法只能切片显示 UTC 原 string，不符合用户所在时区。
 *
 * 失败（无法解析）返回 null，不伪造时间——调用方按缺失处理。
 */
expect fun Instant.formatLocalDateTime(): String?

/**
 * 把 epoch 毫秒按**当前系统时区**格式化为「时:分:秒.毫秒」（24 小时制，如 `14:30:44.653`）。
 *
 * 专供日志查看器的时间列：日志行只需时刻、不需日期（环形缓冲仅存 2000 条，跨日极少见），故与
 * [formatLocalDateTime] 分开而非复用后再切串。
 *
 * 为何必须是平台实现：`LogEntry.timestamp` 是 epoch 毫秒（UTC 基准），换算到本地时区需要时区库。
 * 原实现用纯算术 `timestamp / 3600 % 24` 直接取模，**等效于恒按 UTC 显示**——用户在 UTC+8 会看到比
 * 手机/系统时钟早 8 小时的时间，与其它界面（播放器时钟等）对不上，排查时也容易误判事件先后。
 *
 * 失败（时区库异常）返回 null，由调用方决定回退，不伪造时间。
 */
expect fun formatLocalTimeOfDay(epochMillis: Long): String?

/**
 * 把 epoch 毫秒按**当前系统时区**格式化为「yyyyMMdd-HHmmss」（例如 `20260919-194303`）。
 *
 * 专供按启动分文件的日志持久化使用（见 ADR-0071 决策 8）：
 * 每次启动生成一个按启动时刻命名的日志文件 `app-log-<yyyyMMdd-HHmmss>.txt`。
 *
 * 为何必须是平台实现：`epochMillis` 是 UTC 基准，换算到本地时区需要时区库支持。
 */
expect fun formatLogFileTimestamp(epochMillis: Long): String
