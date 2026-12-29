package me.paxton.yanamix.danmaku

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary

/** Diagnostic read of DWM's composition clock; never consulted by the danmaku motion clock.
 * SDK10.0.19041 dwmapi.h DWM_TIMING_INFO under pshpack1: 292 bytes; offsets below are that packed layout.
 * HWND is NULL as required since Windows 8.1, so values describe DWM composition, which on a
 * multi-monitor desktop is not guaranteed to be the window's own monitor.
 */
internal object DwmCompositionTiming {
    const val SIZE = 292
    private const val RATE_REFRESH_NUMERATOR = 4
    private const val RATE_REFRESH_DENOMINATOR = 8
    private const val QPC_REFRESH_PERIOD = 12
    private const val QPC_VBLANK = 28
    private const val REFRESH_COUNT = 36

    class Sample(val hresult: Int, val qpcVBlank: Long, val qpcRefreshPeriod: Long, val refreshCount: Long,
        val rateNumerator: Int, val rateDenominator: Int)

    internal interface Dwm : StdCallLibrary {
        fun DwmGetCompositionTimingInfo(hwnd: Pointer?, info: Pointer): Int
        companion object { val instance: Dwm by lazy { Native.load("dwmapi", Dwm::class.java) } }
    }

    /** One buffer per caller thread; the pulse driver owns a single native waiter thread. */
    class Reader {
        private val buffer = Memory(SIZE.toLong())

        fun read(): Sample {
            buffer.clear()
            buffer.setInt(0, SIZE)
            val hr = Dwm.instance.DwmGetCompositionTimingInfo(null, buffer)
            return if (hr < 0) Sample(hr, 0L, 0L, 0L, 0, 0) else Sample(hr, buffer.getLong(QPC_VBLANK.toLong()),
                buffer.getLong(QPC_REFRESH_PERIOD.toLong()), buffer.getLong(REFRESH_COUNT.toLong()),
                buffer.getInt(RATE_REFRESH_NUMERATOR.toLong()), buffer.getInt(RATE_REFRESH_DENOMINATOR.toLong()))
        }
    }
}
