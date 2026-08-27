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
     * 追踪作用域内，日志查看器按无分组平铺展示，向后兼容。
     */
    val traceId: String? = null,
    /**
     * 请求 id：标识同一次**逻辑取数尝试**，其内多条日志共享此 id，被日志查看器聚为单个请求子节点。
     *
     * 两类作用域：
     * - HTTP 请求：含 Ktor 自动跟随的 307/308 重定向跳转，故整条重定向链与最终响应同属一个子节点。
     * - 一次 Coil 取图：由图片拦截器开启，覆盖缓存查找与（仅在未命中时发生的）网络下载。因此缓存命中
     *   的图片同样有 requestId，尽管全无网络往来——「请求」在此指对图片的一次索取，不单指网络请求。
     *
     * 为空表示不属于任何单次取数尝试（如业务层日志）。
     */
    val requestId: String? = null,
    /**
     * 发起本次操作的**页面标识**（路由类简单名，如 `Library`）。与 [traceId] 同属事件元数据，由日志
     * 框架经协程上下文自动注入（见 [currentPageScope]），业务代码无需感知页面概念。
     *
     * 语义是「发起页」而非「写入日志时的当前页」：页面归属绑定在页面自身的作用域上，故后台刷新、
     * 预热、离屏完成的请求都仍归属发起它的页面。
     *
     * 日志查看器据此在操作节点折叠态显示页面名（经 `logPageLabel` 映射为本地化文案）。
     * 为空表示无页面上下文（应用启动期、纯后台任务），不显示页面标签。
     */
    val pageScope: String? = null,
)

/**
 * 日志所属**业务域**：日志标签体系的分类主轴（ADR-0048）。
 *
 * 为什么是枚举而非字符串：域标签是用户可见文本，须走 [me.paxton.yanamix.ui.foundation.i18n.localizedAppText]
 * 本地化，故数据层只能存稳定 key、由展示层映射文案。枚举同时使词表在编译期收敛——新增取值必须显式
 * 扩充此处与展示层的 exhaustive `when`，拼写漂移不可能发生（原先 `component: String` 累积出十种
 * 混着「实现类名 / 架构层 / 业务域」三种口径的取值，正是本次规整要消除的）。
 *
 * 粒度：按「用户能指认的功能面」划分，不按代码模块或实现相似度划分。收藏虽与媒体库共用条目查询
 * 实现，但有专属顶层入口，故独立为 [Favorites]；连接与认证归 [Server]。
 */
enum class LogDomain {
    /**
     * 服务器：连接、账号会话与**服务器卡片概览**——测试连接、解析服务器信息、用户认证、恢复会话、
     * 用户登出，以及媒体库计数 / 最近播放时间。
     *
     * 后两者虽在查媒体条目，但唯一调用方是服务器管理页的服务器卡片（与 currentUser 一批并发请求，
     * 用于填充「电影 N · 剧集 M · 最近播放」），故按用户所在功能面归此域而非 [Library]。
     */
    Server,

    /**
     * 媒体库内容：库列表/计数、浏览、题材/标签、详情、人物详情、推荐、继续观看。
     *
     * 判据是「没有单一归属页面、其内容本质即媒体库」——如库列表被媒体库页/服务器管理页/搜索页/聚合
     * 用例共用，详情被详情页/播放目标解析/跨服判同共用。若某操作只服务于一个专属页面，应归该页面
     * 对应的域（如收藏 → [Favorites]、服务器卡片概览 → [Server]）。
     */
    Library,

    /** 搜索：搜索媒体/内容、搜索建议、搜索筛选选项、按外部 ID 查找。 */
    Search,

    /**
     * 收藏：获取收藏列表、设置收藏状态。
     *
     * 独立于 [Library]——它有专属顶层入口（收藏页 / 聚合收藏页），是用户能直接指认的功能面。
     * 早期按「本质仍是条目查询」归入 [Library]，但那是按实现相似度而非用户视角划分，导致在收藏页
     * 请求时日志显示「媒体库」，与用户所在位置不符。
     */
    Favorites,

    /** 播放：请求播放信息、上报播放开始/进度/停止、上报观看状态。 */
    Playback,

    /** 弹幕：自动匹配、手动搜索、获取/加载/注入弹幕。 */
    Danmaku,

    /** 图片：Coil 图片加载与其传输层请求。 */
    Image,
}

/**
 * 日志上下文：标识日志的所属业务域与操作目的。
 *
 * @property domain 所属业务域（见 [LogDomain]）。**可空**：传输层（HTTP 客户端）无从知道自己服务于
 *   哪个域——同一个 `EmbyHttpClient` 实例同时服务连接、媒体库、播放上报，填任何单一值都会与实际
 *   所属操作矛盾。故传输层留空，由日志查看器取所在操作节点内首个非空 domain 冒泡得出（与
 *   [EXTRA_SERVER_NAME] / [EXTRA_CACHE_RESULT] 的冒泡路径一致）。
 * @property operation 操作目的（可选），如 `获取继续观看`。**只表业务目的**：传输层不再写
 *   `HTTP请求` 这类层次名词（那由日志查看器按 [LogEntry.requestId] 派生的「层」标签表达），
 *   使操作节点标题可直接取组内首个非空 operation 而无需回避传输层日志。
 * @property extras 其他自定义上下文信息（可选），键统一定义在本类 companion。
 */
