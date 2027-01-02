package me.paxton.yanamix.ui.foundation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException

internal const val PortraitDrawerOverlayLayerPriority = 0
internal const val SideSheetOverlayLayerPriority = 1

private data class ActiveModalOverlayEntry(
    val token: Any,
    val layerPriority: Int,
    val onEscape: (() -> Unit)? = null,
)

/**
 * 导航壳作用域内的活跃模态覆盖层登记表。
 *
 * 用于在不把覆盖层拆出 `LocalNavigationFrosted` / `LocalFrostedPageBackground` 组合树的前提下，
 * 追踪当前打开的模态覆盖层（竖屏 Drawer、overlay 槽位中的 [YanamixSideSheet] 等）：
 * - [hasActiveOverlay] 为真时，导航壳自动把底层 `Scaffold` 标为不可聚焦且对无障碍隐藏；
 * - [isTopmost] 按层级优先级与打开顺序判定顶层覆盖层，保证叠层场景下 `Key.Escape` 与焦点归属顶层。
 */
@Stable
internal class ModalOverlayRegistry {
    private val entries = mutableStateListOf<ActiveModalOverlayEntry>()

    val hasActiveOverlay: Boolean by derivedStateOf { entries.isNotEmpty() }

    fun isTopmost(token: Any): Boolean {
        val maxPriority = entries.maxOfOrNull { it.layerPriority } ?: return true
        val topEntry = entries.lastOrNull { it.layerPriority == maxPriority } ?: return true
        return topEntry.token === token
    }

    fun register(token: Any, layerPriority: Int, onEscape: (() -> Unit)? = null) {
        entries.removeAll { it.token === token }
        entries.add(
            ActiveModalOverlayEntry(
                token = token,
                layerPriority = layerPriority,
                onEscape = onEscape,
            ),
        )
    }

    fun tryDismissTopmost(): Boolean {
        val maxPriority = entries.maxOfOrNull { it.layerPriority } ?: return false
        val topEntry = entries.lastOrNull { it.layerPriority == maxPriority } ?: return false
        val handler = topEntry.onEscape ?: return false
        handler()
        return true
    }

    fun unregister(token: Any) {
        entries.removeAll { it.token === token }
    }
}

internal val LocalModalOverlayRegistry = staticCompositionLocalOf<ModalOverlayRegistry?> { null }

/**
 * 当存在活跃模态覆盖层时，把底层内容子树从焦点遍历与无障碍树中隔离。
 */
internal fun Modifier.modalOverlayBackgroundIsolation(isolated: Boolean): Modifier =
    if (isolated) {
        this
            .clearAndSetSemantics { hideFromAccessibility() }
            .focusProperties {
                canFocus = false
                onEnter = { cancelFocusChange() }
            }
            .focusGroup()
    } else {
        this
    }

/**
 * foundation 共用的树内模态覆盖层容器（被 [YanamixSideSheet] 与 [YanamixNavigationScaffold] 竖屏 Drawer 复用）。
 *
 * 保持在调用方组合树内部渲染以继承毛玻璃上下文，同时统一提供：
 * - 带无障碍语义与点击标签的遮罩（替代仅指针手势）；
 * - 顶层 `Key.Escape`（`KeyEventType.KeyDown`）预览拦截与自定义优先处理（如先退出侧边栏排序）；
 * - 打开时把焦点移入可聚焦面板容器（空态 / 加载态同样持有焦点）；
 * - 面板内顺序焦点约束（Tab / Shift+Tab / 方向键不穿透到底层 `Scaffold`）；
 * - 关闭后安全归还焦点至触发控件（触发控件已卸载时静默忽略）。
 */
