package me.paxton.yanamix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import me.paxton.yanamix.appshell.PlatformDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.appshell.YanamixApp
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.desktop.desktopPlatformModule
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalOrientationUi
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.backend.mpv.mpvPlayerBackendModule
import me.paxton.yanamix.window.CaptionRect
import me.paxton.yanamix.window.WindowsCaptionHitState
import me.paxton.yanamix.window.installWindowsCustomTitleBar
import java.awt.Dimension

private val DesktopMinimumWindowSize = Dimension(360, 480)
private val DesktopCaptionButtonHeight = 32.dp
private val DesktopCaptionButtonWidth = 48.dp
private val DesktopCaptionCloseHoverColor = Color(0xFFC42B1C)
// 最小化 / 最大化（还原）按钮的悬停高亮不透明度：用 onSurface 叠加表达系统风格的灰色 hover，
// 跟随浅色 / 深色主题自动反色，比固定 10% 黑更清晰可见（点 3）。
private const val DesktopCaptionButtonHoverAlpha = 0.12f

// 标题可拖拽区为左上角导航控件固定让出的水平区域（见 ADR-0020 的几何命中方案）。
// 取值需覆盖 shared/ui/foundation `YanamixNavigationScaffold` 中锚定在左上角的导航控件：
// - 竖屏：浮层导航按钮 `PortraitNavigationActionSize` = 48dp，留 56dp 含间距。
// - 横屏：左侧栏展开宽度 `SideNavigationExpandedWidth` = 220dp（侧栏顶部为整宽展开/收起控件，
//   故让位区取展开宽度，避免拖拽区覆盖该可点击控件）。横屏页面返回入口已移出侧栏、改为内容区
//   左上角浮层（见 ADR-0022）；该浮层锚定在 `contentTopInset`（标题栏高度）之下、落在标题
//   拖拽带以外，无需额外让位。
private val PortraitNavReservedWidth = 56.dp
private val LandscapeNavReservedWidth = 220.dp

// Segoe Fluent Icons 私有区字形：最小化 / 最大化 / 还原 / 关闭。
private const val GlyphMinimize = ""
private const val GlyphMaximize = ""
private const val GlyphRestore = ""
private const val GlyphClose = ""

@OptIn(ExperimentalTextApi::class)
private val WindowsCaptionIconFont = FontFamily("Segoe Fluent Icons")

fun main() = application {
    val windowState = rememberWindowState()
    // 保留标准（非 undecorated）窗口框架：让 DWM 继续提供最小化/最大化/还原动画、Aero Snap、
    // 阴影与原生边缘缩放；标题栏的隐藏与拖拽/缩放命中改由自定义窗口过程接管（见 ADR-0020）。
    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = "Yanamix",
    ) {
        // The adaptive UI spec requires desktop to shrink to a half-screen portrait phone baseline.
        // Keeping the minimum width below the compact breakpoint lets Diagnostics verify Compact / PortraitUi.
        window.minimumSize = DesktopMinimumWindowSize

        val hitState = remember { WindowsCaptionHitState() }
        DisposableEffect(window) {
            val handle = try {
                installWindowsCustomTitleBar(window, hitState)
            } catch (t: Throwable) {
                // 显式暴露失败原因而非静默吞掉：接管失败时窗口回退为系统标准标题栏（可见、可用），
                // 不伪造成功，也不让应用崩溃。
                System.err.println("安装 Windows 自定义标题栏失败，回退系统标题栏：${t.message}")
                t.printStackTrace()
                null
            }
            onDispose { handle?.close() }
        }

        val platformModule = remember { desktopPlatformModule() }
        val datasourceModule = remember { embyDatasourceModule() }
        val playerBackendModule = remember { mpvPlayerBackendModule() }
        YanamixApp(
            platformModule = platformModule,
            datasourceModule = datasourceModule,
            playerBackendModule = playerBackendModule,
            playerBackendDiagnosticsConfig = PlayerBackendDiagnosticsConfig.mpv(),
            platformDiagnosticsConfig = PlatformDiagnosticsConfig.desktop(),
            inputMode = InputMode.Pointer,
            uiFormFactor = UiFormFactor.Desktop,
            // 为页面内容预留与窗口控制按钮等高的顶部安全区，避免内容与右上角控制组件重合（点 4）。
            windowContentTopPadding = DesktopCaptionButtonHeight,
            windowOverlay = {
                DesktopWindowOverlay(
                    windowState = windowState,
                    hitState = hitState,
                    onMinimize = { windowState.isMinimized = true },
                    onToggleMaximize = {
                        windowState.placement = if (windowState.placement == WindowPlacement.Maximized) {
                            WindowPlacement.Floating
                        } else {
                            WindowPlacement.Maximized
                        }
                    },
                    onClose = ::exitApplication,
                )
            },
        )
    }
}

