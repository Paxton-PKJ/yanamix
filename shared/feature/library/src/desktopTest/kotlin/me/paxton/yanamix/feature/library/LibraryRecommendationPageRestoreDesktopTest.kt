package me.paxton.yanamix.feature.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.strings.ProvideAppDisplayLanguage

/**
 * 推荐轮播页码跨「离开媒体库再回来」的保留回归测试。
 *
 * 背景：进子页（详情 / 分区浏览）或切顶层标签时，媒体库所在条目会离开组合。页码若只存在普通 `remember`
 * 里就随之丢弃，返回必然重置到第 1 页。壳层为此备好的通道是 `SaveableStateHolder`——NavDisplay 内建一份
 * 保存栈内条目，App 侧 `tabSaveableStateHolder` 按标签保存离屏子树（ADR-0033 D2）——故页码须走
 * `rememberSaveable` 才会被保存并在返回时恢复。
 *
 * 本测试用 `rememberSaveableStateHolder` + 条目开关复现同一机制：整棵媒体库子树真的离开组合再重新进入，
 * 与壳层实际发生的事一致（不用 `StateRestorationTester`：其 `emulateSaveAndRestore` 在 skiko/桌面端
 * 尚未实现，调用即 `NotImplementedError`）。
 *
 * 条目一律不带图片（`images` 默认空），推荐区走「无背景图 URL」的安全降级分支，测试不触发任何图片加载。
 */
@OptIn(ExperimentalTestApi::class)
class LibraryRecommendationPageRestoreDesktopTest {

    private val items = List(3) { index ->
        MediaItem(
            ref = MediaRef(ServerId("server-1"), MediaId("media-$index")),
            title = "推荐条目 $index",
            type = MediaType.Movie,
        )
    }

    private val server = ServerProfile(
        id = ServerId("server-1"),
        name = "测试服务器",
        baseUrl = "http://localhost",
        loggedIn = true,
    )

    @Test
    fun recommendationPageIsRestoredAfterLeavingAndReenteringTheEntry() = runComposeUiTest {
        val reportedIndexes = mutableListOf<Int>()
        var libraryVisible by mutableStateOf(true)

        setContent {
            val entryStateHolder = rememberSaveableStateHolder()
            MaterialTheme {
                // Pointer 模式才有可点圆点（Touch 传 null 防误触），用它做确定性跳页，不依赖手势阈值。
                CompositionLocalProvider(LocalInputMode provides InputMode.Pointer) {
                    if (libraryVisible) {
                        entryStateHolder.SaveableStateProvider(LibraryEntryKey) {
                            LibraryScreen(
                                state = LibraryUiState.Content(
                                    latestItems = items,
                                    watchHistoryItems = emptyList(),
                                    sections = emptyList(),
                                ),
                                server = server,
                                categories = emptyList(),
                                onRetry = {},
                                onRefresh = {},
                                onMediaClick = {},
                                onWatchHistoryClick = { _, _ -> },
                                onLibraryClick = {},
                                onCategoryVisibleChange = { _, _ -> },
                                onCategoryReorder = {},
                                frostedPageBackgroundEnabled = false,
                                onCurrentIndexChanged = { reportedIndexes += it },
                            )
                        }
                    } else {
                        // 子页占位：媒体库整棵子树离开组合，与 NavDisplay push 子页时的实际情形一致。
                        Box(modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }

        waitForIdle()
        assertEquals(listOf(0), reportedIndexes, "首次进入应停在第 1 页")

        onNode(hasClickLabel("跳到第2页")).performClick()
        // waitUntil 的超时是**真实时间**，而翻页过渡（420ms 虚拟时钟）要靠它推进时钟。
        // 默认 1s 在多模块测试并发跑、机器负载高时会偶发超时（已实测），故显式放宽；
        // 这只是测试等待上限，不是生产逻辑里的超时。
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 1 }
        onNodeWithContentDescription(items[1].title).assertExists()

        runOnIdle { libraryVisible = false }
        waitForIdle()
        reportedIndexes.clear()

        runOnIdle { libraryVisible = true }
        waitForIdle()

        assertEquals(listOf(1), reportedIndexes, "返回媒体库应仍停在离开时那页，而不是回到第 1 页")
        // 界面真实呈现的也必须是原来那页，而非仅回调数值对上。
        onNodeWithContentDescription(items[1].title).assertExists()
    }

    @Test
    fun touchModeExposesArrowButtonsAndClickableDotsWithoutDragging() = runComposeUiTest {
        val reportedIndexes = mutableListOf<Int>()

        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputMode provides InputMode.Touch) {
                    LibraryScreen(
                        state = LibraryUiState.Content(
                            latestItems = items,
                            watchHistoryItems = emptyList(),
                            sections = emptyList(),
                        ),
                        server = server,
                        categories = emptyList(),
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onWatchHistoryClick = { _, _ -> },
                        onLibraryClick = {},
                        onCategoryVisibleChange = { _, _ -> },
                        onCategoryReorder = {},
                        frostedPageBackgroundEnabled = false,
                        onCurrentIndexChanged = { reportedIndexes += it },
                    )
                }
            }
        }

        waitForIdle()
        assertEquals(0, reportedIndexes.last())

        // Touch mode mounts both arrows and allows single-pointer navigation.
        onNodeWithContentDescription("下一页").assertExists().performClick()
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 1 }
        onNodeWithContentDescription(items[1].title).assertExists()

