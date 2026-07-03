package me.paxton.yanamix.ui.foundation.text

import android.graphics.Typeface as AndroidTypeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import java.io.File

@Composable
actual fun rememberFontFamilyFromFile(filePath: String?): FontFamily? {
    if (filePath == null) return null
    return remember(filePath) {
        // createFromFile 在路径无效/非字体时抛异常，捕获后回退 null（默认字体），不伪造成功。
        runCatching { FontFamily(AndroidTypeface.createFromFile(File(filePath))) }
            .getOrNull()
    }
}
