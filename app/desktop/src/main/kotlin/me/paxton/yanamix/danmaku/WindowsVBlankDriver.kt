package me.paxton.yanamix.danmaku

import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.BaseTSD
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Name
import jdk.jfr.StackTrace
import me.paxton.yanamix.diagnostics.GcQpcLibrary

@Name("yanamix.DanmakuDisplayPulse")
@Enabled(false)
@StackTrace(false)
internal class DanmakuDisplayPulseEvent : Event() {
    @JvmField var sourceId = 0L
    @JvmField var monitorId = 0L
    @JvmField var waitStartNano = 0L
    @JvmField var signalNano = 0L
    @JvmField var failed = false
    // Diagnostic-only additions, sampled only while this event is recorded. wakeQpc is read right after
    // WaitForVBlank returns; dwm* is DWM's composition timing read immediately afterwards (HRESULT kept).
    @JvmField var wakeQpc = 0L
    @JvmField var dwmHresult = 0
    @JvmField var dwmQpcVBlank = 0L
    @JvmField var dwmQpcRefreshPeriod = 0L
    @JvmField var dwmRefreshCount = 0L
    @JvmField var dwmRateNumerator = 0
    @JvmField var dwmRateDenominator = 0
    @JvmField var dwmReadNanos = 0L
    // IDXGIOutput::GetFrameStatistics of the waited output; DWM's clock may follow another monitor's rate.
    @JvmField var outputStatsHresult = 0
    @JvmField var outputSyncQpc = 0L
    @JvmField var outputSyncRefreshCount = 0
}

/** Emitted when the waiter (re)selects an output; enumerates every DXGI adapter/output once per selection. */
@Name("yanamix.DanmakuDisplayOutput")
@Enabled(false)
@StackTrace(false)
internal class DanmakuDisplayOutputEvent : Event() {
    @JvmField var sourceId = 0L
    @JvmField var monitorId = 0L
    @JvmField var adapterIndex = 0
    @JvmField var adapterDescription = ""
    @JvmField var vendorId = 0
    @JvmField var deviceId = 0
    @JvmField var adapterFlags = 0
    @JvmField var dedicatedVideoMemory = 0L
    @JvmField var luidHigh = 0
    @JvmField var luidLow = 0
    @JvmField var outputIndex = -1
    @JvmField var outputName = ""
    @JvmField var attached = false
    @JvmField var left = 0
    @JvmField var top = 0
    @JvmField var right = 0
    @JvmField var bottom = 0
    @JvmField var selected = false
}

/** SDK10.0.19041 dxgi.h ABI: IDXGIFactory1 slot12 EnumAdapters1; IDXGIAdapter slot7 EnumOutputs,
 * IDXGIAdapter1 slot10 GetDesc1; IDXGIOutput slot7 GetDesc, slot10 WaitForVBlank, slot18 GetFrameStatistics.
 * HWND selects its current monitor on every wait; no primary-monitor/Hz assumption.
 */
internal class WindowsVBlankDriver(private val window: WinDef.HWND, private val sourceId: Long) : BlockingFramePulse {
    private var output: ComPointer? = null
    private var monitorId = 0L
    private var comInitialized = false
    private val qpc by lazy { Native.load("kernel32", GcQpcLibrary::class.java) }
    private val qpcValue = LongByReference()
    private val dwm by lazy { DwmCompositionTiming.Reader() }
    private val frameStatistics by lazy { FrameStatistics() }

