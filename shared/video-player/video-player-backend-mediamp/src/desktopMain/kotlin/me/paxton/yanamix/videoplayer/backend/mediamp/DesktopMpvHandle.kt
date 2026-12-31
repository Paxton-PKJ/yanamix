package me.paxton.yanamix.videoplayer.backend.mediamp

import org.openani.mediamp.mpv.MPVHandle

/**
 * 桌面端适配器对底层 mpv 属性与命令的最小内部视图。
 *
 * 生产路径通过 [MpvHandleAdapter] 直接委托给 `MPVHandle`；测试路径可注入纯内存实现以在无 native
 * `libmpv` 环境下验证并发与取消契约。
 */
internal interface DesktopMpvHandle {
    fun getPropertyString(name: String): String?
    fun setPropertyString(name: String, value: String): Boolean
    fun command(vararg args: String): Boolean
}

internal class MpvHandleAdapter(
    private val handle: MPVHandle,
) : DesktopMpvHandle {
    override fun getPropertyString(name: String): String? = handle.getPropertyString(name)

    override fun setPropertyString(name: String, value: String): Boolean = handle.setPropertyString(name, value)

    override fun command(vararg args: String): Boolean = handle.command(*args)
}