@Composable
private fun DesktopWindowOverlay(
    windowState: WindowState,
    hitState: WindowsCaptionHitState,
    onMinimize: () -> Unit,
    onToggleMaximize: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val orientation = LocalOrientationUi.current
    // 上报标题可拖拽区几何：顶部高度对齐控制按钮行高，左侧让位区按竖屏/横屏切换。
    val captionHeightPx = with(density) { DesktopCaptionButtonHeight.toPx() }
    val leftInsetPx = with(density) {
        when (orientation) {
            OrientationUi.PortraitUi -> PortraitNavReservedWidth
            OrientationUi.LandscapeUi -> LandscapeNavReservedWidth
        }.toPx()
    }
    SideEffect {
        hitState.captionHeightPx = captionHeightPx
        hitState.leftInsetPx = leftInsetPx
    }

    // 收集三个控制按钮的窗口坐标矩形，供窗口过程把按钮区域判为客户区（保持可点击）。
    // onGloballyPositioned 写入发生在布局阶段，不保证触发只在 composition 后运行的 SideEffect；
    // 因此每次按钮矩形变化时直接发布到 hitState，避免窗口过程一直读取到空矩形。
    val buttonRects = remember { mutableMapOf<String, CaptionRect>() }
    fun updateButtonRect(key: String, rect: CaptionRect) {
        buttonRects[key] = rect
        hitState.buttonRects = buttonRects.values.toList()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 上报 Compose 覆盖层根尺寸（Compose 像素），供窗口过程把物理客户区命中坐标按实测比例
            // 换算回 Compose 像素，确保高 DPI 缩放下控制按钮命中与 boundsInWindow 几何一致、可点击。
            .onGloballyPositioned { coordinates ->
                hitState.sceneWidthPx = coordinates.size.width.toFloat()
                hitState.sceneHeightPx = coordinates.size.height.toFloat()
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DesktopCaptionButton(
                glyph = GlyphMinimize,
                contentDescription = "最小化窗口",
                onBoundsChanged = { updateButtonRect("min", it) },
                onClick = onMinimize,
            )
            DesktopCaptionButton(
                glyph = if (windowState.placement == WindowPlacement.Maximized) GlyphRestore else GlyphMaximize,
                contentDescription = if (windowState.placement == WindowPlacement.Maximized) {
                    "还原窗口"
                } else {
                    "最大化窗口"
                },
                onBoundsChanged = { updateButtonRect("max", it) },
                onClick = onToggleMaximize,
            )
            DesktopCaptionButton(
                glyph = GlyphClose,
                contentDescription = "关闭窗口",
                isClose = true,
                onBoundsChanged = { updateButtonRect("close", it) },
                onClick = onClose,
            )
        }
    }
}

@Composable
private fun DesktopCaptionButton(
    glyph: String,
    contentDescription: String,
    onBoundsChanged: (CaptionRect) -> Unit,
    isClose: Boolean = false,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val backgroundColor = when {
        hovered && isClose -> DesktopCaptionCloseHoverColor
        hovered -> MaterialTheme.colorScheme.onSurface.copy(alpha = DesktopCaptionButtonHoverAlpha)
        else -> Color.Transparent
    }
    val contentColor = if (hovered && isClose) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = Modifier
            .width(DesktopCaptionButtonWidth)
            .height(DesktopCaptionButtonHeight)
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                onBoundsChanged(CaptionRect(bounds.left, bounds.top, bounds.right, bounds.bottom))
            }
            .background(backgroundColor)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            fontFamily = WindowsCaptionIconFont,
            fontSize = 10.sp,
            color = contentColor,
        )
    }
}
