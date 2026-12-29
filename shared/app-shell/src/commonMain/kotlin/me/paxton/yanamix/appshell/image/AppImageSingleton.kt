package me.paxton.yanamix.appshell.image

import androidx.compose.runtime.RememberObserver
import coil3.ImageLoader
import coil3.SingletonImageLoader

/**
 * App compositions exclusively register Coil's singleton on their UI composition thread.
 * Installation precedes child composition, whose Coil defaults can synchronously call get().
 * A forgotten/abandoned registration removes only itself; an older disposal cannot clear a
 * newer owner. Abandoned composition restores the still-live previous registration.
 * Resource shutdown belongs to AppImageRuntimeOwner, never to Coil's singleton registry.
 */
@OptIn(coil3.annotation.DelicateCoilApi::class)
internal class AppImageSingletonRegistration(private val loader: ImageLoader) : RememberObserver {
    private var closed = false

    init {
        registrations += this
        SingletonImageLoader.setUnsafe(loader)
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = close()
    override fun onAbandoned() = close()

    fun close() {
        if (closed) return
        closed = true
        val wasCurrent = registrations.lastOrNull() === this
        registrations.remove(this)
        if (wasCurrent) {
            val previous = registrations.lastOrNull()
            if (previous == null) SingletonImageLoader.reset()
            else SingletonImageLoader.setUnsafe(previous.loader)
        }
    }

    private companion object {
        val registrations = mutableListOf<AppImageSingletonRegistration>()
    }
}
