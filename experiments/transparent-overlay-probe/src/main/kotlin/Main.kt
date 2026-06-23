import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.BaseTSD.LONG_PTR
import kotlinx.coroutines.delay
import javax.swing.JFrame

/**
 * Transparent Overlay Probe - 透明窗口渲染路径实证验证
 *
 * 验证目标：
 * A. 渲染后端：Skia 走 D3D/OpenGL hardware 还是 GDI raster
 * B. Owned + transparent 稳定性
 * C. 跨场景兼容性（高DPI + 多显示器）
 */
fun main() = application {
    var showOverlay by remember { mutableStateOf(false) }
    var fpsMain by remember { mutableStateOf(0f) }
    var fpsOverlay by remember { mutableStateOf(0f) }
    var testMode by remember { mutableStateOf(TestMode.ROTATING_BLOCK) }

    // 主窗口：模拟 mpv D3D11 输出
    Window(
        onCloseRequest = ::exitApplication,
        title = "Probe Main Window (模拟 mpv 输出)",
        state = rememberWindowState(width = 800.dp, height = 600.dp),
    ) {
        var mainHwnd: WinDef.HWND? by remember { mutableStateOf(null) }

        LaunchedEffect(Unit) {
            // 获取主窗口 HWND
            val frame = window as? JFrame
            if (frame != null) {
                mainHwnd = WinDef.HWND(Native.getWindowPointer(frame))
                println("主窗口 HWND: ${mainHwnd?.pointer}")
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("透明叠加窗口渲染路径验证", style = MaterialTheme.typography.h6)
            Text("主窗口 FPS: ${"%.1f".format(fpsMain)}")
            Text("Overlay 窗口 FPS: ${"%.1f".format(fpsOverlay)}")

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { testMode = TestMode.ROTATING_BLOCK }) {
                    Text("旋转色块")
                }
                Button(onClick = { testMode = TestMode.STATIC }) {
                    Text("静态画面")
                }
            }

            Button(onClick = { showOverlay = !showOverlay }) {
                Text(if (showOverlay) "隐藏 Overlay" else "显示 Overlay")
            }

            // 主窗口内容区：模拟 mpv 输出
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                when (testMode) {
                    TestMode.ROTATING_BLOCK -> {
                        RotatingContent { fps ->
                            fpsMain = fps
                        }
                    }
                    TestMode.STATIC -> {
                        StaticContent()
                        LaunchedEffect(Unit) {
                            fpsMain = 60f
                        }
                    }
                }
            }
        }

        // Overlay 窗口
        if (showOverlay && mainHwnd != null) {
            TransparentOverlayWindow(
                ownerHwnd = mainHwnd!!,
                onFpsUpdate = { fps -> fpsOverlay = fps }
            )
        }
    }
}

enum class TestMode {
    ROTATING_BLOCK,
    STATIC
}

