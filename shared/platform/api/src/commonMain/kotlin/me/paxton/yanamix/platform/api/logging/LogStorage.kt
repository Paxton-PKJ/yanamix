package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.flow.Flow

/**
 * 日志存储接口，用于读取应用日志历史记录。
 * 实现应当考虑性能，避免一次性加载全部日志导致内存问题。
 */
interface LogStorage {
    /**
     * 内容变更信号。**订阅时立即收到一次**，此后每次存储内容发生变化（追加新条目 / 被清空）各收到一次。
     *
     * 为什么发**信号**而不是新条目本身：日志查看器渲染的是由全量条目派生的两级树（`buildLogTree`），
     * 单条增量无法局部更新——一条新日志可能并入既有操作节点并改变其状态码/来源汇总，也可能新开节点。
     * 因此消费方收到信号后按自身筛选条件重读，语义最简单，也不会与 [readRecentLogs] 的筛选/上限口径分叉。
     *
     * 为什么「订阅即得一次」是契约的一部分：消费方总需要一次「补上订阅之前已有内容」的全量读取。若让
     * 消费方自己在订阅前先读一次，「读完」与「订阅上」之间就存在窗口，期间写入的日志所发的信号会因当时
     * 尚无订阅者而丢失——那条日志要等下一条无关日志到来才显现，空闲应用上可能就是永远不显现。把首次
     * 信号并入本流即从根上消除该窗口，消费方只需 `collect` 一处逻辑。
     *
     * 消费方须自行节流：日志可能密集写入（如一次页面加载并发数十个图片请求）。
     */
    val changes: Flow<Unit>

    /**
     * 读取最近的日志条目，按时间倒序排列（最新在前）。
     * @param maxCount 最多返回的日志条数
     * @param minLevel 最低日志等级，null 表示所有等级
     * @return 日志条目列表
     */
    suspend fun readRecentLogs(maxCount: Int = 1000, minLevel: LogLevel? = null): List<LogEntry>

    /**
     * 按标签筛选日志条目。
     * @param tag 标签名称
     * @param maxCount 最多返回的日志条数
     * @param minLevel 最低日志等级，null 表示所有等级
     * @return 日志条目列表
     */
    suspend fun readLogsByTag(tag: String, maxCount: Int = 1000, minLevel: LogLevel? = null): List<LogEntry>

    /**
     * 清空所有日志记录。
     */
    suspend fun clearAllLogs()

    /**
     * 获取当前日志总数量（用于展示）。
     */
    suspend fun getLogCount(): Long
}
