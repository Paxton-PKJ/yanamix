package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 全内容页三端手动刷新的共享承载组件（ADR-0043，落地 ADR-0041 §5）。
 *
 * 各内容页在其**内容态（Content）**的可滚动根外包一层本组件，传入 [onRefresh]（调 holder 的 `forceRefresh()`）
 * 与 [isRefreshing]（holder 的刷新叠加态）。组件内部按 [LocalInputMode] 分派三端交互，callers 不感知平台差异：
 *
 * - [InputMode.Touch]（移动 + 触摸）→ Material3 [PullToRefreshBox] 下拉刷新，落在传入内容的滚动容器上。
 *   触控端**不额外**加浮层刷新图标（下拉即入口）。
 * - [InputMode.Pointer]（桌面）→ 捕获 `Key.F5` 触发 [onRefresh]。
 * - [InputMode.Remote]（TV）→ 捕获 `Key.Menu` 触发 [onRefresh]。
 *
 * 刷新按钮落点（ADR-0043 v1.1，中变更）：不再统一在内容区右上角浮层。改为**由各页面自行摆放**内嵌式刷新
 * 按钮（媒体库嵌入 logo 胶囊右侧分区、收藏/聚合历史与页面标题同行），页面自行渲染公开的 [YanamixRefreshButton]
 * 并传 `showOverlayButton = false` 抑制本组件默认浮层；无自定义落点的页面仍保留右上角浮层（[Alignment.TopEnd]）
 * 作为默认行为。搜索页无需刷新，直接不包裹本组件。图标点击与键位走同一 [onRefresh] 路径。
 *
 * 键事件为何落在本组件而非 App.kt 根级（ADR-0043）：本组件组合于各 Screen 的 `NavDisplay` entry **内部**，
 * 仅在该页可见时存在。`onPreviewKeyEvent` 在隧道阶段从焦点根向下传播，故只要本组件是当前聚焦元素的祖先
 * （或自身持焦），即可先于页面内元素拿到按键——天然限定「当前可见页」，无需根级派发或全局注册表。
 * 为兜住「页面内无其它可聚焦元素」的情形（如桌面静态详情页），本组件自身 [focusable] 并在出现时请求焦点。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YanamixRefreshablePage(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    showOverlayButton: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    when (LocalInputMode.current) {
        InputMode.Touch -> {
            // 触控：下拉刷新即入口，不叠加可见图标。
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = modifier.fillMaxSize(),
                content = content,
            )
        }

        InputMode.Pointer, InputMode.Remote -> {
            val inputMode = LocalInputMode.current
            // 指针 / 遥控：键位（F5 / 菜单）+ 右上角浮层图标，二者走同一 onRefresh。
            val triggerKey = when (inputMode) {
                InputMode.Remote -> Key.Menu
                else -> Key.F5
            }
            // 仅指针端（桌面静态页）在根 Box 上主动取焦以承接 F5；
            // 遥控端（TV）不得把初始焦点抢到不可见的根 Box，保持自然落焦到首个可交互控件，
            // 同时祖先 Box 的 onPreviewKeyEvent 在隧道阶段仍能拦截子节点冒泡的 Key.Menu。
            val pointerFocusModifier = if (inputMode == InputMode.Pointer) {
                val focusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    focusRequester.requestFocus()
                }
                Modifier
                    .focusRequester(focusRequester)
                    .focusable()
            } else {
                Modifier
            }
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .then(pointerFocusModifier)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyUp && event.key == triggerKey) {
                            onRefresh()
                            true
                        } else {
                            // 其它键不消费，继续向页面内元素传播（不干扰既有焦点 / 按键处理）。
                            false
                        }
                    },
            ) {
                content()
                if (showOverlayButton) {
                    YanamixRefreshButton(
                        isRefreshing = isRefreshing,
                        onRefresh = onRefresh,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(spacingS),
                    )
                }
            }
        }
    }
}

/**
 * 可复用的刷新图标按钮（ADR-0043 v1.1）。刷新中显示进度指示并禁用点击，避免重复触发。
 *
 * 既作为 [YanamixRefreshablePage] 指针 / 遥控端的默认右上角浮层，也供各页面自行摆放到内嵌落点
 * （媒体库 logo 胶囊分区、收藏 / 聚合历史标题同行）。摆放页面须给 [YanamixRefreshablePage] 传
 * `showOverlayButton = false` 以避免与默认浮层重复渲染。
 */
@Composable
fun YanamixRefreshButton(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color? = null,
) {
    val label = contentDescription ?: appStringResource(AppStrings.common_refresh)
    YanamixIconButton(
        onClick = onRefresh,
        contentDescription = label,
        modifier = modifier,
        enabled = !isRefreshing,
        tint = tint,
    ) {
        AnimatedContent(
            targetState = isRefreshing,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            contentAlignment = Alignment.Center,
            label = "refreshButtonContent",
        ) { refreshing ->
            if (refreshing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
            } else {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                )
            }
        }
    }
}