data class LogContext(
    val domain: LogDomain? = null,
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
         * [CACHE_RESULT_HIT_STALE] 且操作内存在 [EXTRA_REFRESH_STATUS] = [REFRESH_STATUS_SUCCESS]
         * 的日志后合成，用于把折叠态标签从「陈旧缓存·刷新中」切换为「缓存已刷新」。
         */
        const val CACHE_RESULT_REFRESHED = "refreshed"

        /**
         * [extras] 键：陈旧缓存命中后「后台回源刷新」的结果。由缓存层在后台刷新协程内写入，供日志
         * 查看器把陈旧标签升级为 [CACHE_RESULT_REFRESHED]。取值见 [REFRESH_STATUS_SUCCESS] /
         * [REFRESH_STATUS_FAILED]。
         */
        const val EXTRA_REFRESH_STATUS = "refresh.status"

        /** [EXTRA_REFRESH_STATUS] 值：后台回源刷新成功，缓存已更新。 */
        const val REFRESH_STATUS_SUCCESS = "success"

        /** [EXTRA_REFRESH_STATUS] 值：后台回源刷新失败，继续使用陈旧数据。 */
        const val REFRESH_STATUS_FAILED = "failed"

        /** [extras] 键：后台刷新失败的错误描述，与 [REFRESH_STATUS_FAILED] 同时写入。 */
        const val EXTRA_REFRESH_ERROR = "refresh.error"

        const val EXTRA_CACHE_IDENTITY = "cache.identity"
        const val EXTRA_CACHE_KIND = "cache.kind"
        const val EXTRA_CACHE_INTENT = "cache.intent"
        const val EXTRA_CACHE_GENERATION = "cache.generation"
        const val EXTRA_CACHE_COORDINATION = "cache.coordination"
        const val EXTRA_CACHE_COMMIT = "cache.commit"
        const val EXTRA_CACHE_COMMIT_REJECTION = "cache.commit_rejection"
        const val EXTRA_CACHE_GC_ACTION = "cache.gc_action"
        const val EXTRA_CACHE_GC_CANDIDATES = "cache.gc_candidates"
        const val EXTRA_CACHE_RETIRED_KEYS = "cache.retired_keys"

        /**
         * [extras] 键：发起图片请求的页面标识（当前路由简单名，如 `Library`）。由 Coil 拦截器写入，
         * 供日志查看器在图片操作节点折叠态区分「哪个页面在加载图」——图片节点标题恒为「加载图片」，
         * 页面与类型是其唯一区分维度。
         */
        const val EXTRA_IMAGE_PAGE = "image.page"

        /** [extras] 键：图片类型（如 `Images/Primary`），与 [EXTRA_IMAGE_PAGE] 共同决定图片归组粒度。 */
        const val EXTRA_IMAGE_KIND = "image.kind"

        /**
         * [extras] 键：本次图片结果的数据来源（Coil `DataSource.name`：MEMORY_CACHE / MEMORY /
         * DISK / NETWORK）。日志查看器按「缓存系（前三者）vs 网络」两档聚合成图片节点折叠态的
         * 来源汇总标签（`缓存 N · 网络 M`），使「这页图是否真在重下」无需展开即可判断。
         */
        const val EXTRA_IMAGE_SOURCE = "image.dataSource"

        /** [EXTRA_IMAGE_SOURCE] 值：真正走了网络下载；其余取值均属缓存系。 */
        const val IMAGE_SOURCE_NETWORK = "NETWORK"

        /**
         * [extras] 键：本次请求的**用途标识**（稳定 key，非文案），由发起该请求的客户端写入，供日志
         * 查看器把请求子节点的折叠态摘要渲染成「用途 · 主机 → 状态码」而非一整条裸 URL。
         *
         * 为什么需要：折叠态原先只显示 `GET <完整URL> → <码>`，长 URL 撑满整行，而「这条请求在做什么」
         * 只能从路径里辨认（`/api/v2/bangumi/7038678` 之类几乎不可读）。一次弹幕自动匹配会并发十余条
         * 请求，逐条展开才能判断谁是谁——请求与其业务结果虽已配对在同一子节点内，观感上仍像「对不上」。
         *
         * 取稳定 key 而非直接写文案：用途是用户可见文本，须走 localizedAppText（AGENTS 全局 i18n 前提），
         * 故数据层只存 key、文案在展示侧解析（与 [EXTRA_IMAGE_KIND] / 页面标识同一范式）。
         * 未写入时查看器回退到原 URL 摘要，故对既有调用点零影响。
         */
        const val EXTRA_REQUEST_KIND = "request.kind"

        /** [EXTRA_REQUEST_KIND] 值：按关键词搜索番剧。 */
        const val REQUEST_KIND_DANMAKU_SEARCH = "danmaku.search"

        /** [EXTRA_REQUEST_KIND] 值：拉取番剧的分集列表。 */
        const val REQUEST_KIND_DANMAKU_BANGUMI = "danmaku.bangumi"

        /** [EXTRA_REQUEST_KIND] 值：拉取某一集的弹幕内容。 */
        const val REQUEST_KIND_DANMAKU_COMMENT = "danmaku.comment"
    }
}
