package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.shortcut.desktopTextInputShortcutGuard
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

@Composable
fun MpvOptionsEditorScreen(text: String, onTextChanged: (String) -> Unit) {
    FormContentHost {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.fillMaxSize().formContentWidth().padding(spacingM),
        ) {
            Text(
                text = appStringResource(AppStrings.mpv_options_editor_hint),
                modifier = Modifier.padding(bottom = spacingM),
            )
            OutlinedTextField(
                value = text,
                onValueChange = onTextChanged,
                label = { Text(appStringResource(AppStrings.mpv_options_editor_label)) },
                modifier = Modifier.fillMaxSize().desktopTextInputShortcutGuard(),
                minLines = 12,
            )
        }
    }
}
