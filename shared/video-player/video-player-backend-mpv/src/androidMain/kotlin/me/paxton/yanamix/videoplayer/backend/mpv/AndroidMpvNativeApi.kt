package me.paxton.yanamix.videoplayer.backend.mpv

import android.view.Surface

internal interface AndroidMpvNativeApi {
    fun create(): Long
    fun initialize(handle: Long): Int
    fun terminateDestroy(handle: Long)
    fun setOptionString(handle: Long, name: String, value: String): Int
    fun setOptionInt64(handle: Long, name: String, value: Long): Int
    fun setPropertyString(handle: Long, name: String, value: String): Int

    /**
     * 读属性的字符串表示。缓存区间（`demuxer-cache-state`）是 NODE 属性、无法 observe，
     * 只能整体读为字符串再解析，故需要该通道。
     */
    fun getPropertyString(handle: Long, name: String): String?
    fun command(handle: Long, args: Array<String>): Int
    fun commandAsync(handle: Long, replyUserdata: Long, args: Array<String>): Int
    fun observeProperty(handle: Long, replyUserdata: Long, name: String, format: Int): Int
    fun requestLogMessages(handle: Long, minLevel: String): Int
    fun bindAndroidSurface(handle: Long, surface: Surface): Long
    fun deleteSurfaceRef(surfaceRef: Long)
    fun waitEvent(handle: Long): AndroidMpvNativeEvent?
    fun wakeup(handle: Long)
    fun errorString(code: Int): String
}

internal fun interface AndroidMpvNativeApiProvider {
    fun load(): Result<AndroidMpvNativeApi>
}

internal class JniAndroidMpvNativeApiProvider : AndroidMpvNativeApiProvider {
    override fun load(): Result<AndroidMpvNativeApi> = try {
        AndroidMpvNativeBridge.ensureLoaded()
        Result.success(AndroidMpvNativeBridge)
    } catch (error: LinkageError) {
        Result.failure(error)
    } catch (error: RuntimeException) {
        Result.failure(error)
    }
}

internal object AndroidMpvNativeBridge : AndroidMpvNativeApi {
    init {
        System.loadLibrary("yanamix_mpv")
    }

    fun ensureLoaded() = Unit

    external override fun create(): Long
    external override fun initialize(handle: Long): Int
    external override fun terminateDestroy(handle: Long)
    external override fun setOptionString(handle: Long, name: String, value: String): Int
    external override fun setOptionInt64(handle: Long, name: String, value: Long): Int
    external override fun setPropertyString(handle: Long, name: String, value: String): Int
    external override fun getPropertyString(handle: Long, name: String): String?
    external override fun command(handle: Long, args: Array<String>): Int
    external override fun commandAsync(handle: Long, replyUserdata: Long, args: Array<String>): Int
    external override fun observeProperty(handle: Long, replyUserdata: Long, name: String, format: Int): Int
    external override fun requestLogMessages(handle: Long, minLevel: String): Int
    external override fun bindAndroidSurface(handle: Long, surface: Surface): Long
    external override fun deleteSurfaceRef(surfaceRef: Long)
    external override fun waitEvent(handle: Long): AndroidMpvNativeEvent?
    external override fun wakeup(handle: Long)
    external override fun errorString(code: Int): String
}

internal class AndroidMpvNativeEvent(
    val eventId: Int,
    val error: Int,
    val replyUserdata: Long,
    val dataType: Int,
    val propertyName: String?,
    val propertyFormat: Int,
    val stringValue: String?,
    val doubleValue: Double,
    val longValue: Long,
    val booleanValue: Boolean,
    val endFileReason: Int,
    val logPrefix: String?,
    val logLevel: String?,
    val logText: String?,
    val logLevelValue: Int,
)

internal object AndroidMpvConstants {
    const val DataNone = 0
    const val DataProperty = 1
    const val DataEndFile = 2
    const val DataLogMessage = 3

    const val FormatNone = 0
    const val FormatString = 1
    const val FormatFlag = 3
    const val FormatInt64 = 4
    const val FormatDouble = 5

    const val EventNone = 0
    const val EventShutdown = 1
    const val EventLogMessage = 2
    const val EventStartFile = 6
    const val EventEndFile = 7
    const val EventFileLoaded = 8
    const val EventVideoReconfig = 17
    const val EventSeek = 20
    const val EventPlaybackRestart = 21
    const val EventPropertyChange = 22
    const val EventQueueOverflow = 24

    const val EndFileReasonEof = 0
    const val EndFileReasonStop = 2
    const val EndFileReasonQuit = 3
    const val EndFileReasonError = 4
}
