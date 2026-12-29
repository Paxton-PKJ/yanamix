package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * side sheet 面板宽度。取自 ADR-0072 决策 E：比侧边栏展开宽 `SideNavigationExpandedWidth = 220.dp`
 * （`YanamixNavigationScaffold.kt:214`）宽，因为队列行要在一行里放下标题 + 类型/季集 + 服务器名，
 * 220.dp 塞不下三列。宽度**不随形态变化**（横竖屏同一取值）。
 */
internal val SideSheetWidth = 360.dp

/** 面板节点 tag，供渲染测试断言宽度 / 高度；不作为业务定位入口。 */
internal const val SideSheetPanelTestTag = "yanamix-side-sheet-panel"

/**
 * 通用**左侧覆盖层**容器：一份 [open] 状态 + 整窗遮罩 + 左滑入面板。
 *
 * 本组件**不认识任何业务**——它不读队列、不认 badge、不管返回键、不管导航切换。调用方（app-shell）
 * 只负责在合适的时机把 [open] 置真/置假，并决定什么时候该关（返回键、导航切换自动关闭都属调用方，
 * 不在本组件内）。面板内容经 [content] 注入。
 *
 * 形状**逐项沿用竖屏 Drawer 展开态的既有覆盖层做法**（`YanamixNavigationScaffold.kt:677-704`），
 * 以保证「侧边栏」与「side sheet」两层覆盖层的手感与几何一致：
 * - 遮罩：`AnimatedVisibility(fadeIn/fadeOut)` + `Box.fillMaxSize().background(PortraitNavigationScrimColor)`
 *   ——复用的是**同一个颜色常量**（`:230` 由 private 放宽为 internal），不复制一份，避免两份浅灰各自漂移。
 * - 面板：`AnimatedVisibility(slideInHorizontally({ -it }) + fadeIn(), slideOutHorizontally({ -it }) + fadeOut())`，
 *   对齐 [Alignment.TopStart]（左缘滑入）。
 * - 覆盖整窗（含底部导航栏）：调用方需把本组件放在导航壳**之上**渲染，否则底部栏会盖住遮罩。
 *
 * **不做拖动关闭。** 竖屏 Drawer 的 `portraitNavigationDragOffsetPx`（`:464`）拖动机制**没有搬过来**：
 * sheet 是先有 ADR-0072 形态决策、后有实现，拖动关闭不在该决策列出的属性里；在真机走查（.5）确认
 * 该手势确实是用户预期之前，不先加一条需要自己维护偏移量、回弹与取消语义的输入路径。若 .5 后确认要加，
 * 再按 Drawer 的既有形状补齐（ADR-0072 修订表已登记）。
 *
 * @param open 是否展开。只有这一份状态——横竖屏共用，不做「横屏一份、竖屏一份」。
 * @param onDismissRequest 点击遮罩时的回调（不含返回键；返回键由调用方经 systemBackHandler 处理）。
 * @param scrimContentDescription 遮罩的无障碍描述。**本组件不提供默认值**：文案一律由调用方按
 *   当前应用展示语言提供（foundation 不硬编码任何用户可见文本，见 AGENTS.md 的 i18n 前提）。
 */
@Composable
fun YanamixSideSheet(
    open: Boolean,
    onDismissRequest: () -> Unit,
    scrimContentDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 回调经 rememberUpdatedState 读取（同 SideNavigation 的 latestOnBackgroundTap，`:1305`）：
    // pointerInput(Unit) 只在首次组合建立手势协程，直接捕获参数会一直调用组合首帧那个 lambda。
    val latestOnDismissRequest = rememberUpdatedState(onDismissRequest)
    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = open,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PortraitNavigationScrimColor)
                    .pointerInput(Unit) {
                        detectTapGestures { latestOnDismissRequest.value() }
                    }
                    .semantics {
                        contentDescription = scrimContentDescription
                    },
            )
        }
        AnimatedVisibility(
            visible = open,
            enter = slideInHorizontally(initialOffsetX = { width -> -width }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { width -> -width }) + fadeOut(),
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            Surface(
                modifier = Modifier
                    .width(SideSheetWidth)
                    .fillMaxHeight()
                    .testTag(SideSheetPanelTestTag)
                    // 面板质感跟随**侧边栏**（ADR-0072 决策 E v1.6）：非毛玻璃 = 不透明抬升面，
                    // 与 SideNavigation 的 `surface + tonalElevation = 1.dp`
                    // （`YanamixNavigationScaffold.kt:1374`）逐字等价；毛玻璃 = 侧边栏同强度的
                    // `background @ sidebarScrimAlpha` 遮罩，透出下方整窗模糊底 ⇒ 两层相邻覆盖层
                    // 始终同一质感。复用 `Modifier.navigationOverlaySurface`（媒体库页服务器胶囊
                    // 用的是同一套），不复制第二份公式。
                    //
                    // 该 modifier 读 `LocalNavigationFrosted`（private），只在导航壳的 `overlay` 槽位
                    // 之内有效。本组件若被放回导航壳**外层**，它会静默退回默认上下文（alpha = 0）⇒
                    // 面板变回纯色平面，**不报错**。故 App.kt 的接线位置是这条质感契约的一部分。
                    .navigationOverlaySurface(
                        shape = RectangleShape,
                        baseColor = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp),
                    ),
                // 底色由上面那层绘制承担，Surface 自身必须透明：两层同画会把抬升色与磨砂遮罩叠两次。
                color = Color.Transparent,
                // 原来 `Surface(color = surface)` 的 `contentColorFor(surface)` 结果就是 onSurface；
                // 色改透明后拿不到色板命中项，故显式写死，保证非毛玻璃观感逐字不变。
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .statusBarsPadding(),
                    content = content,
                )
            }
        }
    }
}