    init {
        check(System.getProperty("os.name").startsWith("Windows"))
        check(OutputDesc().size() == if (Native.POINTER_SIZE == 8) 96 else 92) { "DXGI_OUTPUT_DESC ABI mismatch" }
        check(AdapterDesc1().size() == if (Native.POINTER_SIZE == 8) 312 else 304) { "DXGI_ADAPTER_DESC1 ABI mismatch" }
        check(FrameStatistics().size() == 32) { "DXGI_FRAME_STATISTICS ABI mismatch" }
        checkHr(Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, 0).toInt())
        comInitialized = true
    }

    override fun awaitPulse(): Long {
        val monitor = checkNotNull(User32.INSTANCE.MonitorFromWindow(window, WinUser.MONITOR_DEFAULTTONEAREST)) {
            "MonitorFromWindow returned no monitor"
        }
        val id = Pointer.nativeValue(monitor.pointer)
        if (output == null || monitorId != id) {
            val selected = findOutput(id)
            output?.close()
            output = selected
            monitorId = id
        }
        val event = DanmakuDisplayPulseEvent()
        event.sourceId = sourceId
        event.monitorId = monitorId
        event.waitStartNano = System.nanoTime()
        event.begin()
        try {
            checkHr(checkNotNull(output).call(10))
            val observed = event.isEnabled
            if (observed) { qpc.QueryPerformanceCounter(qpcValue); event.wakeQpc = qpcValue.value }
            val signal = System.nanoTime()
            event.signalNano = signal
            if (observed) {
                val statistics = frameStatistics
                event.outputStatsHresult = checkNotNull(output).call(18, statistics.pointer)
                if (event.outputStatsHresult >= 0) {
                    statistics.read()
                    event.outputSyncQpc = statistics.syncQpcTime
                    event.outputSyncRefreshCount = statistics.syncRefreshCount
                }
                val sample = dwm.read()
                event.dwmReadNanos = System.nanoTime() - signal
                event.dwmHresult = sample.hresult
                event.dwmQpcVBlank = sample.qpcVBlank
                event.dwmQpcRefreshPeriod = sample.qpcRefreshPeriod
                event.dwmRefreshCount = sample.refreshCount
                event.dwmRateNumerator = sample.rateNumerator
                event.dwmRateDenominator = sample.rateDenominator
            }
            return signal
        } catch (cause: Throwable) {
            event.failed = true
            event.signalNano = System.nanoTime()
            throw cause
        } finally {
            event.end()
            event.commit()
        }
    }

    override fun close() {
        try { output?.close(); output = null } finally {
            if (comInitialized) { comInitialized = false; Ole32.INSTANCE.CoUninitialize() }
        }
    }

    private fun findOutput(wantedMonitor: Long): ComPointer {
        // Unified capture records every adapter/output seen during this selection; ordinary launches keep
        // the original first-match return and never read adapter descriptions.
        val observed = DanmakuDisplayOutputEvent().isEnabled
        var selected: ComPointer? = null
        val result = PointerByReference()
        checkHr(Dxgi.instance.CreateDXGIFactory1(Guid.REFIID(Guid.IID("{770aae78-f26f-4dba-a829-253c83d1b387}")), result))
        try {
            ComPointer(checkNotNull(result.value)).use { factory ->
                var adapterIndex = 0
                while (true) {
                    val adapterResult = PointerByReference()
                    val hr = factory.call(12, adapterIndex, adapterResult)
                    if (hr == NOT_FOUND) break
                    checkHr(hr)
                    val currentAdapter = adapterIndex++
                    ComPointer(checkNotNull(adapterResult.value)).use { adapter ->
                        val adapterDesc = if (observed) AdapterDesc1().also { checkHr(adapter.call(10, it.pointer)); it.read() } else null
                        var outputIndex = 0
                        while (true) {
                            val outputResult = PointerByReference()
                            val next = adapter.call(7, outputIndex, outputResult)
                            if (next == NOT_FOUND) break
                            checkHr(next)
                            val currentOutput = outputIndex++
                            val candidate = ComPointer(checkNotNull(outputResult.value))
                            var retained = false
                            try {
                                val desc = OutputDesc()
                                checkHr(candidate.call(7, desc.pointer)); desc.read()
                                val matches = selected == null && desc.attached != 0 &&
                                    Pointer.nativeValue(desc.monitor.pointer) == wantedMonitor
                                if (adapterDesc != null) recordOutput(wantedMonitor, currentAdapter, adapterDesc, currentOutput, desc, matches)
                                if (matches) {
                                    retained = true
                                    selected = candidate
                                    if (!observed) return candidate
                                }
                            } finally { if (!retained) candidate.close() }
                        }
                        if (adapterDesc != null && outputIndex == 0) recordOutput(wantedMonitor, currentAdapter, adapterDesc, -1, null, false)
                    }
                }
            }
        } catch (failure: Throwable) {
            selected?.close()
            throw failure
        }
        return selected ?: error("No attached DXGI output matches the window monitor")
    }

    private fun recordOutput(monitor: Long, adapterIndex: Int, adapter: AdapterDesc1, outputIndex: Int, output: OutputDesc?, selected: Boolean) {
        DanmakuDisplayOutputEvent().also {
            it.sourceId = sourceId
            it.monitorId = monitor
            it.adapterIndex = adapterIndex
            it.adapterDescription = Native.toString(adapter.description)
            it.vendorId = adapter.vendorId
            it.deviceId = adapter.deviceId
            it.adapterFlags = adapter.flags
            it.dedicatedVideoMemory = adapter.dedicatedVideoMemory.toLong()
            it.luidHigh = adapter.luidHighPart
            it.luidLow = adapter.luidLowPart
            it.outputIndex = outputIndex
            if (output != null) {
                it.outputName = Native.toString(output.name)
                it.attached = output.attached != 0
                it.left = output.rect.left; it.top = output.rect.top; it.right = output.rect.right; it.bottom = output.rect.bottom
            }
            it.selected = selected
            it.commit()
        }
    }

    @Structure.FieldOrder("presentCount", "presentRefreshCount", "syncRefreshCount", "syncQpcTime", "syncGpuTime")
    class FrameStatistics : Structure() {
        @JvmField var presentCount = 0
        @JvmField var presentRefreshCount = 0
        @JvmField var syncRefreshCount = 0
        @JvmField var syncQpcTime = 0L
        @JvmField var syncGpuTime = 0L
    }

    @Structure.FieldOrder("description", "vendorId", "deviceId", "subSysId", "revision", "dedicatedVideoMemory",
        "dedicatedSystemMemory", "sharedSystemMemory", "luidLowPart", "luidHighPart", "flags")
    class AdapterDesc1 : Structure() {
        @JvmField var description = CharArray(128)
        @JvmField var vendorId = 0
        @JvmField var deviceId = 0
        @JvmField var subSysId = 0
        @JvmField var revision = 0
        @JvmField var dedicatedVideoMemory = BaseTSD.SIZE_T()
        @JvmField var dedicatedSystemMemory = BaseTSD.SIZE_T()
        @JvmField var sharedSystemMemory = BaseTSD.SIZE_T()
        @JvmField var luidLowPart = 0
        @JvmField var luidHighPart = 0
        @JvmField var flags = 0
    }

    @Structure.FieldOrder("name", "rect", "attached", "rotation", "monitor")
    class OutputDesc : Structure() {
        @JvmField var name = CharArray(32)
        @JvmField var rect = WinDef.RECT()
        @JvmField var attached = 0
        @JvmField var rotation = 0
        @JvmField var monitor = WinUser.HMONITOR()
    }

    private class ComPointer(private val pointer: Pointer) : AutoCloseable {
        fun call(slot: Int, vararg arguments: Any?): Int {
            val function = pointer.getPointer(0).getPointer(slot.toLong() * Native.POINTER_SIZE)
            return Function.getFunction(function, Function.ALT_CONVENTION).invokeInt(arrayOf(pointer, *arguments))
        }
        override fun close() { call(2) }
    }

    internal interface Dxgi : StdCallLibrary {
        fun CreateDXGIFactory1(iid: Guid.REFIID, result: PointerByReference): Int
        companion object { val instance: Dxgi by lazy { Native.load("dxgi", Dxgi::class.java) } }
    }

    companion object {
        private const val NOT_FOUND = -2005270526 // DXGI_ERROR_NOT_FOUND 0x887a0002
        private fun checkHr(hr: Int) { check(hr >= 0) { "DXGI/COM HRESULT=0x${hr.toUInt().toString(16)}" } }
    }
}
