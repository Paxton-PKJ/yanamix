package me.paxton.yanamix.data.danmaku

import me.paxton.yanamix.platform.api.file.FileRef

/**
 * 弹幕导入字体文件存储（ADR-0035）。负责把用户导入的字体文件字节写入/删除 app 私有 fonts 目录，
 * 并按文件名解析其在磁盘上的 [FileRef]（供渲染层 `rememberFontFamilyFromFile` 加载为 FontFamily）。
 *
 * 字体「元数据列表」（id/显示名/文件名）由 [DanmakuSettingsRepository] 持久化；本接口只管「文件字节」，
 * 二者由导入/删除编排（SettingsStateHolder）协同：导入先写文件再追加元数据，删除先删文件再删元数据。
 */
interface DanmakuFontStore {
    suspend fun saveFont(fileName: String, bytes: ByteArray)
    suspend fun deleteFont(fileName: String)
    fun fontFile(fileName: String): FileRef
}