@Composable
internal fun YanamixInTreeModalOverlay(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    scrimContentDescription: String,
    layerPriority: Int,
    modifier: Modifier = Modifier,
    panelModifier: Modifier = Modifier,
    panelAlignment: Alignment = Alignment.TopStart,
    panelEnter: EnterTransition = slideInHorizontally(initialOffsetX = { width -> -width }) + fadeIn(),
    panelExit: ExitTransition = slideOutHorizontally(targetOffsetX = { width -> -width }) + fadeOut(),
    restoreFocusRequester: FocusRequester? = null,
    onPreviewEscape: (() -> Boolean)? = null,
    panelContent: @Composable BoxScope.() -> Unit,
) {
    val registry = LocalModalOverlayRegistry.current
    val overlayToken = remember { Any() }
    val panelFocusRequester = remember { FocusRequester() }
    val latestVisible = rememberUpdatedState(visible)
    val latestOnDismissRequest = rememberUpdatedState(onDismissRequest)
    val latestOnPreviewEscape = rememberUpdatedState(onPreviewEscape)
    val latestRestoreFocusRequester = rememberUpdatedState(restoreFocusRequester)

    DisposableEffect(registry, overlayToken, visible, layerPriority) {
        if (visible) {
            registry?.register(overlayToken, layerPriority) {
                val handledByCustom = latestOnPreviewEscape.value?.invoke() == true
                if (!handledByCustom) {
                    latestOnDismissRequest.value()
                }
            }
        }
        onDispose {
            registry?.unregister(overlayToken)
        }
    }

    val isTopmost by remember(registry, overlayToken) {
        derivedStateOf { registry == null || registry.isTopmost(overlayToken) }
    }
    val latestIsTopmost = rememberUpdatedState(isTopmost)

    var wasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            wasVisible = true
        } else if (wasVisible) {
            wasVisible = false
            // 等一帧让底层 Scaffold 解除 modalOverlayBackgroundIsolation 后再归还焦点。
            withFrameNanos {}
            latestRestoreFocusRequester.value?.let { requester ->
                try {
                    requester.requestFocus()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: IllegalStateException) {
                    // 宿主焦点节点尚未完成附着或已卸载时忽略。
                }
            }
        }
    }

    val isObscuredByHigherOverlay = visible && !isTopmost

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            val scrimInteractionSource = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PortraitNavigationScrimColor)
                    .modalOverlayBackgroundIsolation(isObscuredByHigherOverlay)
                    .focusProperties { canFocus = false }
                    .clickable(
                        enabled = visible && isTopmost,
                        interactionSource = scrimInteractionSource,
                        indication = null,
                        onClickLabel = scrimContentDescription,
                        role = Role.Button,
                        onClick = { latestOnDismissRequest.value() },
                    )
                    .semantics {
                        contentDescription = scrimContentDescription
                    },
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = panelEnter,
            exit = panelExit,
            modifier = Modifier.align(panelAlignment),
        ) {
            LaunchedEffect(visible, isTopmost) {
                if (visible && isTopmost) {
                    withFrameNanos {}
                    try {
                        panelFocusRequester.requestFocus()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: IllegalStateException) {
                        // 弹窗节点尚未完成附着时忽略。
                    }
                }
            }
            Box(
                modifier = panelModifier
                    .modalOverlayBackgroundIsolation(isObscuredByHigherOverlay)
                    .onPreviewKeyEvent { event ->
                        if (
                            latestVisible.value &&
                            latestIsTopmost.value &&
                            event.type == KeyEventType.KeyDown &&
                            event.key == Key.Escape
                        ) {
                            val handledByCustom = latestOnPreviewEscape.value?.invoke() == true
                            if (!handledByCustom) {
                                latestOnDismissRequest.value()
                            }
                            true
                        } else {
                            false
                        }
                    }
                    .focusProperties {
                        onExit = {
                            if (latestVisible.value && latestIsTopmost.value) {
                                cancelFocusChange()
                            }
                        }
                    }
                    .focusGroup()
                    .focusRequester(panelFocusRequester)
                    .focusable(enabled = visible && isTopmost),
                content = panelContent,
            )
        }
    }
}
