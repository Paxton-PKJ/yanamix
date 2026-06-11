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

class DesktopOpenGlPlayerSurface(
    val renderTarget: DesktopOpenGlRenderTarget,
) : PlayerSurface {
    override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
        platform = PlayerSurfacePlatform.Desktop,
        host = PlayerSurfaceHost.DesktopOpenGlRenderTarget,
    )
}

interface DesktopOpenGlRenderTarget {
    val id: String
    val size: PlayerSurfaceSize?

    fun dispatchOnRenderThread(block: () -> Unit)
}
