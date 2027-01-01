package me.paxton.yanamix.videoplayer.ui.platform

import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary

/** Windows Kernel32 API used to keep the display / system awake during playback. */
internal interface Kernel32Ext : StdCallLibrary {
    /**
     * Informs the system that state is in use, preventing the display / system idle timeout.
     * Returns the previous EXECUTION_STATE, or 0 on failure.
     */
    fun SetThreadExecutionState(esFlags: Int): Int

    companion object {
        val INSTANCE: Kernel32Ext by lazy {
            Native.load("kernel32", Kernel32Ext::class.java)
        }

        const val ES_CONTINUOUS = -0x80000000 // 0x80000000 as signed int
        const val ES_SYSTEM_REQUIRED = 0x00000001
        const val ES_DISPLAY_REQUIRED = 0x00000002
    }
}
