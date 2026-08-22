package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

@Composable
fun MpvOptionsEditorScreen(text: String, onTextChanged: (String) -> Unit) {
    FormContentHost {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxSize().formContentWidth().padding(spacingM),
        ) {
            Text(
                text = localizedAppText(
                    "这里按纯文本保存 mpv 参数，不做格式检查。参数是否被接受由播放器 backend 调用 mpv 时决定。",
                    "This editor saves plain-text mpv parameters without format validation. Acceptance is decided by the player backend when it calls mpv.",
                ),
                modifier = Modifier.padding(bottom = spacingM),
            )
            OutlinedTextField(
                value = text,
                onValueChange = onTextChanged,
                modifier = Modifier.fillMaxSize(),
                minLines = 12,
            )
        }
    }
}
