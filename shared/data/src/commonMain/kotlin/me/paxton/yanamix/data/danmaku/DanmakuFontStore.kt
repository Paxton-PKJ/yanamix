package me.paxton.yanamix.data.danmaku

import java.io.File
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef

/**
 * 弹幕导入字体文件存储（ADR-0035）。负责把用户导入的字体文件字节写入/删除 app 私有 fonts 目录，
 * 并按文件名解析其在磁盘上的 [FileRef]（供渲染层 `rememberFontFamilyFromFile` 加载为 FontFamily）。
 *
 * 字体「元数据列表」（id/显示名/文件名）由 [DanmakuSettingsRepository] 持久化；本接口只管「文件字节」，
 * 二者由导入/删除编排（SettingsStateHolder）协同：导入先写文件再追加元数据，删除先删文件再删元数据。
 * 项目目标均为 JVM（Android + Desktop），故用 `java.io.File` 规范化跨平台路径分隔符。
 */
interface DanmakuFontStore {
    suspend fun saveFont(fileName: String, bytes: ByteArray)
    suspend fun deleteFont(fileName: String)
    fun fontFile(fileName: String): FileRef
}

class RealDanmakuFontStore(
    private val fileSystem: AppFileSystem,
) : DanmakuFontStore {
    private val fontsDir: FileRef get() = fileSystem.directories.fonts

    override suspend fun saveFont(fileName: String, bytes: ByteArray) {
        fileSystem.writeBytes(fontFile(fileName), bytes)
    }

    override suspend fun deleteFont(fileName: String) {
        fileSystem.delete(fontFile(fileName))
    }

    override fun fontFile(fileName: String): FileRef =
        FileRef(File(fontsDir.value, fileName).absolutePath)
}
