package me.paxton.yanamix.platform.api.logging

/**
 * 日志**写入端**。
 *
 * 为什么与 [LogStorage] 分开成两个窄接口：[LogStorage] 的五个成员全部面向读取（日志查看器用），
 * 而 [StorageBackedLogger] 只需要「把这条日志交出去」这一个能力。让 logger 依赖读接口，会迫使
 * 任何写入实现都得实现四个它用不到的读方法；反过来把 [append] 并进 [LogStorage] 则让「读接口」
 * 名不副实。故按能力拆分，由具体实现（[InMemoryLogStorage]、[PersistentLogStorage]）同时实现二者。
 */
interface LogSink {
    /**
     * 追加一条日志。
     *
     * **不得让调用方等待 IO。** 本方法是 suspend，但实现不应在此等待落盘完成——[StorageBackedLogger]
     * 在每条业务日志上调用它，若这里同步等磁盘，整个应用的日志写入都会被磁盘速度拖住。
     * 落盘实现须把条目交给独立的写入协程后立即返回。
     */
    suspend fun append(entry: LogEntry)
}
