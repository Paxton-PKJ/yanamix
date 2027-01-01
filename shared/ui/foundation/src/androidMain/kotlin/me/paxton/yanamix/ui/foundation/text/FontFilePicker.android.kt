package me.paxton.yanamix.ui.foundation.text

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.paxton.yanamix.domain.error.runSuspendCatching

@Composable
actual fun rememberFontFilePicker(onResult: (FontPickResult) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnResult by rememberUpdatedState(onResult)
    // SAF OpenDocument：字体 MIME 不可靠（常被归为 octet-stream 或无 MIME），故用 */* 放行所有文件，
    // 扩展名校验交给导入编排；这样不会因 MIME 缺失而让用户选不到 .ttf/.otf。
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            currentOnResult(FontPickResult.Cancelled)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = readAndroidFontPick(
                openBytes = {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }
                },
                resolveDisplayName = {
                    withContext(Dispatchers.IO) {
                        displayName(context, uri)
                    }
                },
            )
            currentOnResult(result)
        }
    }
    return {
        try {
            launcher.launch(arrayOf("*/*"))
        } catch (error: ActivityNotFoundException) {
            currentOnResult(FontPickResult.Failed(FontPickFailureReason.PickerUnavailable, error))
        }
    }
}

internal suspend fun readAndroidFontPick(
    openBytes: suspend () -> ByteArray?,
    resolveDisplayName: suspend () -> String?,
): FontPickResult = runSuspendCatching {
    val bytes = openBytes() ?: throw IOException("Unable to open font input stream")
    val name = resolveDisplayName() ?: "font.ttf"
    FontPick(name, bytes)
}.fold(
    onSuccess = { FontPickResult.Picked(it) },
    onFailure = { FontPickResult.Failed(FontPickFailureReason.ReadFailed, it) },
)

private fun displayName(context: Context, uri: Uri): String? {
    return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
    }
}
