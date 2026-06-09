package me.paxton.yanamix.videoplayer.api

interface PlayerSurface {
    val descriptor: PlayerSurfaceDescriptor
        get() = PlayerSurfaceDescriptor()
}

data class PlayerSurfaceDescriptor(
    val platform: PlayerSurfacePlatform = PlayerSurfacePlatform.Unknown,
    val host: PlayerSurfaceHost = PlayerSurfaceHost.Unknown,
)

@JvmInline
value class PlayerSurfaceHandle(val value: String)

data class PlayerSurfaceRequest(
    val surface: PlayerSurface,
    val preferredSize: PlayerSurfaceSize? = null,
)

data class PlayerSurfaceSize(
    val width: Int,
    val height: Int,
)
