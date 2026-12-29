package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Pointer
import com.sun.jna.Structure

/**
 * Win32 `WINDOWPOS`, shared by overlay tracking and fullscreen window subclassing.
 * Both HWND fields are pointer-sized opaque handles; keep their raw pointer values when writing
 * geometry changes back to the native message. Field order and alignment follow winuser.h.
 * Call [read] before inspecting fields and [write] after modifying them.
 */
@Structure.FieldOrder("hwnd", "hwndInsertAfter", "x", "y", "cx", "cy", "flags")
internal class WindowPos(pointer: Pointer) : Structure(pointer) {
    @JvmField var hwnd: Pointer? = null
    @JvmField var hwndInsertAfter: Pointer? = null
    @JvmField var x: Int = 0
    @JvmField var y: Int = 0
    @JvmField var cx: Int = 0
    @JvmField var cy: Int = 0
    @JvmField var flags: Int = 0
}
