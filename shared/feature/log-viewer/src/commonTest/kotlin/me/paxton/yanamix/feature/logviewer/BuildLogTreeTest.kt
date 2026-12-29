package me.paxton.yanamix.feature.logviewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel

class BuildLogTreeTest {

    @Test
    fun standaloneEntriesWithIdenticalContentHaveDistinctKeys() {
        val first = LogEntry(
            timestamp = 1_000L,
            level = LogLevel.Warning,
            tag = "Cache",
            message = "相同内容",
            sequence = 1L,
        )
        val second = first.copy(sequence = 2L)

        val keys = buildLogTree(listOf(first, second))
            .map(::logNodeKey)

        assertEquals(2, keys.toSet().size, "独立日志事件即使内容完全相同也必须拥有不同 key")
    }

    @Test
    fun operationExtractsServerNameFromExtras() {
        // 业务日志带服务器名 extras（数据源层 embyLogContext 注入），操作节点应提取出来供折叠态展示。
        val logs = listOf(
            businessLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                serverName = "家庭影院",
            ),
        )

        val nodes = buildLogTree(logs)

        val operation = assertSingleOperation(nodes)
        assertEquals("家庭影院", operation.serverName)
    }

    @Test
    fun operationTakesLatestHttpStatusAsFinalStatus() {
        // 同一操作内多跳请求：finalHttpStatus 取时间最晚那条（重定向 307 在前、最终 200 在后）。
        val logs = listOf(
            httpLog(timestamp = 3_000L, status = "200"),
            httpLog(timestamp = 2_000L, status = "307"),
            businessLog(timestamp = 1_000L, operation = "浏览媒体内容", serverName = "家庭影院"),
        )

        val nodes = buildLogTree(logs)

        val operation = assertSingleOperation(nodes)
        assertEquals("200", operation.finalHttpStatus)
    }

    @Test
    fun operationWithoutNetworkRequestHasNullFinalStatus() {
        // 纯业务操作（无任何带状态码的条目）：finalHttpStatus 为 null，折叠态不显示 HTTP 标签。
        val logs = listOf(
            businessLog(timestamp = 1_000L, operation = "解析媒体库ID", serverName = null),
        )

        val nodes = buildLogTree(logs)

        val operation = assertSingleOperation(nodes)
        assertNull(operation.finalHttpStatus)
        assertNull(operation.serverName)
    }

    @Test
    fun danmakuLogsWithTraceGroupIntoOperationWithRequestChild() {
        // 弹幕接入 trace 后：一次弹幕操作的业务日志（同 traceId、无 requestId）与其 HTTP 日志
        // （同 traceId + requestId）应聚为一个操作节点，HTTP 聚成一个请求子节点，不再平铺裸 HTTP。
        val logs = listOf(
            LogEntry(
                timestamp = 2_000L,
                level = LogLevel.Verbose,
                tag = "DandanplayClient",
                message = "GET https://api.dandanplay.net/api/v2/search/anime → 200",
                context = LogContext(
                    extras = mapOf(LogContext.EXTRA_HTTP_STATUS to "200"),
                ),
                traceId = "danmaku-trace-1",
                requestId = "danmaku-req-1",
            ),
            LogEntry(
                timestamp = 1_000L,
                level = LogLevel.Info,
                tag = "DanmakuUseCase",
                message = "源=弹弹play 命中",
                context = LogContext(domain = LogDomain.Danmaku, operation = "自动匹配弹幕"),
                traceId = "danmaku-trace-1",
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals("200", operation.finalHttpStatus)
        assertNull(operation.serverName)
        // 一条业务日志 + 一个请求子节点。
        assertEquals(2, operation.children.size)
        assertEquals(1, operation.children.count { it is OperationChild.Request })
    }

    @Test
    fun staleHitWithoutRefreshSuccessStaysStale() {
        // 陈旧命中、后台刷新尚未成功：cacheResult 保持 HIT_STALE，折叠态显示「陈旧缓存·刷新中」。
        val logs = listOf(
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_HIT_STALE, operation.cacheResult)
    }

    @Test
    fun staleHitWithRefreshSuccessBecomesRefreshed() {
        // 陈旧命中 + 后台刷新成功（refresh.status=success）：cacheResult 合成为 REFRESHED，
        // 折叠态标签从「陈旧缓存·刷新中」切换为「缓存已刷新」（而非直接消失）。
        val logs = listOf(
            LogEntry(
                timestamp = 2_000L,
                level = LogLevel.Debug,
                tag = "CachingMediaRepository",
                message = "后台刷新成功，缓存已更新: 获取继续观看",
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_SUCCESS),
                ),
                traceId = "trace-1",
            ),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_REFRESHED, operation.cacheResult)
    }

    @Test
    fun commitBreadcrumbWithCacheClassificationDoesNotChangeGroupingOrLabels() {
        // R3 回归（DB.3）：`.12` 提交阶段记录转正后多了 cache.identity / kind / intent 三个 extras。
        // 这三个键**不参与**查看器的任何派生——不是分组键、不是标签来源、不是终态判据。本用例给同一组
        // 样本分别在有/无这三个 extras 两种形态下建树，逐项比对节点结构、标签与子节点数：
        // 若将来有人把 cache.identity 接进标签或分组，两侧会出现差异，本用例即红。
        val withClassification = listOf(
            refreshStatusLog(timestamp = 4_000L, status = LogContext.REFRESH_STATUS_SUCCESS),
            commitBreadcrumbLog(timestamp = 3_000L),
            httpLog(timestamp = 2_500L, status = "200"),
            cacheResultLog(
                timestamp = 2_000L,
                operation = "获取收藏列表",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
            businessLog(timestamp = 1_000L, operation = "获取收藏列表", serverName = "Demo"),
        )
        val withoutClassification = withClassification.map { entry ->
            if (entry.message.startsWith("后台刷新已取得服务器数据")) {
                entry.copy(
                    context = LogContext(
                        domain = LogDomain.Library,
                        operation = null,
                        extras = null,
                    ),
                )
            } else {
                entry
            }
        }

        val withNode = assertSingleOperation(buildLogTree(withClassification))
        val withoutNode = assertSingleOperation(buildLogTree(withoutClassification))

        assertEquals(withoutNode.title, withNode.title, "三个 extras 不得改变操作节点标题")
        assertEquals(withoutNode.domain, withNode.domain, "不得改变域冒泡")
        assertEquals(withoutNode.cacheResult, withNode.cacheResult, "不得改变陈旧刷新终态派生")
        assertEquals(withoutNode.serverName, withNode.serverName)
        assertEquals(withoutNode.finalHttpStatus, withNode.finalHttpStatus)
        assertEquals(withoutNode.entryCount, withNode.entryCount, "不得改变节点内条目数（仍并入同一节点）")
        assertEquals(
            withoutNode.children.count { it is OperationChild.Request },
            withNode.children.count { it is OperationChild.Request },
            "提交阶段记录不得新开请求子节点",
        )
        // 与基线一致：陈旧命中 + success ⇒ 「缓存已刷新」，提交阶段记录不参与该派生。
        assertEquals(LogContext.CACHE_RESULT_REFRESHED, withNode.cacheResult)
    }

    @Test
    fun commitTimingSummaryDoesNotChangeGroupingLabelsOrTerminal() {
        // R3 回归（CT.1，ADR-0075）：一次提交尝试新增的 `cache.timing.*` 分段耗时汇总，是一条第
        // Verbose 业务日志，带 domain 与 cache.identity/kind/intent，但**不写** refresh.status /
        // cache.result / cache.commit。本用例给同一组样本分别在有/无这条汇总两种形态下建树，逐项
        // 比对：若将来有人把 cache.timing 接进标签合成、变更层派生或干脆让它冒充终态，两侧会出现
        // 差异，本用例即红。
        val withSummary = listOf(
            refreshStatusLog(timestamp = 5_000L, status = LogContext.REFRESH_STATUS_SUCCESS),
            commitTimingSummaryLog(timestamp = 4_000L),
            commitBreadcrumbLog(timestamp = 3_000L),
            httpLog(timestamp = 2_500L, status = "200"),
            cacheResultLog(
                timestamp = 2_000L,
                operation = "获取收藏列表",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
            businessLog(timestamp = 1_000L, operation = "获取收藏列表", serverName = "Demo"),
        )
        val withoutSummary = withSummary.filterNot { it.message.startsWith("缓存提交阶段耗时") }

        val withNode = assertSingleOperation(buildLogTree(withSummary))
        val withoutNode = assertSingleOperation(buildLogTree(withoutSummary))

        assertEquals(withoutNode.title, withNode.title, "耗时汇总不得改变操作节点标题")
        assertEquals(withoutNode.domain, withNode.domain, "不得改变域冒泡")
        assertEquals(
            withoutNode.cacheResult,
            withNode.cacheResult,
            "不得改变陈旧刷新终态派生（它不写 refresh.status）",
        )
        assertEquals(withoutNode.serverName, withNode.serverName)
        assertEquals(withoutNode.finalHttpStatus, withNode.finalHttpStatus)
        assertEquals(
            withoutNode.children.count { it is OperationChild.Request },
            withNode.children.count { it is OperationChild.Request },
            "耗时汇总不得新开请求子节点",
        )
        // 它并入同一操作节点（同一 traceId），因此节点条目数恰好多一条——除此之外结构不变。
        assertEquals(withoutNode.entryCount + 1, withNode.entryCount, "应并入同一节点而非另起一个")
        // 与基线一致：陈旧命中 + success ⇒ 「缓存已刷新」，耗时汇总不参与该派生。
        assertEquals(LogContext.CACHE_RESULT_REFRESHED, withNode.cacheResult)
        // 层派生：带 domain 的业务日志 ⇒ Business；不得因为它带 cache.timing.* 就被判成缓存层。
        val summaryEntry = withSummary.single { it.message.startsWith("缓存提交阶段耗时") }
        assertEquals(LogLayer.Business, summaryEntry.deriveLayer())
    }

    @Test
    fun participationSummaryDoesNotChangeGroupingLabelsOrTerminal() {
        // R3 回归（CT.1b，ADR-0075）：一次协调器参与的**外围**耗时汇总同样是第 Verbose 业务日志，
        // 带 domain 与 cache.identity/kind/intent，但**不写** refresh.status / cache.result /
        // cache.commit。三种形态各建一次树并逐项比对：成功、取消、以及被标 invalid 的记录——
        // 后者最容易被人当成「需要特殊呈现」而误接进标签合成。
        //
        // extras 的键名在此刻意写成字面量：本用例要钉住的正是**实际写上线**的键名，
        // 常量与字面量的一致性由 `:shared:data` 侧的组件测试负责。
        listOf("成功" to participationSummaryLog(4_000L, outcome = "returned", result = "success"),
            "取消" to participationSummaryLog(4_000L, outcome = "cancelled", result = null),
            "invalid" to participationSummaryLog(
                4_000L,
                outcome = "returned",
                result = "success",
                extra = mapOf(
                    "cache.participation.measurement_invalid" to "true",
                    "cache.participation.invalid_reason" to "clock_error:IllegalStateException",
                    "cache.participation.missing_boundaries" to "t0,t3",
                ),
            )).forEach { (label, summary) ->
            val withSummary = listOf(
                refreshStatusLog(timestamp = 5_000L, status = LogContext.REFRESH_STATUS_SUCCESS),
                summary,
                commitTimingSummaryLog(timestamp = 3_500L),
                commitBreadcrumbLog(timestamp = 3_000L),
                httpLog(timestamp = 2_500L, status = "200"),
                cacheResultLog(
                    timestamp = 2_000L,
                    operation = "获取收藏列表",
                    cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
                ),
                businessLog(timestamp = 1_000L, operation = "获取收藏列表", serverName = "Demo"),
            )
            val withoutSummary = withSummary.filterNot { it.message.startsWith("缓存协调器参与耗时") }

            val withNode = assertSingleOperation(buildLogTree(withSummary))
            val withoutNode = assertSingleOperation(buildLogTree(withoutSummary))

            assertEquals(withoutNode.title, withNode.title, "$label：参与汇总不得改变操作节点标题")
            assertEquals(withoutNode.domain, withNode.domain, "$label：不得改变域冒泡")
            assertEquals(
                withoutNode.cacheResult,
                withNode.cacheResult,
                "$label：不得改变陈旧刷新终态派生（它不写 refresh.status）",
            )
            assertEquals(withoutNode.serverName, withNode.serverName, "$label")
            assertEquals(withoutNode.finalHttpStatus, withNode.finalHttpStatus, "$label")
            assertEquals(
                withoutNode.children.count { it is OperationChild.Request },
                withNode.children.count { it is OperationChild.Request },
                "$label：参与汇总不得新开请求子节点",
            )
            // 它并入同一操作节点（同一 traceId），因此节点条目数恰好多一条——除此之外结构不变。
            assertEquals(withoutNode.entryCount + 1, withNode.entryCount, "$label：应并入同一节点")
            // 与基线一致：陈旧命中 + success ⇒ 「缓存已刷新」，参与汇总不参与该派生。
            assertEquals(LogContext.CACHE_RESULT_REFRESHED, withNode.cacheResult, "$label")
            // 层派生：带 domain 的业务日志 ⇒ Business；不得因为它带 cache.participation.* 就被判成缓存层。
            assertEquals(LogLayer.Business, summary.deriveLayer(), "$label")
        }
    }

    @Test
    fun staleHitWithRefreshFailedYieldsStaleRefreshFailed() {
        // 陈旧命中 + 后台刷新失败（refresh.status=failed）：cacheResult 合成为 STALE_REFRESH_FAILED，
        // 折叠态标签从「陈旧缓存·刷新中」切换为「陈旧缓存·刷新失败」——刷新有终态了，不能说还在刷。
        val logs = listOf(
            refreshStatusLog(timestamp = 2_000L, status = LogContext.REFRESH_STATUS_FAILED),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_STALE_REFRESH_FAILED, operation.cacheResult)
    }

    @Test
    fun staleHitWithRefreshCancelledYieldsStaleRefreshCancelled() {
        // 陈旧命中 + 后台刷新被取消（refresh.status=cancelled，页面订阅停止 / 作用域取消）：
        // cacheResult 合成为 STALE_REFRESH_CANCELLED。被取消的刷新不会再有终态，留成 HIT_STALE
        // 就是永久的「陈旧缓存·刷新中」（真机 09-24：81 个陈旧命中里 31 个如此）。
        val logs = listOf(
            refreshStatusLog(timestamp = 2_000L, status = LogContext.REFRESH_STATUS_CANCELLED),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_STALE_REFRESH_CANCELLED, operation.cacheResult)
    }

    @Test
    fun staleHitJoinedWithRefreshSuccessBecomesRefreshed() {
        // 并入者（coordination=joined）自己等到的结果同样经 logBackgroundRefreshResult 写入**它自己的
        // trace**（真机 09-20 3/6、09-24 2/4 的 joined 盒子带 success），故协调角色不参与标签合成：
        // 同一个盒子里 joined + refresh.status=success 应当就是 REFRESHED，而不是任何「已并入」标签。
        val logs = listOf(
            refreshStatusLog(timestamp = 3_000L, status = LogContext.REFRESH_STATUS_SUCCESS),
            coordinationLog(timestamp = 2_000L, coordination = LogContext.CACHE_COORDINATION_JOINED),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_REFRESHED, operation.cacheResult)
    }

    @Test
    fun staleHitJoinedWithoutStatusStaysStale() {
        // 并入者还没等到结果（盒内只有 joined、无任何 refresh.status）：保持 HIT_STALE，
        // 折叠态仍是「陈旧缓存·刷新中」——「刷新中」只留给真正还没结束的刷新。
        val logs = listOf(
            coordinationLog(timestamp = 2_000L, coordination = LogContext.CACHE_COORDINATION_JOINED),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_HIT_STALE, operation.cacheResult)
    }

    @Test
    fun staleHitRefreshSuccessOutranksFailedAndCancelled() {
        // 优先序 success > failed > cancelled：成功说明缓存确实更新了，这是对用户最重要的事实。
        // 三态同盒在真实日志里不该发生（同一盒子只会有一条终态），此护栏钉住顺序不被调换——
        // 调换后既有的单态测试全绿、行为却相反。
        val logs = listOf(
            refreshStatusLog(timestamp = 4_000L, status = LogContext.REFRESH_STATUS_CANCELLED),
            refreshStatusLog(timestamp = 3_000L, status = LogContext.REFRESH_STATUS_FAILED),
            refreshStatusLog(timestamp = 2_000L, status = LogContext.REFRESH_STATUS_SUCCESS),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_REFRESHED, operation.cacheResult)
    }

    @Test
    fun staleHitProducerWithRefreshSuccessStillBecomesRefreshed() {
        // 反向护栏：陈旧命中 + coordination=producer（本次自己发起刷新）+ refresh.status=success
        // 必须仍是 REFRESHED，joined 分支不得误伤真正的刷新发起者。
        val logs = listOf(
            LogEntry(
                timestamp = 3_000L,
                level = LogLevel.Debug,
                tag = "CachingMediaRepository",
                message = "后台刷新成功，缓存已更新: 获取继续观看",
                context = LogContext(
                    domain = LogDomain.Library,
                    operation = null,
                    extras = mapOf(LogContext.EXTRA_REFRESH_STATUS to LogContext.REFRESH_STATUS_SUCCESS),
                ),
                traceId = "trace-1",
            ),
            coordinationLog(timestamp = 2_000L, coordination = LogContext.CACHE_COORDINATION_PRODUCER),
            cacheResultLog(
                timestamp = 1_000L,
                operation = "获取继续观看",
                cacheResult = LogContext.CACHE_RESULT_HIT_STALE,
            ),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogContext.CACHE_RESULT_REFRESHED, operation.cacheResult)
    }

    // ---- 标签体系（ADR-0048）：域冒泡 / 层派生 / 图片来源汇总 ----

    @Test
    fun operationDomainBubblesUpFromBusinessLog() {
        // 传输层日志不写 domain（它无从知道自己服务于哪个域），操作节点的域应由业务日志冒泡得出。
        val logs = listOf(
            httpLog(timestamp = 2_000L, status = "200"),
            businessLog(timestamp = 1_000L, operation = "获取继续观看", serverName = "家庭影院"),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogDomain.Library, operation.domain)
    }

    @Test
    fun operationWithOnlyTransportLogsHasNullDomain() {
        // 全组只有传输层日志（无业务日志可冒泡）：domain 为 null，折叠态不显示域标签，不做假值兜底。
        val logs = listOf(httpLog(timestamp = 1_000L, status = "200"))

        val operation = assertSingleOperation(buildLogTree(logs))

        assertNull(operation.domain)
    }

    @Test
    fun operationTitleNoLongerMistakenForTransportLog() {
        // 回归：传输层不再写 operation 后，即便 HTTP 日志时间戳晚于业务日志（最新在前排序会把它排到最前），
        // 标题仍取业务目的。此前 operation 恒为 "HTTP请求" 时需靠 ownLogs 优先才能规避。
        val logs = listOf(
            httpLog(timestamp = 9_000L, status = "200"),
            businessLog(timestamp = 1_000L, operation = "浏览媒体内容", serverName = null),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals("浏览媒体内容", operation.title)
    }

    @Test
    fun operationNodeTitleTakesTheLatestOperation() {
        // 契约：操作节点标题归**编排层**——取「带 operation 的条目中时间最晚者」。同一 trace 内出现两个
        // 不同 operation 取值是离线写队列补发 / 成员投影同步接入 trace 作用域后的常态（编排层写业务目的
        // 如「同步收藏队列操作」，数据源层写「设置收藏状态」），故取法必须写明而非依赖输入顺序。
        // 本条编码既有行为（最新在前输入下两种取法一致），作用是把契约钉住，不是抓缺陷。
        val logs = listOf(
            businessLog(timestamp = 3_000L, operation = "同步收藏队列操作", serverName = null),
            httpLog(timestamp = 2_000L, status = "200"),
            businessLog(timestamp = 1_000L, operation = "设置收藏状态", serverName = null),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals("同步收藏队列操作", operation.title)
    }

    @Test
    fun operationNodeTitleIsIndependentOfInputOrdering() {
        // 主判据：标题取法不得依赖输入顺序。同一批数据按**时间升序**喂入（违反 buildLogTree 的最新在前
        // 契约，仅作为暴露「顺序副产物」的探针）：若取法写成「序中首个非空 operation」，会取到最早的
        // 「设置收藏状态」；写明为「带 operation 者中时间最晚」后，仍应得到「同步收藏队列操作」。
        val logs = listOf(
            businessLog(timestamp = 1_000L, operation = "设置收藏状态", serverName = null),
            httpLog(timestamp = 2_000L, status = "200"),
            businessLog(timestamp = 3_000L, operation = "同步收藏队列操作", serverName = null),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals("同步收藏队列操作", operation.title)
    }

    @Test
    fun layerDerivesFromCacheSignalThenRequestId() {
        // 层派生优先级：缓存信号 > requestId > 其余。
        assertEquals(
            LogLayer.Cache,
            cacheResultLog(1_000L, "获取继续观看", LogContext.CACHE_RESULT_HIT_FRESH).deriveLayer(),
        )
        assertEquals(LogLayer.Transport, httpLog(1_000L, "200").deriveLayer())
        assertEquals(LogLayer.Business, businessLog(1_000L, "浏览媒体内容", null).deriveLayer())
    }

    @Test
    fun imageResultLogInsideRequestScopeCountsAsCacheLayer() {
        // 关键歧义：图片日志由 Coil 拦截器写在 withNewRequest 内，故同时带 requestId 与
        // image.dataSource。它回答「数据从哪来」而非「网络收发了什么」——缓存命中时根本没走网络，
        // 故必须判为缓存层（缓存信号优先于 requestId）。
        val entry = imageLog(timestamp = 1_000L, dataSource = "MEMORY_CACHE")

        assertEquals(LogLayer.Cache, entry.deriveLayer())
    }

    @Test
    fun imageOperationSummarizesSourcesAndCarriesPageAndKind() {
        // 图片节点标题恒为「加载图片」，页面/类型是其唯一区分维度；来源按「缓存系 vs 网络」两档汇总，
        // 使折叠态即可判断「这页图是否真在重下」。
        val logs = listOf(
            imageLog(timestamp = 4_000L, dataSource = "NETWORK"),
            imageLog(timestamp = 3_000L, dataSource = "DISK"),
            imageLog(timestamp = 2_000L, dataSource = "MEMORY_CACHE"),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(LogDomain.Image, operation.domain)
        assertEquals("Library", operation.imagePage)
        assertEquals("Images/Primary", operation.imageKind)
        assertEquals(ImageSourceSummary(cachedCount = 2, networkCount = 1), operation.imageSourceSummary)
    }

    @Test
    fun eachImageBecomesOneRequestChildWithSelfContainedSummary() {
        // 合并为单条日志后：每张图各成一个请求子节点，操作节点不再有散落的自身日志（原先「意图」日志
        // 无 requestId 会挂成自身日志，与结果分居两层）。折叠态摘要自带来源，一行即完整故事。
        val logs = listOf(
            imageLog(timestamp = 2_000L, dataSource = "NETWORK", requestId = "req-b"),
            imageLog(timestamp = 1_000L, dataSource = "MEMORY_CACHE", requestId = "req-a"),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals(2, operation.children.size)
        assertEquals(2, operation.children.count { it is OperationChild.Request })
        val summaries = operation.children
            .filterIsInstance<OperationChild.Request>()
            .map { it.group.summary }
        assertEquals(
            listOf("Images/Primary → MEMORY_CACHE", "Images/Primary → NETWORK"),
            summaries,
        )
    }

    @Test
    fun cacheHitImageDoesNotReportNetworkHops() {
        // 「N 跳」须只数传输层条目：缓存命中的图片请求子节点里只有一条 ImageLoader 日志（缓存层、零次
        // 网络），按 entries.size 会误报「1 跳」乃至走网络时误报「2 跳」。
        val cacheHit = buildLogTree(listOf(imageLog(timestamp = 1_000L, dataSource = "MEMORY_CACHE")))
        val cacheHitGroup = assertSingleOperation(cacheHit).children
            .filterIsInstance<OperationChild.Request>()
            .single().group
        assertEquals(0, cacheHitGroup.transportCount)

        // 走网络：同一 requestId 下多出一条 Ktor 传输日志，仍是单跳（未重定向）故不显示跳数标签。
        val overNetwork = buildLogTree(
            listOf(
                imageLog(timestamp = 2_000L, dataSource = "NETWORK", requestId = "req-net"),
                LogEntry(
                    timestamp = 1_900L,
                    level = LogLevel.Verbose,
                    tag = "ImageHttpClient",
                    message = "GET https://host/Images/Primary → 200",
                    context = LogContext(extras = mapOf(LogContext.EXTRA_HTTP_STATUS to "200")),
                    traceId = "image-load:Library:Images/Primary",
                    requestId = "req-net",
                ),
            ),
        )
        val networkGroup = assertSingleOperation(overNetwork).children
            .filterIsInstance<OperationChild.Request>()
            .single().group
        assertEquals(1, networkGroup.transportCount)
    }

    @Test
    fun redirectChainStillReportsHopCount() {
        // 回归：真实重定向（同一 requestId 内两条传输日志）仍应算 2 跳。
        val logs = listOf(
            httpLog(timestamp = 2_000L, status = "200"),
            httpLog(timestamp = 1_500L, status = "307"),
            businessLog(timestamp = 1_000L, operation = "浏览媒体内容", serverName = null),
        )

        val group = assertSingleOperation(buildLogTree(logs)).children
            .filterIsInstance<OperationChild.Request>()
            .single().group
        assertEquals(2, group.transportCount)
    }

    @Test
    fun nonImageOperationHasNoImageSummary() {
        // 非图片操作无 image.* extras：三个图片字段均为 null，折叠态不显示对应标签。
        val logs = listOf(businessLog(timestamp = 1_000L, operation = "获取继续观看", serverName = null))

        val operation = assertSingleOperation(buildLogTree(logs))

        assertNull(operation.imagePage)
        assertNull(operation.imageKind)
        assertNull(operation.imageSourceSummary)
    }

    @Test
    fun operationCarriesInjectedPageScope() {
        // 页面归属由日志框架经协程上下文自动注入（ADR-0048 决策 15），操作节点取组内首个非空。
        // 这是首位 chip 的首选来源——不再依赖人工声明的域，故「收藏页显示媒体库」这类错误不可能再发生。
        val logs = listOf(
            httpLog(timestamp = 2_000L, status = "200", pageScope = "Favorites"),
            businessLog(timestamp = 1_000L, operation = "获取收藏列表", serverName = null, pageScope = "Favorites"),
        )

        val operation = assertSingleOperation(buildLogTree(logs))

        assertEquals("Favorites", operation.pageScope)
    }

    @Test
    fun operationWithoutPageScopeKeepsNull() {
        // 跨页功能组件（弹幕/图片/播放上报）不走页面 Holder 作用域，拿不到页面归属：记为 null
        // 而非错记成某个页面。展示层据此回退到域标签。
        val logs = listOf(businessLog(timestamp = 1_000L, operation = "自动匹配弹幕", serverName = null))

        val operation = assertSingleOperation(buildLogTree(logs))

        assertNull(operation.pageScope)
    }

    @Test
    fun danmakuBusinessLogInsideRequestScopeStaysBusinessLayerAndNotAHop() {
        // 回归（弹幕日志错位第二修）：弹幕客户端现把业务日志**写在 withNewRequest 内**，使「HTTP 收发 +
        // 取数结果」聚成一个自解释的请求子节点——此前二者分居操作节点层与子节点层，多源并发时各自扎堆、
        // 按时间戳交织后无从配对（用户实测「网络请求和应用操作日志对不上」）。
        //
        // 因此层派生必须靠 domain 而非 requestId 来认业务日志：传输层从不写 domain（决策 2），故「带
        // domain」是确定信号。若仍只按 requestId 判定，这条会被误标为「传输」并虚增跳数。
        val httpEntry = LogEntry(
            timestamp = 2_000L,
            level = LogLevel.Verbose,
            tag = "DandanplayClient",
            message = "GET https://api.dandanplay.net/api/v2/comment/1 → 200",
            context = LogContext(extras = mapOf(LogContext.EXTRA_HTTP_STATUS to "200")),
            traceId = "danmaku-trace-1",
            requestId = "danmaku-req-1",
        )
        val businessEntry = LogEntry(
            timestamp = 2_100L,
            level = LogLevel.Debug,
            tag = "DandanplayClient",
            message = "获取弹幕成功: /api/v2/comment/1",
            // client 不写 operation（操作名由用例层提供），但**写 domain**——正是它使本条判为业务层。
            context = LogContext(domain = LogDomain.Danmaku),
            traceId = "danmaku-trace-1",
            requestId = "danmaku-req-1", // ← 现在与 HTTP 同 requestId（同一请求子节点）
            pageScope = "Player",
        )
        val useCaseEntry = LogEntry(
            timestamp = 2_200L,
            level = LogLevel.Info,
            tag = "DanmakuUseCase",
            message = "手动选集弹幕加载成功: source='弹弹play', episodeId=1, 合并=120, 过滤后=118",
            context = LogContext(domain = LogDomain.Danmaku, operation = "加载弹幕"),
            traceId = "danmaku-trace-1",
            pageScope = "Player",
        )

        assertEquals(LogLayer.Business, businessEntry.deriveLayer())
        assertEquals(LogLayer.Transport, httpEntry.deriveLayer())

        val operation = assertSingleOperation(buildLogTree(listOf(useCaseEntry, businessEntry, httpEntry)))

        // 标题取用例层的业务目的（client 不写 operation，故不参与竞争）。
        assertEquals("加载弹幕", operation.title)
        assertEquals("Player", operation.pageScope)
        // 用例层日志留在操作节点层；client 业务日志与 HTTP 同属一个请求子节点。
        assertEquals(1, operation.children.count { it is OperationChild.Log })
        val group = operation.children.filterIsInstance<OperationChild.Request>().single().group
        assertEquals(2, group.entries.size)
        // 只数传输层：1 跳（未重定向），不显示跳数标签。业务日志不再被算成一跳。
        assertEquals(1, group.transportCount)
        // 摘要只取传输条目，不被业务日志的文本顶掉（否则会显示「获取弹幕成功: /api/...」、丢掉去向与状态码）。
        assertEquals("GET https://api.dandanplay.net/api/v2/comment/1 → 200", group.summary)
    }

    @Test
    fun cancelledImageLogIsNotCountedAsNetworkOrCacheSource() {
        // 取消照常记录（用户要求：属正常应用行为，丢弃会让 churn 量不可见），但**不写 image.dataSource**：
        // 取消没有数据来源，计入「缓存 N · 网络 M」会虚增分母、让「这页图是否真在重下」的判断失真。
        val cancelled = LogEntry(
            timestamp = 1_000L,
            level = LogLevel.Verbose,
            tag = "ImageLoader",
            message = "Images/Primary → 已取消",
            context = LogContext(
                domain = LogDomain.Image,
                operation = "加载图片",
                extras = mapOf(
                    LogContext.EXTRA_IMAGE_PAGE to "Player",
                    LogContext.EXTRA_IMAGE_KIND to "Images/Primary",
                ),
            ),
            traceId = "image-load:Player:Images/Primary",
            requestId = "image-req-cancel",
        )
        val succeeded = imageLog(timestamp = 2_000L, dataSource = "DISK", page = "Player")

        val operation = assertSingleOperation(buildLogTree(listOf(succeeded, cancelled)))

        // 汇总只统计有来源的那一条：缓存 1 · 网络 0（取消条目不入分母）。
        assertEquals(1, operation.imageSourceSummary?.cachedCount)
        assertEquals(0, operation.imageSourceSummary?.networkCount)
        // 取消条目带 domain 且无 HTTP 状态码/来源，故判为业务层而非传输层（它并未收发网络）。
        assertEquals(LogLayer.Business, cancelled.deriveLayer())
    }

    @Test
    fun requestGroupCarriesKindAndHostForReadableCollapsedSummary() {
        // 决策 21：配对成立后仍需「一眼看出这条请求在做什么」。一次弹幕自动匹配并发十余条请求，折叠态
        // 若都是撑满整行的裸 URL，用途只能从 `/api/v2/bangumi/7038678` 这类路径辨认，观感上仍像「对不上」。
        // 故请求组暴露 requestKind（发起方写在业务日志 extras）+ host（从传输日志 URL 解析）+ finalStatus，
        // 由展示层拼成「搜索番剧 · dm.wodenas.xin → 401」。
        val httpEntry = LogEntry(
            timestamp = 1_000L,
            level = LogLevel.Warning,
            tag = "DandanplayCompatibleClient",
            message = "GET https://dm.wodenas.xin/xiatianembydm/api/v2/search/anime?keyword=%E5%89%91 → 401",
            context = LogContext(extras = mapOf(LogContext.EXTRA_HTTP_STATUS to "401")),
            traceId = "auto-match",
            requestId = "req-a",
        )
        val businessEntry = LogEntry(
            timestamp = 1_001L,
            level = LogLevel.Warning,
            tag = "DandanplayCompatibleClient",
            message = "请求失败: https://dm.wodenas.xin/xiatianembydm/api/v2/search/anime -> HTTP 401",
            context = LogContext(
                domain = LogDomain.Danmaku,
                extras = mapOf(LogContext.EXTRA_REQUEST_KIND to LogContext.REQUEST_KIND_DANMAKU_SEARCH),
            ),
            traceId = "auto-match",
            requestId = "req-a",
        )

        val group = assertSingleOperation(buildLogTree(listOf(httpEntry, businessEntry)))
            .children.filterIsInstance<OperationChild.Request>().single().group

        // 用途 key 从业务日志冒泡（传输日志读不到它——在另一处发出）。
        assertEquals(LogContext.REQUEST_KIND_DANMAKU_SEARCH, group.requestKind)
        // 主机名从传输日志的 URL 解析，用于区分「哪个弹幕源」。
        assertEquals("dm.wodenas.xin", group.host)
        assertEquals("401", group.finalStatus)
        // 完整 URL 摘要仍保留，供展开态显示（排查需要完整地址）。
        assertTrue(group.summary.contains("dm.wodenas.xin/xiatianembydm/api/v2/search/anime"), group.summary)
    }

    @Test
    fun requestGroupWithoutKindKeepsUrlSummary() {
        // 未接入用途标识的请求（Emby 等）：requestKind 为 null，展示层退回完整 URL 摘要，行为不变。
        val logs = listOf(
            httpLog(timestamp = 1_000L, status = "200"),
            businessLog(timestamp = 900L, operation = "浏览媒体内容", serverName = null),
        )

        val group = assertSingleOperation(buildLogTree(logs))
            .children.filterIsInstance<OperationChild.Request>().single().group

        assertNull(group.requestKind)
        assertEquals("example.test", group.host)
    }

    private fun assertSingleOperation(nodes: List<LogNode>): LogNode.Operation {
        assertEquals(1, nodes.size)
        return nodes.first() as LogNode.Operation
    }

    // 图片日志：每张图**只此一条**，写在 withNewRequest 内故带 requestId，同时携带页面/类型（归组用）
    // 与 dataSource（缓存信号）。早期曾在 proceed 前另记一条无 requestId 的「意图」日志，导致同一张图的
    // 意图与结果被拆到树的两个层级、并发时配对不可恢复，已合并为单条。
    private fun imageLog(
        timestamp: Long,
        dataSource: String,
        page: String = "Library",
        kind: String = "Images/Primary",
        requestId: String = "image-req-$timestamp",
    ): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Verbose,
        tag = "ImageLoader",
        message = "$kind → $dataSource",
        context = LogContext(
            domain = LogDomain.Image,
            operation = "加载图片",
            extras = mapOf(
                LogContext.EXTRA_IMAGE_PAGE to page,
                LogContext.EXTRA_IMAGE_KIND to kind,
                LogContext.EXTRA_IMAGE_SOURCE to dataSource,
            ),
        ),
        traceId = "image-load:$page:$kind",
        requestId = requestId,
    )

    private fun cacheResultLog(
        timestamp: Long,
        operation: String,
        cacheResult: String,
    ): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Debug,
        tag = "CachingMediaRepository",
        message = "$operation：缓存结果 $cacheResult",
        context = LogContext(
            domain = LogDomain.Library,
            operation = operation,
            extras = mapOf(LogContext.EXTRA_CACHE_RESULT to cacheResult),
        ),
        traceId = "trace-1",
    )

    // 后台刷新终态日志：CachingMediaRepository.logBackgroundRefreshResult / logBackgroundRefreshCancelled
    // 写入，与陈旧命中日志共享同一 traceId。status 取值见 LogContext.REFRESH_STATUS_*。
    private fun refreshStatusLog(timestamp: Long, status: String): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Debug,
        tag = "CachingMediaRepository",
        message = "后台刷新终态 $status",
        context = LogContext(
            domain = LogDomain.Library,
            operation = null,
            extras = mapOf(LogContext.EXTRA_REFRESH_STATUS to status),
        ),
        traceId = "trace-1",
    )

    // 协调器日志：CacheInFlightCoordinator 经 DataModule 的观察者写入，同一盒子内与缓存结果日志
    // 共享 traceId。coordination 取值见 LogContext.CACHE_COORDINATION_PRODUCER / _JOINED。
    private fun coordinationLog(timestamp: Long, coordination: String): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Debug,
        tag = "CacheInFlightCoordinator",
        message = "缓存请求协调: $coordination",
        context = LogContext(
            domain = LogDomain.Library,
            extras = mapOf(LogContext.EXTRA_CACHE_COORDINATION to coordination),
        ),
        traceId = "trace-1",
    )

    /**
     * 陈旧刷新的**提交阶段记录**（DB.3 把它从临时诊断转正，并补 cache.identity / kind / intent）。
     *
     * 它是本次刷新里的一条普通业务日志：domain=Library、operation=null、无 requestId，因此应当并入
     * 原操作节点、不新开请求子节点、也不改变任何折叠态标签。
     */
    private fun commitBreadcrumbLog(timestamp: Long): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Verbose,
        tag = "CachingMediaRepository",
        message = "后台刷新已取得服务器数据，进入缓存提交: Favorites",
        context = LogContext(
            domain = LogDomain.Library,
            operation = null,
            extras = mapOf(
                LogContext.EXTRA_CACHE_IDENTITY to "deadbeef",
                LogContext.EXTRA_CACHE_KIND to "Favorites",
                LogContext.EXTRA_CACHE_INTENT to "StaleRevalidate",
            ),
        ),
        traceId = "trace-1",
    )

    /**
     * CT.1（ADR-0075）一次提交尝试的分段耗时汇总，extras 取**生产实际写出的完整键集**。
     *
     * 刻意带全 `cache.timing.*` 与分类键：本用例要证明的正是「带全了也不改变查看器的任何派生」，
     * 只放一两个键会漏掉将来某个键被接进标签合成的情形。
     */
    private fun commitTimingSummaryLog(timestamp: Long): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Verbose,
        tag = "CachingMediaRepository",
        message = "缓存提交阶段耗时：Favorites completed（StaleRevalidate），共 12ms",
        context = LogContext(
            domain = LogDomain.Library,
            operation = null,
            extras = mapOf(
                LogContext.EXTRA_CACHE_IDENTITY to "deadbeef",
                LogContext.EXTRA_CACHE_KIND to "Favorites",
                LogContext.EXTRA_CACHE_INTENT to "StaleRevalidate",
                LogContext.CACHE_TIMING_VERSION to "ct1a",
                LogContext.CACHE_TIMING_PATH to "items",
                LogContext.CACHE_TIMING_OUTCOME to LogContext.CACHE_TIMING_OUTCOME_COMPLETED,
                LogContext.CACHE_TIMING_COVERAGE to LogContext.CACHE_TIMING_COVERAGE_ITEMS_BODY,
                LogContext.CACHE_TIMING_TOTAL_NS to "12000000",
                LogContext.CACHE_TIMING_COORDINATOR_ENTER_NS to "100000",
                LogContext.CACHE_TIMING_SESSION_CHECK_NS to "200000",
                LogContext.CACHE_TIMING_BUSINESS_LOCK_WAIT_NS to "300000",
                LogContext.CACHE_TIMING_WRITE_NS to "11000000",
                LogContext.CACHE_TIMING_UNACCOUNTED_NS to "400000",
                LogContext.CACHE_TIMING_TX_ENTER_NS to "100000",
                LogContext.CACHE_TIMING_TX_BODY_NS to "10500000",
                LogContext.CACHE_TIMING_TX_EXIT_NS to "300000",
                LogContext.CACHE_TIMING_WRITE_OTHER_NS to "100000",
                LogContext.CACHE_TIMING_BODY_ROWS_NS to "8000000",
                LogContext.CACHE_TIMING_BODY_REPROJECT_NS to "500000",
                LogContext.CACHE_TIMING_BODY_RETIRE_VERSIONS_NS to "200000",
                LogContext.CACHE_TIMING_GC_SCOPE_TOTAL_NS to "1500000",
                LogContext.CACHE_TIMING_GC_COMMITS_NS to "100000",
                LogContext.CACHE_TIMING_BODY_METADATA_NS to "200000",
                LogContext.CACHE_TIMING_BODY_OTHER_NS to "0",
                LogContext.CACHE_TIMING_GC_CONTRIBUTION_NS to "400000",
                LogContext.CACHE_TIMING_GC_MEDIA_ITEM_NS to "400000",
                LogContext.CACHE_TIMING_GC_USER_STATE_NS to "300000",
                LogContext.CACHE_TIMING_GC_IMAGE_NS to "300000",
                LogContext.CACHE_TIMING_GC_SCOPE_OTHER_NS to "100000",
                LogContext.CACHE_TIMING_INTERRUPTED to "tx_exit_ns",
                LogContext.CACHE_TIMING_ITEMS_WRITE_CALLS to "1",
                LogContext.CACHE_TIMING_ITEMS_SIZE to "20",
                LogContext.CACHE_TIMING_LAST_PHASE to "tx_exit_ns",
            ),
        ),
        traceId = "trace-1",
    )

    /**
     * CT.1b（ADR-0075）一次协调器参与的外围耗时汇总，extras 取**生产实际写出的完整键集**。
     *
     * 键名用字面量而不是 `LogContext` 常量：本文件在 `log-viewer` 模块，本用例要钉住的正是
     * **实际写上线**的键名（常量与字面量的一致性由 `:shared:data` 侧负责）。
     */
    private fun participationSummaryLog(
        timestamp: Long,
        outcome: String,
        result: String?,
        extra: Map<String, String> = emptyMap(),
    ): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Verbose,
        tag = "CachingMediaRepository",
        message = "缓存协调器参与耗时：Favorites $outcome（StaleRevalidate），共 9ms",
        context = LogContext(
            domain = LogDomain.Library,
            operation = null,
            extras = buildMap {
                put(LogContext.EXTRA_CACHE_IDENTITY, "deadbeef")
                put(LogContext.EXTRA_CACHE_KIND, "Favorites")
                put(LogContext.EXTRA_CACHE_INTENT, "StaleRevalidate")
                put("cache.participation.version", "cp1")
                put("cache.participation.site", "resource_observe")
                put("cache.participation.produced", "true")
                put("cache.participation.produce_calls", "1")
                put("cache.participation.commit_entered", "true")
                put("cache.participation.commit_calls", "1")
                put("cache.participation.outcome", outcome)
                result?.let { put("cache.participation.result", it) }
                put("cache.participation.total_ns", "9000000")
                put("cache.participation.before_produce_ns", "1000000")
                put("cache.participation.produce_ns", "7000000")
                put("cache.participation.after_produce_ns", "1000000")
                put("cache.participation.pre_commit_ns", "1000000")
                put("cache.participation.commit_ns", "5000000")
                put("cache.participation.post_commit_ns", "1000000")
                put("cache.participation.clock_reads", "6")
                putAll(extra)
            },
        ),
        traceId = "trace-1",
    )

    private fun businessLog(
        timestamp: Long,
        operation: String,
        serverName: String?,        pageScope: String? = null,
    ): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Debug,
        tag = "EmbyDatasource",
        message = operation,
        context = LogContext(
            domain = LogDomain.Library,
            operation = operation,
            extras = serverName?.let { mapOf(LogContext.EXTRA_SERVER_NAME to it) },
        ),
        traceId = "trace-1",
        pageScope = pageScope,
    )

    private fun httpLog(timestamp: Long, status: String, pageScope: String? = null): LogEntry = LogEntry(
        timestamp = timestamp,
        level = LogLevel.Verbose,
        tag = "EmbyHttpClient",
        message = "GET https://example.test → $status",
        context = LogContext(
            extras = mapOf(LogContext.EXTRA_HTTP_STATUS to status),
        ),
        traceId = "trace-1",
        requestId = "req-1",
        pageScope = pageScope,
    )
}
