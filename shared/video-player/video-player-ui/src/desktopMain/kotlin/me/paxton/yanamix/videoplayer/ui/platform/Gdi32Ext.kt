package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.win32.StdCallLibrary

/** Windows GDI APIs used to constrain the desktop player overlay window region. */
internal interface Gdi32Ext : StdCallLibrary {
    fun CreateRectRgn(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): WinDef.HRGN?

    fun DeleteObject(handle: WinDef.HRGN?): Boolean

    fun GetStockObject(fnObject: Int): WinDef.HBRUSH?

    companion object {
        val INSTANCE: Gdi32Ext = Native.load("gdi32", Gdi32Ext::class.java)

        const val BLACK_BRUSH = 4
    }
}
