package me.paxton.yanamix.ui.foundation.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.Locale
import javax.swing.SwingUtilities
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

@Composable
actual fun rememberFontFilePicker(onPicked: (FontPick?) -> Unit): () -> Unit {
    val currentOnPicked by rememberUpdatedState(onPicked)
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val selectedFile = pickFontFileOnEdt()
            val pick = if (selectedFile != null) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (selectedFile.isFile) {
                            FontPick(selectedFile.name, selectedFile.readBytes())
                        } else {
                            null
                        }
                    }.getOrNull()
                }
            } else {
                null
            }
            currentOnPicked(pick)
        }
    }
}

/**
 * 在 Swing EDT 上创建、展示并销毁原生 AWT [FileDialog] 与宿主 [Frame]：
 * - AWT 窗口必须在 EDT 上操作，且模态对话框显示时会启动嵌套事件循环，不会卡死界面重绘；
 * - [FileDialog] 与 [Frame] 在 finally 中释放原生 peer，避免取消/异常后泄漏顶层窗口句柄；
 * - Windows 的 Win32 文件对话框会忽略 `setFilenameFilter`，改用通配符 `*.ttf;*.otf` 过滤，
 *   macOS/Linux 保持 `setFilenameFilter`。
 */
private suspend fun pickFontFileOnEdt(): File? = suspendCancellableCoroutine { continuation ->
    SwingUtilities.invokeLater {
        if (!continuation.isActive) return@invokeLater
        val result = runCatching {
            val owner = Frame()
            var dialog: FileDialog? = null
            try {
                dialog = FileDialog(owner, "Choose font", FileDialog.LOAD)
                if (isWindowsOs()) {
                    dialog.file = "*.ttf;*.otf"
                } else {
                    dialog.setFilenameFilter { _, name ->
                        isSupportedFontFileName(name)
                    }
                }
                dialog.isVisible = true
                val directory = dialog.directory
                val fileName = dialog.file
                if (directory != null && fileName != null) File(directory, fileName) else null
            } finally {
                dialog?.dispose()
                owner.dispose()
            }
        }.getOrNull()
        if (continuation.isActive) {
            continuation.resume(result)
        }
    }
}

private fun isWindowsOs(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
    osName.lowercase(Locale.ROOT).contains("win")

private fun isSupportedFontFileName(name: String): Boolean {
    val lowered = name.lowercase(Locale.ROOT)
    return lowered.endsWith(".ttf") || lowered.endsWith(".otf")
}
