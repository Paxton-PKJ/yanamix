package me.paxton.yanamix.videoplayer.api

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
