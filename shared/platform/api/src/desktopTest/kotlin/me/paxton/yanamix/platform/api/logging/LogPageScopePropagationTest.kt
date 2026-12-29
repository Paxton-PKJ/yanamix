package me.paxton.yanamix.platform.api.logging

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/**
 * 页面归属（[LogEntry.pageScope]）的传播链路（ADR-0048 决策 15）。
 *
 * 语义要点：页面归属指「**发起**这次操作的页面」，不是「写日志时用户所在的页面」。它绑定在页面自身的
 * 作用域上（壳层 `entryHolder` / 根页 Holder 作用域），故业务代码（StateHolder / repository / datasource）
 * 全程无需感知页面概念——这正是要点：人工声明归属曾连错三次（收藏归媒体库、服务器卡片概览归媒体库、
 * 按外部ID查找归搜索），改为自动注入后该类错误不可能再发生。
 *
 * 捕获时机与 [StorageBackedLogger] 一致：在 log() 的同步段读取，故此处用同步读取的假 logger 复刻。
 */
class LogPageScopePropagationTest {

    private data class Seen(val message: String, val pageScope: String?)

    // 收集容器由调用方给定；并发用例须传线程安全实现（CopyOnWriteArrayList）——多个
    // Dispatchers.Default 协程同时 append 普通 ArrayList 会丢写。
    private class CapturingLogger(val seen: MutableList<Seen>) : AppLogger {
        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            seen += Seen(message, currentPageScope())
        }
    }

    @Test
    fun noPageContextYieldsNull() {
        val seen = mutableListOf<Seen>()
        CapturingLogger(seen).log(LogLevel.Info, "t", "无页面上下文")

        assertNull(seen.single().pageScope, "无页面上下文时应为 null，不做占位兜底")
    }

    @Test
    fun pageScopeSurvivesSuspendAndThreadSwitch() = runTest {
        // 关键：ThreadLocal 镜像须随协程挂起/切线程正确重建，否则跨 withContext 后就丢了。
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)

        withPageScope("Library") {
            logger.log(LogLevel.Info, "t", "切线程前")
            withContext(Dispatchers.Default) {
                yield()
                logger.log(LogLevel.Info, "t", "切线程后")
            }
        }

        assertEquals(listOf("Library", "Library"), seen.map { it.pageScope })
    }

    @Test
    fun scopeBoundPageScopeIsInheritedByAllItsCoroutines() = runTest {
        // 复刻真实注入方式：作用域创建时并入页面归属（entryHolder / 根页 Holder 的做法），
        // 其下 launch 的协程自动继承——业务代码因此无需逐处传参。
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)
        val pageScope = CoroutineScope(
            coroutineContext + SupervisorJob() + pageScopeContextElement("Favorites"),
        )

        pageScope.launch {
            logger.log(LogLevel.Info, "t", "Holder 内直接记")
            withContext(Dispatchers.Default) {
                logger.log(LogLevel.Info, "t", "Holder 内切线程后记")
            }
        }.join()

        assertEquals(listOf("Favorites", "Favorites"), seen.map { it.pageScope })
    }

    @Test
    fun concurrentPagesDoNotLeakIntoEachOther() = runTest {
        // 并发页面互不串味：媒体库与收藏同时发请求时，各自日志必须带各自的页面归属。
        val seen = java.util.concurrent.CopyOnWriteArrayList<Seen>()
        val logger = CapturingLogger(seen)

        listOf("Library" to "媒体库请求", "Favorites" to "收藏请求", "Search" to "搜索请求")
            .map { (page, message) ->
                async(Dispatchers.Default) {
                    withPageScope(page) {
                        yield()
                        logger.log(LogLevel.Info, "t", message)
                    }
                }
            }
            .awaitAll()

        assertEquals(
            mapOf("媒体库请求" to "Library", "收藏请求" to "Favorites", "搜索请求" to "Search"),
            seen.associate { it.message to it.pageScope },
        )
    }

    @Test
    fun independentScopeKeepsOriginPageWhenExplicitlyPropagated() = runTest {
        // 后台刷新场景：refreshScope 是独立作用域、不继承发起协程上下文，须显式传播页面归属
        // （CachingMediaRepository.launchBackgroundRefresh 的做法）。传播后仍归属发起页——用户可能
        // 早已离开该页，但这轮请求确实是它发起的。
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)
        val independentScope = CoroutineScope(coroutineContext + SupervisorJob())

        withPageScope("Details") {
            val captured = pageScopeContextElement(currentPageScope())
            independentScope.launch(captured) {
                logger.log(LogLevel.Debug, "t", "后台刷新")
            }.join()
        }

        assertEquals("Details", seen.single().pageScope)
    }

    @Test
    fun independentScopeWithoutPropagationLosesPage() = runTest {
        // 反向说明为何必须显式传播：不传则独立作用域拿不到页面归属（记为 null，而非错记成别的页面）。
        val seen = mutableListOf<Seen>()
        val logger = CapturingLogger(seen)
        val independentScope = CoroutineScope(coroutineContext + SupervisorJob())

        withPageScope("Details") {
            independentScope.launch {
                logger.log(LogLevel.Debug, "t", "未传播的后台任务")
            }.join()
        }

        assertNull(seen.single().pageScope)
    }

    @Test
    fun withPageScopeAppliesWhenNoPageContextExists() = kotlinx.coroutines.test.runTest {
        // 页面归属机制护栏 A：无页面上下文时 withPageScope 生效。壳层的 LaunchedEffect /
        // rememberCoroutineScope 是组合作用域、拿不到 Holder 注入的页面归属（本仓既有教训），
        // 故启动期会话解析那段必须显式包裹才带得上来源。
        assertNull(currentPageScope(), "测试前提：进入包裹前无页面上下文")

        var inside: String? = null
        withPageScope("SessionRestore") {
            inside = currentPageScope()
        }

        assertEquals("SessionRestore", inside, "withPageScope 内应读到传入的来源")
        assertNull(currentPageScope(), "退出包裹后归属必须恢复为 null")
    }

    @Test
    fun innerWithPageScopeOverridesOuterPageContext() = kotlinx.coroutines.test.runTest {
        // 页面归属机制护栏 B（关键）：内层 withPageScope 会**覆盖**外层归属。这正是「不得在
        // RealServerRepository.currentUser 里无条件填 SessionRestore」的机制依据——currentUser 是通用
        // 方法，其调用点之一（ServerManagementStateHolder）跑在 serverManagementPageScope 上，
        // 在里面无条件包一层会把用户在服务器管理页的主动操作错标成「会话恢复」。
        var inner: String? = null
        var afterInner: String? = null
        withPageScope("ServerManagement") {
            assertEquals("ServerManagement", currentPageScope(), "外层归属应先生效")
            withPageScope("SessionRestore") {
                inner = currentPageScope()
            }
            afterInner = currentPageScope()
        }

        assertEquals("SessionRestore", inner, "内层必须覆盖外层归属")
        assertEquals("ServerManagement", afterInner, "退出内层后必须恢复为外层归属")
        assertNull(currentPageScope(), "退出外层后归属恢复为 null")
    }
}
