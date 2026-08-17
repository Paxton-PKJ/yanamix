package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * 图片日志页面归属的取值契约（ADR-0048 决策 17）。
 *
 * 背景（两轮实测 bug）：该值最初由全局 `currentRoute` 派生。
 * 1. 放进构建 `ImageRequest` 的 remember key → 导航即重建请求、Coil 重跑一轮，日志错标成新页面
 *    （症状：「设置 · Images/Primary → DISK」，设置页没有海报图）。
 * 2. 改为 `remember(identity)` 捕获仍不够——identity 因滚动复用 / 服务器切换 / identityRevision 变化
 *    而刷新时会**重新捕获**，那一刻读到的仍是当时的全局路由。播放覆盖层盖在标签内容之上、底层页面
 *    并未卸载，于是进播放器后底层卡片刷新 identity 就被记成「播放器」（症状：「播放器 · Images/Primary」，
 *    而播放器只有一张 logo，那些 URL 来自多台不同服务器的列表卡片）。
 *
 * 根因是「全局单值 + 按时间捕获」：捕获时机再怎么调都只能缩小窗口，消不掉。修复是改由**所在路由条目**
 * 提供（壳层在 NavDisplay 的 entryProvider 里按条目自身路由注入），使页面归属随组合树位置固定、与
 * 时间无关。本测试锁定这一语义。
 */
class ImagePageScopeCaptureTest {
    @get:Rule
    val composeRule = createComposeRule()

    /** 复刻 AsyncMediaImage / ImagePreloadExecutor 的读取方式：就地读，不做时间捕获。 */
    @Composable
    private fun readPageScope(): String? = LocalImagePageScope.current

    @Test
    fun pageScopeFollowsCompositionPositionNotCurrentRoute() {
        // 复刻真实结构：壳层提供「当前路由」兜底值，条目按自身路由覆盖它（entryProvider 的做法）。
        // 底层页面（媒体库）在播放覆盖层出现后仍保持组合，其页面归属必须不变。
        var currentRoute by mutableStateOf("Library")
        val libraryReads = mutableListOf<String?>()

        composeRule.setContent {
            // 壳层兜底：随导航变化。
            CompositionLocalProvider(LocalImagePageScope provides currentRoute) {
                // 标签栈内的媒体库条目：按自身路由覆盖，与 currentRoute 无关。
                CompositionLocalProvider(LocalImagePageScope provides "Library") {
                    libraryReads += readPageScope()
                }
            }
        }
        composeRule.waitForIdle()

        // 进入播放器：全局当前路由变为 Player，底层媒体库条目仍在组合。
        currentRoute = "Player"
        composeRule.waitForIdle()

        assertEquals(
            listOf<String?>("Library"),
            libraryReads.distinct(),
            "底层页面的图片归属不应随导航变成「播放器」（错标根因）",
        )
    }

    @Test
    fun eachEntryReportsItsOwnRoute() {
        // 同时组合的多个条目各报各自路由——归属由位置决定，故并存也不互相污染。
        val reads = mutableMapOf<String, String?>()

        composeRule.setContent {
            CompositionLocalProvider(LocalImagePageScope provides "Player") {
                CompositionLocalProvider(LocalImagePageScope provides "Library") {
                    reads["library"] = readPageScope()
                }
                CompositionLocalProvider(LocalImagePageScope provides "Details") {
                    reads["details"] = readPageScope()
                }
                reads["overlay"] = readPageScope()
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            mapOf<String, String?>("library" to "Library", "details" to "Details", "overlay" to "Player"),
            reads,
        )
    }

    @Test
    fun shellFallbackAppliesOutsideNavEntries() {
        // 不在标签栈内渲染的图片（侧边栏服务器图标、播放覆盖层内的 logo）用壳层兜底值——
        // 这类 UI 没有所属路由条目，取当前路由是正确的。
        var currentRoute by mutableStateOf("Library")
        var read: String? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalImagePageScope provides currentRoute) {
                read = readPageScope()
            }
        }
        composeRule.waitForIdle()
        assertEquals("Library", read)

        currentRoute = "Player"
        composeRule.waitForIdle()
        assertEquals("Player", read, "壳层外的图片应跟随当前路由")
    }
}
