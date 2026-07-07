package me.paxton.yanamix.ui.foundation.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
actual fun rememberFontFilePicker(onPicked: (FontPick?) -> Unit): () -> Unit {
    val currentOnPicked by rememberUpdatedState(onPicked)
    val scope = rememberCoroutineScope()
    return {
        // FileDialog 为原生模态对话框，会阻塞调用线程直到用户选择/取消；故放 IO 派发器跑，不阻塞 UI 线程。
        scope.launch {
            val pick = withContext(Dispatchers.IO) {
                runCatching {
                    val dialog = FileDialog(Frame(), "Choose font", FileDialog.LOAD)
                    dialog.setFilenameFilter { _, name ->
                        name.lowercase().let { it.endsWith(".ttf") || it.endsWith(".otf") }
                    }
                    dialog.isVisible = true
                    val file = dialog.file?.let { File(dialog.directory, it) }
                    if (file != null && file.isFile) {
                        FontPick(file.name, file.readBytes())
                    } else {
                        null
                    }
                }.getOrNull()
            }
            currentOnPicked(pick)
        }
    }
}