@Composable
fun RotatingContent(onFpsUpdate: (Float) -> Unit) {
    var rotation by remember { mutableStateOf(0f) }
    var frameCount by remember { mutableStateOf(0) }
    var lastTime by remember { mutableStateOf(System.nanoTime()) }

    LaunchedEffect(Unit) {
        while (true) {
            rotation = (rotation + 2f) % 360f
            frameCount++

            val now = System.nanoTime()
            if (now - lastTime >= 1_000_000_000) {
                val fps = frameCount * 1_000_000_000f / (now - lastTime)
                onFpsUpdate(fps)
                frameCount = 0
                lastTime = now
            }

            delay(16) // ~60 FPS
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        // 模拟旋转色块
        val hue = (rotation / 360f * 360f).toInt()
        val color = Color.hsv(hue.toFloat(), 0.8f, 0.9f)

        Box(
            modifier = Modifier
                .size(200.dp)
                .background(color)
        ) {
            Text(
                text = "旋转模拟\n角度: ${"%.0f".format(rotation)}°",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
fun StaticContent() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(200.dp)
                .background(Color(0xFF2196F3))
        ) {
            Text(
                text = "静态画面",
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
fun TransparentOverlayWindow(
    ownerHwnd: WinDef.HWND,
    onFpsUpdate: (Float) -> Unit
) {
    Window(
        onCloseRequest = { /* 不允许直接关闭 */ },
        title = "Overlay",
        transparent = true,
        undecorated = true,
        state = rememberWindowState(width = 800.dp, height = 600.dp),
    ) {
        var overlayHwnd: WinDef.HWND? by remember { mutableStateOf(null) }

        LaunchedEffect(Unit) {
            val frame = window as? JFrame
            if (frame != null) {
                val hwnd = WinDef.HWND(Native.getWindowPointer(frame))
                overlayHwnd = hwnd
                println("Overlay HWND: ${hwnd.pointer}")

                val ownerPointerValue = Pointer.nativeValue(ownerHwnd.pointer)

                // 设置 owned 关系
                User32Ext.INSTANCE.SetWindowLongPtrA(
                    hwnd,
                    User32Ext.GWL_HWNDPARENT,
                    LONG_PTR(ownerPointerValue)
                )

                // 添加 WS_EX_NOACTIVATE
                val exStyle = User32Ext.INSTANCE.GetWindowLongPtrA(hwnd, User32Ext.GWL_EXSTYLE)
                User32Ext.INSTANCE.SetWindowLongPtrA(
                    hwnd,
                    User32Ext.GWL_EXSTYLE,
                    LONG_PTR(exStyle.toLong() or User32Ext.WS_EX_NOACTIVATE.toLong())
                )

                // 检查是否有 WS_EX_LAYERED
                val finalExStyle = User32Ext.INSTANCE.GetWindowLongPtrA(hwnd, User32Ext.GWL_EXSTYLE).toLong()
                val hasLayered = (finalExStyle and User32Ext.WS_EX_LAYERED.toLong()) != 0L
                println("WS_EX_LAYERED: $hasLayered")
                println("WS_EX_NOACTIVATE: ${(finalExStyle and User32Ext.WS_EX_NOACTIVATE.toLong()) != 0L}")

                // 同步位置
                syncBounds(ownerHwnd, hwnd)
            }
        }

        OverlayContent(onFpsUpdate)
    }
}

@Composable
fun OverlayContent(onFpsUpdate: (Float) -> Unit) {
    var alpha by remember { mutableStateOf(0f) }
    var frameCount by remember { mutableStateOf(0) }
    var lastTime by remember { mutableStateOf(System.nanoTime()) }

    val infiniteTransition = rememberInfiniteTransition()
    alpha = infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        )
    ).value

    LaunchedEffect(Unit) {
        while (true) {
            frameCount++

            val now = System.nanoTime()
            if (now - lastTime >= 1_000_000_000) {
                val fps = frameCount * 1_000_000_000f / (now - lastTime)
                onFpsUpdate(fps)
                frameCount = 0
                lastTime = now
            }

            delay(16) // ~60 FPS
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 底部控件条
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(100.dp)
                .background(Color.Black.copy(alpha = 0.7f * alpha))
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "▶ 播放控制区",
                    color = Color.White.copy(alpha = alpha)
                )
            }
        }

        // 顶部 Banner
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(60.dp)
                .background(Color(0xFF1976D2).copy(alpha = 0.8f * alpha))
        ) {
            Text(
                text = "正在播放...",
                color = Color.White.copy(alpha = alpha),
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

fun syncBounds(ownerHwnd: WinDef.HWND, overlayHwnd: WinDef.HWND) {
    val rect = WinDef.RECT()
    User32Ext.INSTANCE.GetClientRect(ownerHwnd, rect)

    val point = WinDef.POINT()
    point.x = rect.left
    point.y = rect.top

    // ClientToScreen 将客户区坐标转换为屏幕坐标
    if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, point)) {
        println("ClientToScreen failed")
        return
    }

    val hwndTop = WinDef.HWND(Pointer(0L)) // HWND_TOP
    User32Ext.INSTANCE.SetWindowPos(
        overlayHwnd,
        hwndTop,
        point.x,
        point.y,
        rect.right - rect.left,
        rect.bottom - rect.top,
        User32Ext.SWP_NOACTIVATE or User32Ext.SWP_NOZORDER
    )
}
