package me.paxton.yanamix.videoplayer.ui

import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import java.lang.reflect.Method

internal data class ProbeDimension(
    val width: Int?,
    val height: Int?,
    val raw: String?,
    val error: String?,
) {
    fun toFields(prefix: String): Map<String, Any?> = mapOf(
        "${prefix}Width" to width,
        "${prefix}Height" to height,
        "${prefix}Raw" to raw,
        "${prefix}Error" to error,
    )
}

internal fun Class<*>.overlayBridgeField(name: String): java.lang.reflect.Field {
    var current: Class<*>? = this
    while (current != null) {
        try {
            return current.getDeclaredField(name).apply { isAccessible = true }
        } catch (_: NoSuchFieldException) {
            current = current.superclass
        }
    }
    error("Field $name not found in ${this.name}")
}

internal fun Class<*>.overlayBridgeMethod(name: String, vararg parameterTypes: Class<*>): Method =
    getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }

internal fun logOverlayBridgeError(message: String, cause: Throwable?) {
    System.err.println("[Yanamix overlay][error] $message")
    cause?.printStackTrace(System.err)
}

internal fun pointerValue(hwnd: WinDef.HWND): Long =
    Pointer.nativeValue(hwnd.pointer)
