package me.paxton.yanamix.videoplayer.api

import android.view.Surface

class AndroidPlayerSurface(
    val surface: Surface,
) : PlayerSurface {
    private var destroyed = false
    private var detach: (() -> PlayerError?)? = null

    // SurfaceHolder requires native rendering to stop before surfaceDestroyed returns.
    // A queued Compose effect may run after destruction, even if the Surface object is reused.
    @Synchronized
    fun setDetachListener(listener: (() -> PlayerError?)?): Boolean {
        if (destroyed) return false
        detach = listener
        return true
    }

    fun notifyDestroyed(): PlayerError? {
        val listener = synchronized(this) {
            destroyed = true
            detach.also { detach = null }
        }
        return listener?.invoke()
    }

    override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
        platform = PlayerSurfacePlatform.Android,
        host = PlayerSurfaceHost.AndroidSurface,
    )
}
