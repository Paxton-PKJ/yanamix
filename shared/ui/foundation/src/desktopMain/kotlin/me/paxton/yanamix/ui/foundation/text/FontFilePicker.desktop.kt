package me.paxton.yanamix.ui.foundation.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.swing.SwingUtilities
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import me.paxton.yanamix.domain.error.runSuspendCatching

@Composable
actual fun rememberFontFilePicker(onResult: (FontPickResult) -> Unit): () -> Unit {
    val currentOnResult by rememberUpdatedState(onResult)
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val result = resolveDesktopFontPick(
                pickFile = ::pickFontFileOnEdt,
                readPick = { file ->
                    withContext(Dispatchers.IO) {
                        readDesktopFontPick(file)
                    }
                },
            )
            currentOnResult(result)
        }
    }
}

internal sealed interface DesktopFileDialogOutcome {
    data class Selected(val file: File) : DesktopFileDialogOutcome
    data object Cancelled : DesktopFileDialogOutcome
    data class Failed(val cause: Throwable) : DesktopFileDialogOutcome
}

internal suspend fun resolveDesktopFontPick(
    pickFile: suspend () -> DesktopFileDialogOutcome,
    readPick: suspend (File) -> FontPickResult = { file -> readDesktopFontPick(file) },
): FontPickResult = when (val outcome = pickFile()) {
    DesktopFileDialogOutcome.Cancelled -> FontPickResult.Cancelled
    is DesktopFileDialogOutcome.Failed -> FontPickResult.Failed(FontPickFailureReason.DialogFailed, outcome.cause)
    is DesktopFileDialogOutcome.Selected -> readPick(outcome.file)
}

internal suspend fun readDesktopFontPick(
    selectedFile: File,
    isReadableFile: (File) -> Boolean = File::isFile,
    readBytes: suspend (File) -> ByteArray = File::readBytes,
): FontPickResult = runSuspendCatching {
    if (!isReadableFile(selectedFile)) {
        throw IOException("Selected font path is not a regular file")
    }
    FontPick(selectedFile.name, readBytes(selectedFile))
}.fold(
    onSuccess = { FontPickResult.Picked(it) },
    onFailure = { FontPickResult.Failed(FontPickFailureReason.ReadFailed, it) },
)

/**
 * 在 Swing EDT 上创建、展示并销毁原生 AWT [FileDialog] 与宿主 [Frame]：
 * - AWT 窗口必须在 EDT 上操作，且模态对话框显示时会启动嵌套事件循环，不会卡死界面重绘；
 * - [FileDialog] 与 [Frame] 在 finally 中释放原生 peer，避免取消/异常后泄漏顶层窗口句柄；
 * - Windows 的 Win32 文件对话框会忽略 `setFilenameFilter`，改用通配符 `*.ttf;*.otf` 过滤，
 *   macOS/Linux 保持 `setFilenameFilter`。
 */
private suspend fun pickFontFileOnEdt(): DesktopFileDialogOutcome = suspendCancellableCoroutine { continuation ->
    SwingUtilities.invokeLater {
        if (!continuation.isActive) return@invokeLater
        val outcome = try {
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
                if (directory != null && fileName != null) {
                    DesktopFileDialogOutcome.Selected(File(directory, fileName))
                } else {
                    DesktopFileDialogOutcome.Cancelled
                }
            } finally {
                dialog?.dispose()
                owner.dispose()
            }
        } catch (error: Throwable) {
            DesktopFileDialogOutcome.Failed(error)
        }
        if (continuation.isActive) {
            continuation.resume(outcome)
        }
    }
}

private fun isWindowsOs(osName: String = System.getProperty("os.name").orEmpty()): Boolean =
    osName.lowercase(Locale.ROOT).contains("win")

private fun isSupportedFontFileName(name: String): Boolean {
    val lowered = name.lowercase(Locale.ROOT)
    return lowered.endsWith(".ttf") || lowered.endsWith(".otf")
}