        onNodeWithContentDescription("上一页").assertExists().performClick()
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 0 }
        onNodeWithContentDescription(items[0].title).assertExists()

        // Touch mode also enables single-pointer dot jump.
        onNodeWithContentDescription("跳到第3页").assertExists().performClick()
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 2 }
        onNodeWithContentDescription(items[2].title).assertExists()
    }

    @Test
    fun pointerModeKeepsArrowsMountedWithoutHoverAndSupportsKeyboardNavigation() = runComposeUiTest {
        val reportedIndexes = mutableListOf<Int>()

        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputMode provides InputMode.Pointer) {
                    LibraryScreen(
                        state = LibraryUiState.Content(
                            latestItems = items,
                            watchHistoryItems = emptyList(),
                            sections = emptyList(),
                        ),
                        server = server,
                        categories = emptyList(),
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onWatchHistoryClick = { _, _ -> },
                        onLibraryClick = {},
                        onCategoryVisibleChange = { _, _ -> },
                        onCategoryReorder = {},
                        frostedPageBackgroundEnabled = false,
                        onCurrentIndexChanged = { reportedIndexes += it },
                    )
                }
            }
        }

        waitForIdle()
        assertEquals(0, reportedIndexes.last())

        // Both arrow buttons stay mounted in Pointer mode even without hover.
        onNodeWithContentDescription("下一页").assertExists().performClick()
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 1 }

        // Focusing a control inside the carousel enables Left/Right keyboard slide switching.
        onNodeWithContentDescription("跳到第2页").requestFocus()
        waitForIdle()
        onNodeWithContentDescription("跳到第2页").performKeyInput {
            pressKey(Key.DirectionRight)
        }
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 2 }
        onNodeWithContentDescription(items[2].title).assertExists()

        onNodeWithContentDescription("跳到第3页").requestFocus()
        waitForIdle()
        onNodeWithContentDescription("跳到第3页").performKeyInput {
            pressKey(Key.DirectionLeft)
        }
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 1 }
        onNodeWithContentDescription(items[1].title).assertExists()
    }

    @Test
    fun pagerIndicatorDotsExpose24dpTargetsAndTabSelectionSemantics() = runComposeUiTest {
        val reportedIndexes = mutableListOf<Int>()

        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputMode provides InputMode.Touch) {
                    LibraryScreen(
                        state = LibraryUiState.Content(
                            latestItems = items,
                            watchHistoryItems = emptyList(),
                            sections = emptyList(),
                        ),
                        server = server,
                        categories = emptyList(),
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onWatchHistoryClick = { _, _ -> },
                        onLibraryClick = {},
                        onCategoryVisibleChange = { _, _ -> },
                        onCategoryReorder = {},
                        frostedPageBackgroundEnabled = false,
                        onCurrentIndexChanged = { reportedIndexes += it },
                    )
                }
            }
        }

        waitForIdle()

        // Indicator Row exposes selectableGroup semantics.
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)).assertExists()

        val dot1 = onNodeWithContentDescription("跳到第1页")
        val dot2 = onNodeWithContentDescription("跳到第2页")
        val dot3 = onNodeWithContentDescription("跳到第3页")

        // All dots expose Role.Tab, >= 24dp target size, and accurate selected state.
        listOf(dot1, dot2, dot3).forEach { dot ->
            dot.assert(hasRole(Role.Tab))
            val bounds = dot.getUnclippedBoundsInRoot()
            assertTrue(bounds.width >= 24.dp, "Expected dot width >= 24.dp, got ${bounds.width}")
            assertTrue(bounds.height >= 24.dp, "Expected dot height >= 24.dp, got ${bounds.height}")
        }
        dot1.assertIsSelected()
        dot2.assertIsNotSelected()
        dot3.assertIsNotSelected()

        dot2.performClick()
        waitUntil(timeoutMillis = 30_000) { reportedIndexes.last() == 1 }

        dot1.assertIsNotSelected()
        dot2.assertIsSelected()
        dot3.assertIsNotSelected()
    }

    @Test
    fun singleItemHidesCarouselArrowsAndIndicatorDots() = runComposeUiTest {
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalInputMode provides InputMode.Touch) {
                    LibraryScreen(
                        state = LibraryUiState.Content(
                            latestItems = listOf(items.first()),
                            watchHistoryItems = emptyList(),
                            sections = emptyList(),
                        ),
                        server = server,
                        categories = emptyList(),
                        onRetry = {},
                        onRefresh = {},
                        onMediaClick = {},
                        onWatchHistoryClick = { _, _ -> },
                        onLibraryClick = {},
                        onCategoryVisibleChange = { _, _ -> },
                        onCategoryReorder = {},
                        frostedPageBackgroundEnabled = false,
                    )
                }
            }
        }

        waitForIdle()
        onNodeWithContentDescription("上一页").assertDoesNotExist()
        onNodeWithContentDescription("下一页").assertDoesNotExist()
        onNodeWithContentDescription("跳到第1页").assertDoesNotExist()
    }

    @Test
    fun carouselArrowDescriptionsFollowDisplayLanguage() = runComposeUiTest {
        var language by mutableStateOf(AppDisplayLanguage.SimplifiedChinese)

        setContent {
            MaterialTheme {
                ProvideAppDisplayLanguage(language = language) {
                    CompositionLocalProvider(LocalInputMode provides InputMode.Touch) {
                        LibraryScreen(
                            state = LibraryUiState.Content(
                                latestItems = items,
                                watchHistoryItems = emptyList(),
                                sections = emptyList(),
                            ),
                            server = server,
                            categories = emptyList(),
                            onRetry = {},
                            onRefresh = {},
                            onMediaClick = {},
                            onWatchHistoryClick = { _, _ -> },
                            onLibraryClick = {},
                            onCategoryVisibleChange = { _, _ -> },
                            onCategoryReorder = {},
                            frostedPageBackgroundEnabled = false,
                        )
                    }
                }
            }
        }

        waitForIdle()
        onNodeWithContentDescription("上一页").assertExists()
        onNodeWithContentDescription("下一页").assertExists()

        runOnIdle { language = AppDisplayLanguage.English }
        waitForIdle()
        onNodeWithContentDescription("Previous page").assertExists()
        onNodeWithContentDescription("Next page").assertExists()
    }

    private fun hasRole(role: Role) = SemanticsMatcher("role is $role") { node ->
        node.config.getOrNull(SemanticsProperties.Role) == role
    }

    /** 圆点的可访问标签写在 `clickable(onClickLabel = ...)` 上，不是 contentDescription，故自建匹配器。 */
    private fun hasClickLabel(label: String) = SemanticsMatcher("click label is \"$label\"") { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }

    private companion object {
        const val LibraryEntryKey = "library-entry"
    }
}
