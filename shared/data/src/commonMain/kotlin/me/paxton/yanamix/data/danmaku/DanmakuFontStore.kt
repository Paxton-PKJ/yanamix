package me.paxton.yanamix.data.danmaku

import java.io.File
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef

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
