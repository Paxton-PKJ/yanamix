package me.paxton.yanamix.ui.foundation.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import java.io.File

@Composable
actual fun rememberFontFamilyFromFile(filePath: String?): FontFamily? {
    if (filePath.isNullOrEmpty()) return null
    return remember(filePath) {
        // Compose desktop 经 skia 加载 FileFont；非法路径/非字体文件抛异常，
        // 回退 null（调用方使用默认字体），不伪造成功（ADR-0035）。
        runCatching { FontFamily(Font(File(filePath))) }.getOrNull()
    }
}
