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
