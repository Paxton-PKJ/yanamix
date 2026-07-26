package me.paxton.yanamix.videoplayer.api

import java.awt.Component

class DesktopChildWindowPlayerSurface(
    val component: Component,
) : PlayerSurface {
    override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
        platform = PlayerSurfacePlatform.Desktop,
        host = PlayerSurfaceHost.DesktopChildWindow,
    )
}

/**
 * 桌面端 Compose 画布渲染 surface（MediaMP mpv Render API 后端）。
 *
 * 与 [DesktopChildWindowPlayerSurface] 不同，此路径没有独立的 native HWND：视频帧由后端的
 * native 渲染线程写入共享 GPU 纹理环，再由后端提供的视频 Composable 在主窗口的 Compose 场景
 * 内直接绘制。因此该 surface 仅是 bindSurface 协议的描述符标记（宿主声明"画布已进入组合"），
 * 不携带任何平台窗口引用；真正的渲染绑定发生在视频 Composable 的组合生命周期内。
 */
class DesktopComposeCanvasPlayerSurface : PlayerSurface {
    override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
        platform = PlayerSurfacePlatform.Desktop,
        host = PlayerSurfaceHost.DesktopComposeCanvas,
    )
}
