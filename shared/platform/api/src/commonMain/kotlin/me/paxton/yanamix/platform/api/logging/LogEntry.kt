package me.paxton.yanamix.platform.api.logging

data class LogEntry(
    val timestamp: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val throwableMessage: String? = null,
    val context: LogContext? = null,
    /**
     * 链路追踪 id：标识同一次业务操作（如「获取继续观看」）。由日志框架经协程上下文自动注入，
     * 非调用方业务上下文，故放在 LogEntry 事件元数据层而非 LogContext。为空表示该日志未处于
     * 追踪作用域内（如弹幕日志），日志查看器按无分组平铺展示，向后兼容。
     */
    val traceId: String? = null,
    /**
     * 请求 id：标识同一次逻辑网络请求，含其自动跟随的 307/308 重定向跳转（同一次请求的所有跳转
     * 与最终响应共享同一 requestId）。日志查看器据此把重定向链聚为单个请求子节点。为空表示非请求日志。
     */
    val requestId: String? = null,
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
) {
    companion object {
        /**
         * [extras] 键：HTTP 响应状态码（字符串形式的数字，如 "200"、"307"）。由网络层在记录每一跳
         * 请求日志时写入，供日志查看器渲染成独立状态码标签（chip），无需从 message 文本解析。
         */
        const val EXTRA_HTTP_STATUS = "http.status"

        /**
         * [extras] 键：服务器显示名（如「家庭影院」）。由数据源层在记录业务操作日志时写入，来源为本地
         * 服务器记录（[me.paxton.yanamix.datasource.api.DatasourceAuthSession.serverInfo]，含用户自定义名），
         * 供日志查看器在操作节点折叠态渲染成服务器名标签。会话建立前的连接/认证类操作拿不到时不写入。
         */
        const val EXTRA_SERVER_NAME = "server.name"

        /**
         * [extras] 键：本次数据加载的缓存结果。由缓存层（CachingMediaRepository）在走缓存的方法里写入，
         * 供日志查看器在操作节点折叠态渲染成缓存标签（chip），并据此区分「走缓存」与「回源联网」。
         * 取值见 [CACHE_RESULT_HIT_FRESH] / [CACHE_RESULT_HIT_STALE] / [CACHE_RESULT_MISS]。
         * 不走缓存的方法（如 collectionCounts/details/search）不写入，折叠态不显示缓存标签。
         */
        const val EXTRA_CACHE_RESULT = "cache.result"

        /** [EXTRA_CACHE_RESULT] 值：命中缓存且数据新鲜（未过 TTL），本次未发起任何网络请求。 */
        const val CACHE_RESULT_HIT_FRESH = "hit_fresh"

        /**
         * [EXTRA_CACHE_RESULT] 值：命中缓存但数据已过期，立即返回旧数据、同时后台独立刷新。
         * 后台刷新协程携带本次操作的 traceId（通过 withTraceId 显式传播），故其触发的 datasource →
         * HTTP 日志会并入本操作节点（延迟追加），而非另起独立节点——日志查看器展开时可见「陈旧缓存返回 +
         * 后台回源请求」两类日志交织在同一操作节点内（回源请求时间戳晚于陈旧缓存日志，符合因果顺序）。
         */
        const val CACHE_RESULT_HIT_STALE = "hit_stale"

        /** [EXTRA_CACHE_RESULT] 值：未命中缓存，本次回源联网（同一操作节点下可见其触发的 HTTP 请求）。 */
        const val CACHE_RESULT_MISS = "miss"

        /**
         * [EXTRA_CACHE_RESULT] 的 UI 派生值：陈旧命中后后台刷新已成功。
         * 注意：此值不由缓存层写入 extras，而是由日志查看器在组装操作节点时，检测到
         * [CACHE_RESULT_HIT_STALE] 且操作内存在 `refresh.status = success` 日志后合成，
         * 用于把折叠态标签从「陈旧缓存·刷新中」切换为「缓存已刷新」。
         */
        const val CACHE_RESULT_REFRESHED = "refreshed"
    }
}
