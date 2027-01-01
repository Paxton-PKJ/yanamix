package me.paxton.yanamix.platform.android

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.platform.api.logging.LogLevel

class AndroidLogLevelDefaultTest {
    @Test
    fun debuggableApplicationDefaultsToVerbose() {
        val context = FakeAppInfoContext(flags = ApplicationInfo.FLAG_DEBUGGABLE)
        assertEquals(LogLevel.Verbose, resolveAndroidDefaultLogLevel(context))
    }

    @Test
    fun releaseApplicationDefaultsToInfo() {
        val context = FakeAppInfoContext(flags = 0)
        assertEquals(LogLevel.Info, resolveAndroidDefaultLogLevel(context))
    }

    private class FakeAppInfoContext(flags: Int) : ContextWrapper(null) {
        private val info = ApplicationInfo().apply { this.flags = flags }

        override fun getApplicationInfo(): ApplicationInfo = info
    }
}
