package me.paxton.yanamix.platform.api.logging

/**
 * 日志存储接口，用于读取应用日志历史记录。
 * 实现应当考虑性能，避免一次性加载全部日志导致内存问题。
 */
interface LogStorage {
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
