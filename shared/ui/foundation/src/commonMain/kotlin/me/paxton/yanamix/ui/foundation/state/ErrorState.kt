package me.paxton.yanamix.ui.foundation.state

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.i18n.appStringResource
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.common_retry
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

/**
 * 错误页。[secondaryActionText] 与 [onSecondaryAction] 同时非空时，在「重试」旁加一个次要动作（如播放器的
 * 「退出播放」），文案由调用方按 `AppDisplayLanguage` 提供；缺省不显示，既有调用方不变。
 */
@Composable
fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    secondaryActionText: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(spacingM),
        ) {
            Text(
                text = "!",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(modifier = Modifier.height(spacingS))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val secondary = if (secondaryActionText != null && onSecondaryAction != null) {
                secondaryActionText to onSecondaryAction
            } else {
                null
            }
            if (onRetry != null || secondary != null) {
                Spacer(modifier = Modifier.height(spacingM))
                Row(horizontalArrangement = Arrangement.spacedBy(spacingS)) {
                    if (onRetry != null) {
                        YanamixButton(
                            text = appStringResource(Res.string.common_retry),
                            onClick = onRetry,
                        )
                    }
                    secondary?.let { (text, onClick) ->
                        YanamixTonalButton(text = text, onClick = onClick)
                    }
                }
            }
        }
    }
}
