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
     * 发起本次操作的**来源**（谁发起）。页面标识是主要取值，另有两个保留取值表示非页面发起方。
     *
     * - **页面标识**（路由类简单名，如 `Library`）：由页面自身发起。与 [traceId] 同属事件元数据，由
     *   日志框架经协程上下文自动注入（见 [currentPageScope]），业务代码无需感知页面概念。
     * - **保留取值**：[PAGE_SCOPE_SYNC]（后台同步——离线写队列补发、成员投影同步）、
     *   [PAGE_SCOPE_SESSION_RESTORE]（启动期会话恢复）。这两类事不属于任何页面，此前只能留空，
     *   日志查看器的归属标签遂退回业务域（「收藏」「媒体库」），与「从收藏页发起」的显示完全一样——
     *   用户无从区分「我刚点的」与「它自己在跑」。
     *
     * 语义是「发起方」而非「写入日志时的当前页」：归属绑定在发起方自身的作用域上，故后台刷新、
     * 预热、离屏完成的请求都仍归属发起它的那方。
     *
     * 字段名沿用 `pageScope`：其标识符家族（[currentPageScope] / [withPageScope] / [pageScopeContextElement]
     * 及各展示层引用）横跨 7 个模块、一百八十余处，改名零功能收益，故只扩语义、不改名。
     *
     * 日志查看器据此在操作节点折叠态显示来源名（经展示层 `logPageLabel` 映射为本地化文案）。
     * 为空表示确无来源上下文，不显示来源标签。
     */
    val pageScope: String? = null,
    /**
     * 当前内存日志视图中的事件序号。日志条目在语义上就是一个事件序列，序号是它本来就该有的身份；
     * 用时间戳或内容当身份是错误的，因为相同内容、相同毫秒时间戳都可以合法重复。
     *
     * 序号只由日志存储在条目进入内存视图时分配，不写入磁盘格式，也不要求跨进程持久化。
     */
    val sequence: Long = 0L,
    /**
     * Bounded formatted stack trace captured by [StorageBackedLogger] for [LogLevel.Warning] and
     * [LogLevel.Error] entries when a [Throwable] cause is supplied. Null for lower levels,
     * entries without a cause, and legacy persisted log lines that predate key `s`.
     */
    val stackTrace: String? = null,
) {
    companion object {
        /**
         * [pageScope] 保留取值：**后台同步**——离线写队列补发、成员投影同步。
         *
         * 这两件事由后台自行发起，不属于任何页面。在此之前 [pageScope] 只能留空，归属标签遂退回业务域
         * （「收藏」「媒体库」），与「从收藏页发起」的显示完全一样——用户无法区分「我刚点的」与
         * 「它自己在跑」。取值取稳定 key（非文案），文案由展示层 `logPageLabel` 映射（AGENTS 全局 i18n 前提）。
         */
        const val PAGE_SCOPE_SYNC = "Sync"

        /**
         * [pageScope] 保留取值：**启动期会话恢复**。恢复会话的是应用自身而非某个页面——该场景的操作名
         * 本就是「恢复会话」（见 [LogDomain.Server]），此取值描述的正是这件事本身。
         *
         * 为什么不用 `"Startup"`：展示层已有 `"Splash"` → 「启动」的映射，两个 key 映射同一文案会让
         * 日志里出现两个同名标签且无从区分；而既有用户可见文本不得修改，故只能让新取值让路。
         */
        const val PAGE_SCOPE_SESSION_RESTORE = "SessionRestore"
    }
}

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

        /** Playback report inputs; absent optional protocol fields are recorded as the string "null". */
        const val EXTRA_PLAYBACK_ITEM_ID = "playback.report.item_id"
        const val EXTRA_PLAYBACK_SESSION_ID = "playback.report.session_id"
        const val EXTRA_PLAYBACK_MEDIA_SOURCE_ID = "playback.report.media_source_id"
        const val EXTRA_PLAYBACK_POSITION_TICKS = "playback.report.position_ticks"
        const val EXTRA_PLAYBACK_RUNTIME_TICKS = "playback.report.runtime_ticks"
        const val EXTRA_PLAYBACK_IS_PAUSED = "playback.report.is_paused"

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
         * [EXTRA_CACHE_RESULT] 的 UI 派生值：陈旧命中且这个盒子自己那次后台刷新**已失败**。
         * 注意：此值不由缓存层写入 extras，而是由日志查看器在组装操作节点时，检测到
         * [CACHE_RESULT_HIT_STALE] 且操作内存在 [EXTRA_REFRESH_STATUS] = [REFRESH_STATUS_FAILED]
         * 的日志后合成，用于把折叠态标签从「陈旧缓存·刷新中」切换为「陈旧缓存·刷新失败」。
         */
        const val CACHE_RESULT_STALE_REFRESH_FAILED = "stale_refresh_failed"

        /**
         * [EXTRA_CACHE_RESULT] 的 UI 派生值：陈旧命中且这个盒子自己那次后台刷新**被取消**
         * （发起方停止订阅 / 作用域取消，见 [REFRESH_STATUS_CANCELLED]）。
         * 注意：与 [CACHE_RESULT_REFRESHED] 一样是 UI 派生值，不由缓存层写入 extras。
         * 意义在于把「刷新中」收窄成**真正还没结束**的刷新——被取消的刷新不会再有终态，
         * 若沿用 [CACHE_RESULT_HIT_STALE]，这些盒子会永远停在「陈旧缓存·刷新中」。
         */
        const val CACHE_RESULT_STALE_REFRESH_CANCELLED = "stale_refresh_cancelled"

        /**
         * [extras] 键：陈旧缓存命中后「后台回源刷新」的结果。由缓存层在后台刷新协程内写入，供日志
         * 查看器把陈旧标签升级为 [CACHE_RESULT_REFRESHED]。取值见 [REFRESH_STATUS_SUCCESS] /
         * [REFRESH_STATUS_FAILED] / [REFRESH_STATUS_CANCELLED]。
         */
        const val EXTRA_REFRESH_STATUS = "refresh.status"

        /** [EXTRA_REFRESH_STATUS] 值：后台回源刷新成功，缓存已更新。 */
        const val REFRESH_STATUS_SUCCESS = "success"

        /** [EXTRA_REFRESH_STATUS] 值：后台回源刷新失败，继续使用陈旧数据。 */
        const val REFRESH_STATUS_FAILED = "failed"

        /**
         * [EXTRA_REFRESH_STATUS] 值：发起方停止订阅或作用域取消，刷新未完成，陈旧数据保持不变。
         *
         * 它必须存在的原因：没有终态的刷新在日志查看器里与「仍在刷新」不可区分。真机 2026-09-24 日志
         * 的 81 个陈旧命中盒子里有 31 个没有任何终态，全部来自页面订阅路径的取消——那些盒子会永远
         * 停在「陈旧缓存·刷新中」，而刷新早就不会回来了。
         */
        const val REFRESH_STATUS_CANCELLED = "cancelled"

        /** [extras] 键：后台刷新失败的错误描述，与 [REFRESH_STATUS_FAILED] 同时写入。 */
        const val EXTRA_REFRESH_ERROR = "refresh.error"

        const val EXTRA_CACHE_IDENTITY = "cache.identity"
        const val EXTRA_CACHE_KIND = "cache.kind"
        const val EXTRA_CACHE_INTENT = "cache.intent"
        const val EXTRA_CACHE_GENERATION = "cache.generation"
        const val EXTRA_CACHE_COORDINATION = "cache.coordination"

        /**
         * [EXTRA_CACHE_COORDINATION] 值：本次请求成为该缓存身份的生产者，自己发起回源。
         *
         * 与 [CACHE_COORDINATION_JOINED] 是同一枚举里**唯一被日志查看器读取**的两个取值。它们描述的是
         * 「这次请求在协调器里扮演什么角色」，属**盒内信息**（展开态可见），**不参与标签合成**——陈旧命中
         * 标签只由这个盒子自己的刷新终态决定（决策 28i）。故集中定义在此，调用点（`CacheInFlightCoordinator`）
         * 不得写裸字面量。同文件的 `superseded` / `commit_rejected` / `invalidated` 目前只供人读，未随之
         * 提升为常量。
         */
        const val CACHE_COORDINATION_PRODUCER = "producer"

        /**
         * [EXTRA_CACHE_COORDINATION] 值：同一身份已有在途请求，本次并入等待其结果，自己不发起回源。
         *
         * 并入者同样会收到**自己那次刷新**的终态：它等到的结果照常经 `logBackgroundRefreshResult` 写入
         * 它自己的 trace（真机实测 09-20 日志 3/6、09-24 日志 2/4 的 joined 盒子带 success），故它不需要
         * 「已并入」这类特殊标签——见 [CACHE_RESULT_REFRESHED] 与决策 28i。
         */
        const val CACHE_COORDINATION_JOINED = "joined"

        const val EXTRA_CACHE_COMMIT = "cache.commit"
        const val EXTRA_CACHE_COMMIT_REJECTION = "cache.commit_rejection"
        const val EXTRA_CACHE_GC_ACTION = "cache.gc_action"
        const val EXTRA_CACHE_GC_CANDIDATES = "cache.gc_candidates"
        const val EXTRA_CACHE_RETIRED_KEYS = "cache.retired_keys"

        /** Membership projection lifecycle status, used by the cache synchronization seam. */
        const val EXTRA_MEMBERSHIP_SYNC_STATUS = "membership.sync.status"
        const val EXTRA_MEMBERSHIP_SYNC_ERROR_KIND = "membership.sync.error_kind"

        /**
         * [extras] 键：成员同步失败时的底层错误原文（`DomainError.toString()`，其中 StorageFailure 的
         * cause 即 `withStorageErrorMapping` 捕获到的异常 message）。与 [EXTRA_MEMBERSHIP_SYNC_ERROR_KIND]
         * 并列写入：error_kind 只给类名，P5i 现场 13 次失败全是 StorageFailure 却无从定位来源。沿用后台刷新
         * 失败的既有处理方式（见 [EXTRA_REFRESH_ERROR]，同样落 `result.error.toString()`），不新增任何截断。
         */
        const val EXTRA_MEMBERSHIP_SYNC_ERROR_DETAIL = "membership.sync.error_detail"

        const val MEMBERSHIP_SYNC_STARTED = "started"
        const val MEMBERSHIP_SYNC_SUCCEEDED = "succeeded"
        const val MEMBERSHIP_SYNC_FAILED = "failed"

        // P5p.2（ADR-0069 §4.10）：metadata 轴按库枚举随同步重写删除，
        // membership.excluded.* / membership.enumerated.libraries / membership.library_source
        // 常量一并移除（同步只拉 Resume + 收藏两份完整清单，无逐库排除与库清单来源）。

        /** Durable local-first queue synchronization status and request outcome. */
        const val EXTRA_PENDING_OPERATION_SYNC_STATUS = "pending_operation.sync.status"
        const val EXTRA_PENDING_OPERATION_SYNC_RESULT = "pending_operation.sync.result"
        const val EXTRA_PENDING_OPERATION_KIND = "pending_operation.kind"
        const val EXTRA_PENDING_OPERATION_NETWORK_ONLINE = "pending_operation.network_online"
        const val EXTRA_PENDING_OPERATION_SERVER_ID = "pending_operation.server_id"
        const val EXTRA_PENDING_OPERATION_ERROR_KIND = "pending_operation.error_kind"
        const val EXTRA_PENDING_OPERATION_ERROR_DETAIL = "pending_operation.error_detail"

        const val PENDING_OPERATION_STATUS_SKIPPED_OFFLINE = "skipped_offline"
        const val PENDING_OPERATION_STATUS_BLOCKED = "blocked"
        const val PENDING_OPERATION_STATUS_SESSION_MISSING = "session_missing"
        const val PENDING_OPERATION_STATUS_SESSION_USER_MISMATCH = "session_user_mismatch"
        const val PENDING_OPERATION_STATUS_REQUEST_STARTED = "request_started"
        const val PENDING_OPERATION_STATUS_REQUEST_FINISHED = "request_finished"
        const val PENDING_OPERATION_STATUS_REQUEST_CANCELLED = "request_cancelled"

        // P5p.5a（ADR-0068 v1.13）：入队留证 / 单条操作落库失败 / 排空层失败三个新状态。
        const val PENDING_OPERATION_STATUS_ENQUEUED = "enqueued"
        const val PENDING_OPERATION_STATUS_COMMIT_FAILED = "commit_failed"
        const val PENDING_OPERATION_STATUS_DRAIN_FAILED = "drain_failed"

        /** [extras] 键：入队日志的条目 id（与 [EXTRA_PENDING_OPERATION_SERVER_ID] 并列）。 */
        const val EXTRA_PENDING_OPERATION_ENTITY_ID = "pending_operation.entity_id"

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

        /**
         * [extras] 键：桌面缓存库驱动的写入阶段（`begin` / `commit` / `rollback` / `close`）。
         *
         * 由 `SerializedWriteSqliteDriver` 写入。为什么独立成阶段字段而不是塞进 message：一次写入失败
         * 可能同时带出「提交失败 + 回滚失败 + 关闭失败」三条附加事实，只有按阶段区分才能一眼看出
         * 究竟卡在哪一步（ADR-0073）。
         */
        const val EXTRA_DB_WRITE_PHASE = "db.write.phase"

        /**
         * [extras] 键：写入失败时**已确定的结果状态**，与 [EXTRA_DB_WRITE_PHASE] 并列写入。
         *
         * 取值：`committed`（已提交）/ `rolled_back`（已回滚）/ `sql_failed`（SQL 或事务语句失败）/
         * `unconfirmed`（结果未确认）。存在的意义是让「提交成功但关闭失败」不被读成「提交失败」——
         * 这是 ADR-0073 明确要求分开的两种事实。
         */
        const val EXTRA_DB_WRITE_OUTCOME = "db.write.outcome"

        /**
         * [extras] 键：本次写入在应用级写锁上**等待**的毫秒数。只在到达时锁已被持有（即确有竞争）时
         * 才记，不做阈值过滤。与 [EXTRA_DB_WRITE_QUEUED] / [EXTRA_DB_WRITE_WAITING] 不同，
         * 它是实测耗时而非数量估算。
         */
        const val EXTRA_DB_WRITE_WAIT_MS = "db.write.wait_ms"

        /** [extras] 键：到达写锁时队列长度的估算值（竞争取样存在竞态，不是完整排队审计）。 */
        const val EXTRA_DB_WRITE_QUEUED = "db.write.queued"

        /** [extras] 键：持有应用级写锁的毫秒数（估算）。 */
        const val EXTRA_DB_WRITE_HOLD_MS = "db.write.hold_ms"

        /** [extras] 键：释放写锁前等待者数量的估算值。 */
        const val EXTRA_DB_WRITE_WAITING = "db.write.waiting"

        /**
         * [extras] 键：这条驱动排队记录是**本次持锁区间的哪个角色**（`waiter` / `holder`）。
         *
         * 取值不是线程的永久身份，只是**这一条采样记录**的角色：
         * - `waiter`：到达时锁已被持有（既等待过，也就一定有等待时长）；
         * - `holder`：到达时无竞争、释放前已有等待者（别人被这条写挡住）。
         *
         * 为什么必须有它：DB.1 只在「到达时锁已被占用」时才记录排队，于是**从未等待过的持锁者**
         * 一条日志都不产生，无从看出「谁挡住了后来者」。加角色后仍**不是完整阻塞审计**——
         * 队列数量是取样、日志在解锁后才落盘（顺序可能与锁顺序不同），一条 waiter 后面的 holder
         * 不必然是挡它的那一个（ADR-0073 §8）。取值范围见 [DB_WRITE_ROLE_WAITER] / [DB_WRITE_ROLE_HOLDER]。
         */
        const val EXTRA_DB_WRITE_ROLE = "db.write.role"

        /** [EXTRA_DB_WRITE_ROLE] 值：到达写锁时锁已被持有，本次实际等待过。 */
        const val DB_WRITE_ROLE_WAITER = "waiter"

        /** [EXTRA_DB_WRITE_ROLE] 值：到达时无竞争，但释放前已有等待者。 */
        const val DB_WRITE_ROLE_HOLDER = "holder"

        /**
         * [extras] 键：**实际读到**的 SQLite 日志模式（如 `wal` / `delete`）。
         *
         * 由桌面缓存库驱动在初始化锚连接时写入：请求 `journal_mode=WAL` 之后，SQLite 实际给出的模式
         * 才是事实——回滚日志模式下驱动仍可运行，但那意味着读者阻挡提交的风险依旧存在，只有把这个值
         * 记录下来才能从日志里分辨「真的是 WAL」与「悄悄退回了回滚日志」（ADR-0074）。
         *
         * **尚未读到模式时不写这个键**：不伪造、不用默认值顶替。
         */
        const val EXTRA_DB_JOURNAL_MODE = "db.journal_mode"

        // ------------------------------------------------------------------
        // cache.timing.*：一次缓存提交尝试的分段耗时（CT.1，ADR-0075）。
        //
        // 独立命名空间，**不驱动任何查看器状态**：不写 [EXTRA_REFRESH_STATUS]、不写
        // [EXTRA_CACHE_RESULT]、不写 [EXTRA_CACHE_COMMIT] / [EXTRA_CACHE_COMMIT_REJECTION]。
        // 复用它们会把「一次提交尝试的耗时记录」混进刷新终态与提交拒绝的既有判定。
        //
        // 计量单位统一为**纳秒整数**，键名一律以 `_ns` 结尾；父项与直接子项的层级关系写在各键注释里。
        // 缺省语义统一为：**未进入该阶段就不写这个键**（不是 0）。已经进入但被异常或取消打断的阶段
        // 仍会写值，并在 [CACHE_TIMING_INTERRUPTED] 里列名。
        //
        // 层级（每层的余项 = 父项 − 该层直接子项之和，跨层相加会重复计数）：
        //   第 1 层  total = 协调器入口 + 会话检查 + 业务锁等待 + write + unaccounted
        //   第 2 层  write = tx_enter + tx_body + tx_exit + write_other
        //   第 3 层  tx_body = body_rows + body_reproject + body_retire_versions
        //                    + gc_scope_total + gc_commits + body_metadata + body_other
        //   第 4 层  gc_scope_total = gc_contribution + gc_media_item + gc_user_state
        //                           + gc_image + gc_scope_other
        // ------------------------------------------------------------------

        /** 所有 `cache.timing.*` 键的前缀。 */
        const val CACHE_TIMING_PREFIX = "cache.timing."

        /**
         * [extras] 键：本次测量记录的**版本与覆盖范围标识**（如 `ct1`）。
         *
         * 记录里允许出现「这一层没插桩」的空缺（libraries/genres/people 路径不做第三层细分），
         * 消费方必须先看这个键才能判断缺键是「未插桩」还是「未进入」。
         */
        const val CACHE_TIMING_VERSION = "cache.timing.version"

        /**
         * [extras] 键：本次尝试实际走的**写入路径**（`items` / `libraries` / `genres` / `people` /
         * `membership`）。拒绝发生在写入之前时由调用方显式提供——不从「write 没执行」反推。
         */
        const val CACHE_TIMING_PATH = "cache.timing.path"

        /** [extras] 键：本次尝试的**调用级结果**，见 `completed` / `rejected_generation` / `rejected_session` / `failed` / `cancelled` 五个取值。 */
        const val CACHE_TIMING_OUTCOME = "cache.timing.outcome"

        /**
         * [CACHE_TIMING_OUTCOME] 值：`commitRefresh` 正常返回 `true`，写入路径正常结束。
         *
         * **不等于「数据库已提交」**：COMMIT 之后的 SQLDelight 通知与 afterCommit hook 仍可能抛异常，
         * 那会走 [CACHE_TIMING_OUTCOME_FAILED]。
         */
        const val CACHE_TIMING_OUTCOME_COMPLETED = "completed"

        /** [CACHE_TIMING_OUTCOME] 值：协调器 generation 校验拒绝，**未执行**提交回调。 */
        const val CACHE_TIMING_OUTCOME_REJECTED_GENERATION = "rejected_generation"

        /** [CACHE_TIMING_OUTCOME] 值：回调内会话身份检查拒绝，未进业务锁与写入。 */
        const val CACHE_TIMING_OUTCOME_REJECTED_SESSION = "rejected_session"

        /** [CACHE_TIMING_OUTCOME] 值：业务路径抛非取消异常。**不表示数据必然未提交**。 */
        const val CACHE_TIMING_OUTCOME_FAILED = "failed"

        /** [CACHE_TIMING_OUTCOME] 值：业务路径抛 `CancellationException`。**不表示数据必然未提交**。 */
        const val CACHE_TIMING_OUTCOME_CANCELLED = "cancelled"

        /** [extras] 键：本次测量实际覆盖到哪一层，取值见 `CACHE_TIMING_COVERAGE_*`。 */
        const val CACHE_TIMING_COVERAGE = "cache.timing.coverage"

        /** [CACHE_TIMING_COVERAGE] 值：未进入任何被插桩事务（拒绝或提交前失败），只有第一层。 */
        const val CACHE_TIMING_COVERAGE_NONE = "none"

        /** [CACHE_TIMING_COVERAGE] 值：第一、二层有值，第三层未插桩（libraries / genres / people）。 */
        const val CACHE_TIMING_COVERAGE_TX_ONLY = "tx_only"

        /** [CACHE_TIMING_COVERAGE] 值：items 路径的第一至四层全覆盖。 */
        const val CACHE_TIMING_COVERAGE_ITEMS_BODY = "items_body"

        /**
         * [CACHE_TIMING_COVERAGE] 值：membership 路径。第二层记的是**外层事务**，内层
         * `writeCachedItems` 的第三、四层归入该外层事务体；详情写入、对账、成员与水位更新留在 body_other。
         */
        const val CACHE_TIMING_COVERAGE_MEMBERSHIP_BODY = "membership_body"

        /**
         * [extras] 键：已进入但**被异常或取消打断**的阶段后缀列表（逗号分隔，如
         * `business_lock_wait,tx_exit`）。没有被打断的阶段时**不写这个键**。
         */
        const val CACHE_TIMING_INTERRUPTED = "cache.timing.interrupted"

        /**
         * [extras] 键：快照时仍打开、且**未能收尾**的阶段后缀列表（逗号分隔，如 `body_rows`）。
         *
         * 只有快照的终点读数失败才可能出现（CT.1a，ADR-0075 修订）：终点可用时这些阶段会收在同一
         * 终点上并进入 [CACHE_TIMING_INTERRUPTED]。名单里的阶段分两种：**此前完成过片段**的，阶段值
         * 里是**已完成部分的累计**（不是完整累计）；**只有未收尾片段**的，阶段值里根本没有该键。
         * 两种都不是 0，也不是「从未进入」。
         *
         * 门控（CT.1a.1 修订）：**父阶段自身或该层任一直接子项**在名单里时，该层余项不输出——按 0
         * 补齐缺失片段算出来的余项会冒充完整；父项在名单里时它的累计还可能来自上一轮，与子项不同源。
         *
         * 与 [CACHE_TIMING_INVALID_REASON] 并列的原因：后者只保留**首个**原因，`clock_error` 会
         * 顶掉遗留阶段名单，故未收尾信息必须单独成键。
         */
        const val CACHE_TIMING_LEFT_OPEN = "cache.timing.left_open"

        /**
         * [extras] 键：本次记录**不是**有效性能样本（`true`）。与 [CACHE_TIMING_INVALID_REASON] 并列写入。
         *
         * 出现即表示取时、记录或层级算术出了测量缺陷（负余项、阶段被重复打开等）。此时各阶段的原始
         * 值照常输出以便定位，但**不得**当作正常耗时数据参与统计，也不改变任何业务结果。
         */
        const val CACHE_TIMING_MEASUREMENT_INVALID = "cache.timing.measurement_invalid"

        /** [extras] 键：测量无效的原因（简短机器可读串，如 `negative_remainder:body_other`）。 */
        const val CACHE_TIMING_INVALID_REASON = "cache.timing.invalid_reason"

        /**
         * [extras] 键：被测函数抛出的异常类简单名（与 [CACHE_TIMING_OUTCOME] 的 `failed` / `cancelled`
         * 并列写入）。只记类名，不记消息、不记 payload，避免把凭据或媒体内容带进日志。
         */
        const val CACHE_TIMING_ERROR_KIND = "cache.timing.error_kind"

        /** [extras] 键：本次尝试**最后一个进入过的阶段**后缀，用于失败/取消时定位停在哪。 */
        const val CACHE_TIMING_LAST_PHASE = "cache.timing.last_phase"

        /**
         * [extras] 键：本次尝试累计调用 `writeCachedItems` 的次数。
         *
         * 存在的原因是条目规模字段可能跨多次调用累计：membership 路径先写详情再写条目，
         * 条目仍可能只写一次；一旦 >1，`items` 类规模字段就是**累计输入**而不是去重后的对象数。
         */
        const val CACHE_TIMING_ITEMS_WRITE_CALLS = "cache.timing.items_write_calls"

        // --- 第一层：一次提交尝试（父项 = total_ns） ---

        /**
         * [extras] 键：`commitRefresh` 入口到出口收尾的纳秒数。**已排除**新增汇总日志的格式化与发出。
         *
         * 边界**不等于**历史 `.12 → refresh.status` 区间：后者起点在取到服务器数据前后、终点在终态日志，
         * 都不是本键的起止点，两者不可不加说明地直接比较。
         */
        const val CACHE_TIMING_TOTAL_NS = "cache.timing.total_ns"

        /**
         * [extras] 键：调用协调器 `commitIfCurrent` 前到回调开始的纳秒数；回调未被调用时，到该调用拒绝返回。
         *
         * **不是纯 mutex 等待**：其中还含 generation 校验、拒绝观测等入口逻辑；回调之后的协调器退出
         * 与解锁落在 [CACHE_TIMING_UNACCOUNTED_NS]。
         */
        const val CACHE_TIMING_COORDINATOR_ENTER_NS = "cache.timing.coordinator_enter_ns"

        /** [extras] 键：回调内会话读取与身份比较的纳秒数。拒绝时紧随其后的拒绝日志不计入本键。 */
        const val CACHE_TIMING_SESSION_CHECK_NS = "cache.timing.session_check_ns"

        /**
         * [extras] 键：开始等待 `cacheWriteMutex` 到获得锁（或等待被取消/失败）的纳秒数。
         *
         * 未进入（协调器或会话检查拒绝）时不写这个键。**偏大只能说明本次尝试等了多久**——竞争这把锁的
         * 还有不经 `commitRefresh` 的写入者，本记录无法推断是哪一方挡住了它。
         */
        const val CACHE_TIMING_BUSINESS_LOCK_WAIT_NS = "cache.timing.business_lock_wait_ns"

        /** [extras] 键：锁内执行 write 到其返回或抛异常的纳秒数。未进入时不写。 */
        const val CACHE_TIMING_WRITE_NS = "cache.timing.write_ns"

        /** [extras] 键：[CACHE_TIMING_TOTAL_NS] 减去第一层已测直接子项之和的余项。表示未细分的时间，不代表 CPU 工作。 */
        const val CACHE_TIMING_UNACCOUNTED_NS = "cache.timing.unaccounted_ns"

        // --- 第二层：write 的事务分解（父项 = write_ns） ---

        /**
         * [extras] 键：调用最外层 `cache.transaction` 到事务 lambda 开始的纳秒数；进入失败时到失败返回。
         *
         * **复合区间**：含连接取得或创建、前置检查、驱动写锁等待、`BEGIN` 与事务包装开销，本单不拆开，
         * 因此**不等于**驱动写锁等待。
         */
        const val CACHE_TIMING_TX_ENTER_NS = "cache.timing.tx_enter_ns"

        /** [extras] 键：事务 lambda 开始到退出的纳秒数，**含异常退出**。 */
        const val CACHE_TIMING_TX_BODY_NS = "cache.timing.tx_body_ns"

        /**
         * [extras] 键：事务 lambda 退出到 `transaction` 返回或抛异常的纳秒数。
         *
         * **复合区间**：成功路径含 `COMMIT`，失败路径含回滚或提交失败清理，此外还有连接清理、释放驱动
         * 锁、SQLDelight 通知与 afterCommit hook、事务包装收尾。**不等于纯 COMMIT**——SQLDelight 2.0.2
         * 的顺序是先 `notifyListeners` 再执行 afterCommit hook，用 afterCommit 切不出纯提交边界。
         */
        const val CACHE_TIMING_TX_EXIT_NS = "cache.timing.tx_exit_ns"

        /** [extras] 键：[CACHE_TIMING_WRITE_NS] 减去第二层已测直接子项之和的余项。 */
        const val CACHE_TIMING_WRITE_OTHER_NS = "cache.timing.write_other_ns"

        // --- 第三层：items 路径的事务体（父项 = tx_body_ns；libraries/genres/people 不插桩第三层） ---

        /** [extras] 键：事务体内「已有集合查询 + 退役判断 + 逐条写入及相关内存处理」的纳秒数。含 SQL、映射与内存计算，不是纯 SQL。 */
        const val CACHE_TIMING_BODY_ROWS_NS = "cache.timing.body_rows_ns"

        /** [extras] 键：`reprojectMediaRoots` 的纳秒数。 */
        const val CACHE_TIMING_BODY_REPROJECT_NS = "cache.timing.body_reproject_ns"

        /**
         * [extras] 键：`retireOlderQueryVersions` 整体的纳秒数。
         *
         * 它内部那次 `deleteUnreferencedCommits()` 属于本键，**不**计进 [CACHE_TIMING_GC_COMMITS_NS]。
         */
        const val CACHE_TIMING_BODY_RETIRE_VERSIONS_NS = "cache.timing.body_retire_versions_ns"

        /** [extras] 键：`deleteUnreferencedMediaItemsAndImages` 整体的纳秒数（第四层的父项）。 */
        const val CACHE_TIMING_GC_SCOPE_TOTAL_NS = "cache.timing.gc_scope_total_ns"

        /** [extras] 键：事务体内那次全局 `deleteUnreferencedCommits()` 的纳秒数。 */
        const val CACHE_TIMING_GC_COMMITS_NS = "cache.timing.gc_commits_ns"

        /** [extras] 键：事务体内 `cacheMetadataQueries.upsert` 的纳秒数。 */
        const val CACHE_TIMING_BODY_METADATA_NS = "cache.timing.body_metadata_ns"

        /** [extras] 键：[CACHE_TIMING_TX_BODY_NS] 减去第三层已测直接子项之和的余项。membership 的详情写入与对账落在这里。 */
        const val CACHE_TIMING_BODY_OTHER_NS = "cache.timing.body_other_ns"

        // --- 第四层：作用域 GC（父项 = gc_scope_total_ns） ---

        /** [extras] 键：作用域 GC 中按条目贡献表删除的纳秒数。 */
        const val CACHE_TIMING_GC_CONTRIBUTION_NS = "cache.timing.gc_contribution_ns"

        /** [extras] 键：作用域 GC 中按条目聚合表删除的纳秒数。 */
        const val CACHE_TIMING_GC_MEDIA_ITEM_NS = "cache.timing.gc_media_item_ns"

        /** [extras] 键：作用域 GC 中按用户状态表删除的纳秒数。 */
        const val CACHE_TIMING_GC_USER_STATE_NS = "cache.timing.gc_user_state_ns"

        /** [extras] 键：作用域 GC 中按图片表删除的纳秒数。 */
        const val CACHE_TIMING_GC_IMAGE_NS = "cache.timing.gc_image_ns"

        /** [extras] 键：`gc_scope_total_ns` 减去四项 GC 之和的余项（含既有 GC 日志与调用包装）。 */
        const val CACHE_TIMING_GC_SCOPE_OTHER_NS = "cache.timing.gc_scope_other_ns"

        // --- 数据规模（只记已有内存值；集合尚未计算到就不写键） ---

        /** [extras] 键：本次写入的输入条目数。**不是 SQL 受影响行数**；多次调用时是累计输入。 */
        const val CACHE_TIMING_ITEMS_SIZE = "cache.timing.items_size"

        /** [extras] 键：`replaceSnapshot` 为真时该来源的既有条目 id 数。非快照替换路径不计算该集合，故不写键。 */
        const val CACHE_TIMING_PREVIOUS_MEDIA_IDS_SIZE = "cache.timing.previous_media_ids_size"

        /** [extras] 键：本次判定退休的条目 id 数（输出集合，恒为已计算值）。 */
        const val CACHE_TIMING_RETIRED_MEDIA_IDS_SIZE = "cache.timing.retired_media_ids_size"

        /** [extras] 键：详情 blob 保护的条目 id 数。 */
        const val CACHE_TIMING_DETAIL_PROTECTED_MEDIA_IDS_SIZE = "cache.timing.detail_protected_media_ids_size"

        /** [extras] 键：本机声明拥有的条目 id 数。 */
        const val CACHE_TIMING_LOCALLY_OWNED_MEDIA_IDS_SIZE = "cache.timing.locally_owned_media_ids_size"

        /** [extras] 键：libraries 路径本次写入的库条目数。 */
        const val CACHE_TIMING_LIBRARIES_SIZE = "cache.timing.libraries_size"

        /** [extras] 键：genres 路径本次写入的题材条目数。 */
        const val CACHE_TIMING_GENRES_SIZE = "cache.timing.genres_size"

        /** [extras] 键：people 路径本次写入的人物条目数。 */
        const val CACHE_TIMING_PEOPLE_SIZE = "cache.timing.people_size"

        // ------------------------------------------------------------------
        // cache.participation.*：一次**协调器参与**（一次 `execute` 调用）的外围耗时（CT.1b，ADR-0075）。
        //
        // 计量单位与 `cache.timing.*` **不同**：那边是一次 `commitRefresh`（提交尝试），这边是一次
        // `CacheInFlightCoordinator.execute`（参与）。两者起止都不同，**不能相减或互相替代**，
        // 也没有跨记录的配对表。同一参与里可以一次提交都没有（并入他人、回源失败、登记中被取消）。
        //
        // 同样独立于查看器状态：不写 [EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] /
        // [EXTRA_CACHE_COMMIT] / [EXTRA_CACHE_COMMIT_REJECTION]，不伪造 requestId。
        // 计量单位统一为纳秒整数（`_ns` 结尾）；缺省语义统一为**未进入就不写这个键**（不是 0）。
        //
        // 层级（每层子项之和 = 父项，仅对结构完整且有效的记录成立）：
        //   第 1 层  total = before_produce + produce + after_produce
        //   第 2 层  produce = pre_commit + commit + post_commit
        // ------------------------------------------------------------------

        /** 所有 `cache.participation.*` 键的前缀。 */
        const val CACHE_PARTICIPATION_PREFIX = "cache.participation."

        /**
         * [extras] 键：本参与记录的版本（当前 `cp1`）。消费方据此判断字段语义。
         */
        const val CACHE_PARTICIPATION_VERSION = "cache.participation.version"

        /**
         * [extras] 键：本参与发生的调用点，取值为 `genres_observe` / `resource_observe` / `load` /
         * `membership`。**不是**业务操作名，也不新增操作身份。
         */
        const val CACHE_PARTICIPATION_SITE = "cache.participation.site"

        /**
         * [extras] 键：本次是否**实际进入过** produce（`true` / `false`，每次参与都写）。
         *
         * 与时钟是否读取成功无关。**`false` 不等于 joined**：也可能在登记前/登记中取消，
         * 或接收其他生产者的异常。
         */
        const val CACHE_PARTICIPATION_PRODUCED = "cache.participation.produced"

        /** [extras] 键：本次实际进入 produce 的次数。>1 表示测量无效（`produce_reentered`）。 */
        const val CACHE_PARTICIPATION_PRODUCE_CALLS = "cache.participation.produce_calls"

        /**
         * [extras] 键：produce 内是否进入过 `commitRefresh`。**仅 `produced=true` 时输出**。
         */
        const val CACHE_PARTICIPATION_COMMIT_ENTERED = "cache.participation.commit_entered"

        /** [extras] 键：本次进入 `commitRefresh` 的次数。仅 `produced=true` 时输出；>1 记 `commit_reentered`。 */
        const val CACHE_PARTICIPATION_COMMIT_CALLS = "cache.participation.commit_calls"

        /** [extras] 键：**execute 的出口形态**，取值见 [CACHE_PARTICIPATION_OUTCOME_RETURNED] 等。 */
        const val CACHE_PARTICIPATION_OUTCOME = "cache.participation.outcome"

        /** [CACHE_PARTICIPATION_OUTCOME] 值：execute 正常返回了 `DomainResult`。 */
        const val CACHE_PARTICIPATION_OUTCOME_RETURNED = "returned"

        /** [CACHE_PARTICIPATION_OUTCOME] 值：execute 抛出非 `CancellationException`。 */
        const val CACHE_PARTICIPATION_OUTCOME_FAILED = "failed"

        /** [CACHE_PARTICIPATION_OUTCOME] 值：execute 抛出 `CancellationException`。 */
        const val CACHE_PARTICIPATION_OUTCOME_CANCELLED = "cancelled"

        /**
         * [extras] 键：按 execute 实际返回的 `DomainResult` 分类的业务结果，取值
         * [CACHE_PARTICIPATION_RESULT_SUCCESS] / [CACHE_PARTICIPATION_RESULT_FAILURE]。
         *
         * **仅 outcome=`returned` 时输出**。它是**调用级**结果，不等于物理提交结果，
         * 也不等于「数据已成功落库」。
         */
        const val CACHE_PARTICIPATION_RESULT = "cache.participation.result"

        /** [CACHE_PARTICIPATION_RESULT] 值：execute 返回 `DomainResult.Success`。 */
        const val CACHE_PARTICIPATION_RESULT_SUCCESS = "success"

        /** [CACHE_PARTICIPATION_RESULT] 值：execute 返回 `DomainResult.Failure`。 */
        const val CACHE_PARTICIPATION_RESULT_FAILURE = "failure"

        /** [extras] 键：execute 抛出的异常类简单名（只记类名，不记消息或 payload）。 */
        const val CACHE_PARTICIPATION_ERROR_KIND = "cache.participation.error_kind"

        /**
         * [extras] 键：t3 − t0 的纳秒数——**整次参与**的耗时。
         *
         * t0 在调用 `execute` 之前、t3 在它返回或抛出之后；汇总的格式化与发出**不计入**。
         * t0 或 t3 读数失败时**不写这个键**（不是 0，也不用旧值伪造）。
         */
        const val CACHE_PARTICIPATION_TOTAL_NS = "cache.participation.total_ns"

        /**
         * [extras] 键：t1 − t0 的纳秒数——调用 `execute` 到**实际进入 produce**。
         *
         * **复合区间，不是纯锁等待**：含登记（`registryMutex` 与该 identity 的 `state.mutex`）、
         * 角色判定、搭车等待、被顶替后重新竞争、以及调度恢复。未进入 produce 或重复进入 produce 时不写。
         */
        const val CACHE_PARTICIPATION_BEFORE_PRODUCE_NS = "cache.participation.before_produce_ns"

        /** [extras] 键：t2 − t1 的纳秒数——produce 体自身的耗时（含其内部的回源网络）。 */
        const val CACHE_PARTICIPATION_PRODUCE_NS = "cache.participation.produce_ns"

        /**
         * [extras] 键：t3 − t2 的纳秒数——produce 退出到 `execute` 返回或抛出。
         *
         * **复合区间，不是纯锁等待**：含结果发布、参与计数变化与 state 移除（可移除时还要
         * `registryMutex`）、以及调度恢复。未进入或重复进入 produce 时不写。
         */
        const val CACHE_PARTICIPATION_AFTER_PRODUCE_NS = "cache.participation.after_produce_ns"

        /**
         * [extras] 键：c1 − t1 的纳秒数——produce 内、`commitRefresh` 之前的工作。
         *
         * 普通刷新的这段可能包含回源网络；**membership 的网络在 t0 之前**，不在本键之内。
         */
        const val CACHE_PARTICIPATION_PRE_COMMIT_NS = "cache.participation.pre_commit_ns"

        /**
         * [extras] 键：c2 − c1 的纳秒数——**整个 `commitRefresh` 调用**，含既有 `.12` 面包屑与
         * CT.1 汇总日志的格式化与发出开销。
         *
         * 与 `cache.timing.total_ns` **起止不同**（后者起点是 `commitRefresh` 函数入口、终点在快照取样那一刻），
         * 两者不可相减，也不可互相替代。
         */
        const val CACHE_PARTICIPATION_COMMIT_NS = "cache.participation.commit_ns"

        /** [extras] 键：t2 − c2 的纳秒数——`commitRefresh` 退出到 produce 退出。端点可得时测得值**可以为 0**。 */
        const val CACHE_PARTICIPATION_POST_COMMIT_NS = "cache.participation.post_commit_ns"

        /**
         * [extras] 键：因**异常或取消**退出、且两个端点都可用而被计入的区间后缀列表（逗号分隔）。
         *
         * 只可能是 `produce_ns` / `commit_ns`。`DomainResult.Failure` 是正常返回，不进这里；
         * execute 的后续清理失败也**不会倒推**已经正常结束的区间被中断。端点缺失时不虚构中断耗时。
         */
        const val CACHE_PARTICIPATION_INTERRUPTED = "cache.participation.interrupted"

        /**
         * [extras] 键：本记录**不是**有效样本（`true`），与 [CACHE_PARTICIPATION_INVALID_REASON] 并列。
         *
         * 出现的三种原因：取时失败（`clock_error:*`）、重复进入（`produce_reentered` /
         * `commit_reentered`）、区间为负（`negative_interval:*`）。此时已测得的值照常输出以便定位，
         * 但不得当作正常耗时样本，也不改变任何业务结果。
         */
        const val CACHE_PARTICIPATION_MEASUREMENT_INVALID = "cache.participation.measurement_invalid"

        /** [extras] 键：无效原因（只保留**首个**原因，如 `clock_error:IllegalStateException`）。 */
        const val CACHE_PARTICIPATION_INVALID_REASON = "cache.participation.invalid_reason"

        /**
         * [extras] 键：**已到达但读数缺失**的边界名单（稳定顺序 `t0,t1,c1,c2,t2,t3`）。
         *
         * 与 `invalid_reason` 并列的原因：后者只保留首个原因，`produce_reentered` 等会顶掉它。
         * **从未进入**的边界（如未进入提交时的 c1/c2）不在这里——那是没到达，不是读数缺失。
         */
        const val CACHE_PARTICIPATION_MISSING_BOUNDARIES = "cache.participation.missing_boundaries"

        /**
         * [extras] 键：本参与对象自己的取时次数（含失败的尝试）。
         *
         * 正常值为 2（未进入 produce）/ 4（produce 一次、无提交）/ 6（produce 一次、提交一次）。
         * 该计数只统计本参与对象，不含 CT.1 的取时。它用于估算测量自身开销的量级，
         * **不是**「测量零开销」的证明。
         */
        const val CACHE_PARTICIPATION_CLOCK_READS = "cache.participation.clock_reads"

        // ------------------------------------------------------------------
        // cache.write_lock.*：一次**业务写锁尝试**（一次实际尝试获取
        // `CachingMediaRepository.cacheWriteMutex`）的等待 / 锁内 / 退出观测（CT.4，ADR-0075）。
        //
        // 计量单位与另两个命名空间**都不同**：`cache.timing.*` 是一次 `commitRefresh`（提交尝试），
        // `cache.participation.*` 是一次 `CacheInFlightCoordinator.execute`（参与），
        // 这边是**一次锁尝试**。三者起止不同，不能相减、不能互相替代，也没有跨记录的配对表。
        //
        // 只覆盖经 `cacheWriteMutex` 的四处仓储写入（commit_refresh / item_library_attribution /
        // media_detail / person_detail）。**驱动旁路写入**（`PendingOperationStore` 入队等不经该锁的
        // 写入）不产生本命名空间的记录——那是覆盖盲区，不是「等于 0」。
        //
        // 同样独立于查看器状态：不写 [EXTRA_REFRESH_STATUS] / [EXTRA_CACHE_RESULT] /
        // [EXTRA_CACHE_COMMIT] / [EXTRA_CACHE_COMMIT_REJECTION]，不伪造 requestId。
        // 计量单位统一为纳秒整数（`_ns` 结尾）；缺省语义统一为**未进入/未到达就不写这个键**（不是 0）。
        //
        // 层级（总项 = 三个子项之和，仅对结构完整且有效的记录成立）：
        //   total_ns = wait_ns + body_ns + call_tail_ns
        // 未进入锁内时不输出任何子项——等锁被取消时没有 body_enter，不得伪造一个。
        //
        // 另有四个**边界坐标**键（wait_start_ns / body_enter_ns / body_exit_ns / lock_call_end_ns，
        // CT.4.1）：区间是同一份读数相减，坐标是那份读数本身，缺了它不同尝试就没有共同时间轴位置。
        // 键数合计 21（17 + 4）。
        // ------------------------------------------------------------------

        /** 所有 `cache.write_lock.*` 键的前缀。 */
        const val CACHE_WRITE_LOCK_PREFIX = "cache.write_lock."

        /**
         * [extras] 键：本锁尝试记录的版本（当前 `cwl1`）。消费方据此判断字段语义。
         *
         * `cwl1` 在 2026-09-29 验收前补入四个边界坐标键（CT.4.1）：契约是**扩展**而非改写——四个边界、
         * 三个区间、未进入不伪造、缺失不补 0 的语义一律不变。版本号不变，因为 `cwl1` 尚无真机样本、
         * 未被任何消费方按旧字段集实现。
         */
        const val CACHE_WRITE_LOCK_VERSION = "cache.write_lock.version"

        /**
         * [extras] 键：**仓储/锁实例标识**。每个 [CachingMediaRepository] 实例的 `cacheWriteMutex`
         * 各有一个标识，故不同实例的记录即使同分类也不会被误并成同一把锁。
         *
         * 该标识只描述「哪把锁」，**不**标识请求、操作或用户。
         */
        const val CACHE_WRITE_LOCK_LOCK_ID = "cache.write_lock.lock_id"

        /**
         * [extras] 键：**本次尝试标识**。同一次锁尝试的四个边界共用它；同一把锁上并发或先后发生的
         * 两次尝试取值不同，故不靠日志相邻关系或共享「当前请求」推断归属。
         */
        const val CACHE_WRITE_LOCK_ATTEMPT_ID = "cache.write_lock.attempt_id"

        /**
         * [extras] 键：固定的操作分类，取值为 `commit_refresh` / `item_library_attribution` /
         * `media_detail` / `person_detail`（四个接入点各一）。**不是**业务操作名。
         */
        const val CACHE_WRITE_LOCK_OPERATION = "cache.write_lock.op"

        /** [CACHE_WRITE_LOCK_OPERATION] 值：`commitRefreshBody` 内的提交写入。 */
        const val CACHE_WRITE_LOCK_OP_COMMIT_REFRESH = "commit_refresh"

        /** [CACHE_WRITE_LOCK_OPERATION] 值：`cacheItemLibraryAttribution` 的归属写入。 */
        const val CACHE_WRITE_LOCK_OP_ITEM_LIBRARY_ATTRIBUTION = "item_library_attribution"

        /** [CACHE_WRITE_LOCK_OPERATION] 值：`writeCachedDetail` 的详情写入。 */
        const val CACHE_WRITE_LOCK_OP_MEDIA_DETAIL = "media_detail"

        /** [CACHE_WRITE_LOCK_OPERATION] 值：`writeCachedPersonDetail` 的人物详情写入。 */
        const val CACHE_WRITE_LOCK_OP_PERSON_DETAIL = "person_detail"

        /**
         * [extras] 键：`commit_refresh` 附带已有的写入路径分类（`items` / `libraries` / `genres` /
         * `people` / `membership`，即 [CommitWritePath] 的取值）。
         *
         * **仅 `commit_refresh` 输出**：另外三个接入点没有这条既有分类，不为此新造一个。
         */
        const val CACHE_WRITE_LOCK_PATH = "cache.write_lock.path"

        /**
         * [extras] 键：本次尝试**是否实际进入锁内**（`true` / `false`，每次尝试都写）。
         *
         * 由「是否执行到原 `withLock` lambda」决定，与时钟是否读取成功无关：等锁时被取消或失败
         * 一律为 `false`，且此时**不写** `wait_ns` / `body_ns` / `call_tail_ns`。
         */
        const val CACHE_WRITE_LOCK_ENTERED = "cache.write_lock.entered"

        /**
         * [extras] 键：**锁作用域如何结束**，取值见 [CACHE_WRITE_LOCK_OUTCOME_RETURNED] 等。
         *
         * 它只描述原 `withLock` 调用自身的出口形态，**不冒充**数据库物理提交成功、也不冒充业务结果：
         * 锁内业务块的会话拒绝（详情写入的 `Rejected`）是正常返回，仍记 `returned`。
         */
        const val CACHE_WRITE_LOCK_OUTCOME = "cache.write_lock.outcome"

        /** [CACHE_WRITE_LOCK_OUTCOME] 值：原 `withLock` 调用正常返回。 */
        const val CACHE_WRITE_LOCK_OUTCOME_RETURNED = "returned"

        /** [CACHE_WRITE_LOCK_OUTCOME] 值：原 `withLock` 调用抛非取消异常。**不表示写入未发生**。 */
        const val CACHE_WRITE_LOCK_OUTCOME_FAILED = "failed"

        /** [CACHE_WRITE_LOCK_OUTCOME] 值：原 `withLock` 调用抛 `CancellationException`。 */
        const val CACHE_WRITE_LOCK_OUTCOME_CANCELLED = "cancelled"

        /** [extras] 键：原 `withLock` 调用抛出的异常类简单名（只记类名，不记消息或 payload）。 */
        const val CACHE_WRITE_LOCK_ERROR_KIND = "cache.write_lock.error_kind"

        // ------------------------------------------------------------------
        // 四个**边界坐标**（CT.4.1，2026-09-29 验收前补正）。与下面四个区间键**同源**：区间是同一份
        // 读数相减，坐标是那份读数本身。缺了坐标，不同尝试之间只有「各自多久」，没有共同时间轴位置
        // ——同一把锁上的两次尝试无法核对重叠关系（例如 B 的等待是否落在 A 的锁内工作区间里）。
        //
        // 读数的基准与可比性（必须与值一起读）：
        // - 四者取自**同一个单调时间源**，是同一基准上的坐标，**不是** epoch / 日期时间；
        // - 同一锁实例（同一 `lock_id`）内的记录可比较；**不宣称**可跨进程比较；
        // - **不为每次尝试归零**：每条记录保留它自己那次取时的原值，故跨记录可直接比大小；
        // - **不是**日志时间、快照时间或发送时间。`lock_call_end` 之后才构建与发送日志（`commit_refresh`
        //   还要退出协调器回调），用发送时刻倒推端点会把 IO 与调度延迟算进锁尝试。
        //
        // 缺省语义与区间一致：**未到达**的边界不写（如等锁取消时的 body_enter/body_exit），
        // **已到达但取时失败**的边界也不写，只留 [CACHE_WRITE_LOCK_MISSING_BOUNDARIES] 与
        // [CACHE_WRITE_LOCK_INVALID_REASON] 说明；不补 0、不沿用旧值、不编造端点。
        //
        // 能做与不能做：有了坐标可以核对**同一把锁**上两次尝试的区间是否重叠（谁在等、谁在持有）。
        // **不能**仅据此判断持锁者内部是 SQL、驱动写锁等待还是调度造成的——坐标只给位置，不给归因。
        // ------------------------------------------------------------------

        /**
         * [extras] 键：`wait_start` 边界的坐标——进入原锁获取动作**之前**那次取时的原值（纳秒）。
         *
         * 等锁被取消/失败时它仍可得（那次取时发生过），故它常与 [CACHE_WRITE_LOCK_LOCK_CALL_END_NS]
         * 一起出现而没有锁内坐标。
         */
        const val CACHE_WRITE_LOCK_WAIT_START_NS = "cache.write_lock.wait_start_ns"

        /**
         * [extras] 键：`body_enter` 边界的坐标——原 `withLock` lambda 开始时的读数（纳秒）。
         *
         * **未进入锁内时不写**：为没进过锁的尝试编一个起点，就是把「没进过锁」写成「进过锁且很快」。
         */
        const val CACHE_WRITE_LOCK_BODY_ENTER_NS = "cache.write_lock.body_enter_ns"

        /** [extras] 键：`body_exit` 边界的坐标——原锁内业务块结束或异常退出时的读数（纳秒）。 */
        const val CACHE_WRITE_LOCK_BODY_EXIT_NS = "cache.write_lock.body_exit_ns"

        /**
         * [extras] 键：`lock_call_end` 边界的坐标——原 `withLock` 调用返回或抛出**之后**的读数（纳秒）。
         *
         * **不是精确的底层解锁时刻**，只是「调用已经返回/抛出」那一刻的读数；同锁实例内可用它比较
         * 两次尝试的先后，但**不得**读作解锁发生的物理时刻。
         */
        const val CACHE_WRITE_LOCK_LOCK_CALL_END_NS = "cache.write_lock.lock_call_end_ns"

        /**
         * [extras] 键：`lock_call_end − wait_start` 的纳秒数——**整次锁尝试**。
         *
         * `wait_start` 在进入原锁获取动作之前、`lock_call_end` 在它返回或抛出之后。未进入锁内时
         * 它仍然可得（即「等待到取消/失败」的时长），此时不输出任何子区间。
         */
        const val CACHE_WRITE_LOCK_TOTAL_NS = "cache.write_lock.total_ns"

        /**
         * [extras] 键：`body_enter − wait_start` 的纳秒数——**获取锁前区间**。
         *
         * 未进入锁内（等锁被取消 / 等锁失败）或任一端点读数缺失时不写。
         */
        const val CACHE_WRITE_LOCK_WAIT_NS = "cache.write_lock.wait_ns"

        /**
         * [extras] 键：`body_exit − body_enter` 的纳秒数——**观测到的锁内工作区间**。
         *
         * **不是**纯 SQL、纯 CPU 或完整物理持锁时间：锁内还含会话校验、事务边界、驱动排队、
         * 通知与 GC 等；它只是「进入 lambda 到退出 lambda」这一段。等锁被取消时不写。
         */
        const val CACHE_WRITE_LOCK_BODY_NS = "cache.write_lock.body_ns"

        /**
         * [extras] 键：`lock_call_end − body_exit` 的纳秒数——锁内业务退出到原 `withLock` 调用
         * 返回或抛出。
         *
         * **`lock_call_end` 不是精确的底层解锁时刻**，故本键含解锁本身、`withLock` 的返回与调度恢复，
         * 不得读作「解锁耗时」，也不得与 `body_ns` 相加后称作物理持锁时间。
         */
        const val CACHE_WRITE_LOCK_CALL_TAIL_NS = "cache.write_lock.call_tail_ns"

        /**
         * [extras] 键：因**异常或取消**退出、且两个端点都可用而被计入的区间后缀列表（逗号分隔）。
         *
         * 只可能是 `body_ns`。等锁被取消不进这里——那时没有 `body_enter`，为它虚构中断耗时是伪造。
         */
        const val CACHE_WRITE_LOCK_INTERRUPTED = "cache.write_lock.interrupted"

        /**
         * [extras] 键：本记录**不是**有效样本（`true`），与 [CACHE_WRITE_LOCK_INVALID_REASON] 并列。
         *
         * 出现的三种原因：取时失败（`clock_error:*`）、边界重复观测（`*_reentered`）、区间为负
         * （`negative_interval:*`）。此时已测得的值照常输出以便定位，但不得当作正常耗时样本，
         * 也不改变任何业务结果。
         */
        const val CACHE_WRITE_LOCK_MEASUREMENT_INVALID = "cache.write_lock.measurement_invalid"

        /** [extras] 键：无效原因（只保留**首个**原因，如 `clock_error:IllegalStateException`）。 */
        const val CACHE_WRITE_LOCK_INVALID_REASON = "cache.write_lock.invalid_reason"

        /**
         * [extras] 键：**已到达但读数缺失**的边界名单（稳定顺序 `wait_start,body_enter,body_exit,lock_call_end`）。
         *
         * **从未到达**的边界（如未进入锁内时的 body_enter/body_exit）不在这里——那是没到达，
         * 不是读数缺失。
         */
        const val CACHE_WRITE_LOCK_MISSING_BOUNDARIES = "cache.write_lock.missing_boundaries"

        /**
         * [extras] 键：本次尝试自己的取时次数（含失败的尝试）。
         *
         * 正常值为 4（四个边界各一次）。该计数只统计本记录，不含 CT.1 / CT.1b 的取时。
         * 它用于估算测量自身开销的量级，**不是**「测量零开销」的证明。
         */
        const val CACHE_WRITE_LOCK_CLOCK_READS = "cache.write_lock.clock_reads"

        // --- Structured info-log extras for settings, server lifecycle, navigation, and diagnostics ---

        /** [extras] key: stable setting identifier updated by the user. */
        const val EXTRA_SETTING_KEY = "setting.key"

        /** [extras] key: sanitized, non-sensitive setting value or summary. */
        const val EXTRA_SETTING_VALUE = "setting.value"

        /** [extras] key: stable server identifier for server lifecycle events. */
        const val EXTRA_SERVER_ID = "server.id"

        /** [extras] key: scheme + host[:port] sanitized server endpoint (never userinfo, path, or query). */
        const val EXTRA_SERVER_HOST = "server.host"

        /** [extras] key: source route simple name for navigation transitions. */
        const val EXTRA_NAV_FROM = "nav.from"

        /** [extras] key: destination route simple name for navigation transitions. */
        const val EXTRA_NAV_TO = "nav.to"

        /** [extras] key: navigation transition kind (Replace, TabSwitch, Push, Pop, None). */
        const val EXTRA_NAV_TRANSITION = "nav.transition"

        /** [extras] key: active top-level navigation tab name. */
        const val EXTRA_NAV_TAB = "nav.tab"

        /** [extras] key: diagnostic action outcome (e.g. saved, shared, failed). */
        const val EXTRA_DIAGNOSTIC_OUTCOME = "diagnostic.outcome"
    }
}
