package me.paxton.yanamix.videoplayer.api

import android.view.Surface

class AndroidPlayerSurface(
    val surface: Surface,
) : PlayerSurface {
    override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
        platform = PlayerSurfacePlatform.Android,
        host = PlayerSurfaceHost.AndroidSurface,
    )
}
