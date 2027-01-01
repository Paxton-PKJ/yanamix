package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.ui.foundation.theme.MinNonTextContrastRatio
import me.paxton.yanamix.ui.foundation.theme.contrastRatio
import me.paxton.yanamix.ui.foundation.theme.readableNonTextColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.semanticColors

enum class AppSnackbarSeverity {
    Info,
    Success,
    Warning,
    Error,
}

/**
 * A transient, already-localized message. Callers own localization; this module only renders it.
 * [dedupeKey] suppresses duplicate messages while the same key is queued or visible.
 */
data class AppSnackbarMessage(
    val text: String,
    val severity: AppSnackbarSeverity = AppSnackbarSeverity.Info,
    val actionLabel: String? = null,
    val duration: SnackbarDuration = SnackbarDuration.Short,
    val dedupeKey: String? = null,
    val onAction: (() -> Unit)? = null,
)

/**
 * Application-wide snackbar queue. It owns FIFO ordering and deduplication, while the host owns
 * Material 3 presentation and the lifecycle of the currently visible message.
 */
class AppSnackbarManager {
    private val mutex = Mutex()
    private val queue = Channel<AppSnackbarMessage>(Channel.UNLIMITED)
    private val activeDedupeKeys = mutableSetOf<String>()

    internal val messages = queue

    suspend fun show(message: AppSnackbarMessage): Boolean = mutex.withLock {
        val key = message.dedupeKey
        if (key != null && !activeDedupeKeys.add(key)) return@withLock false
        queue.send(message)
        true
    }

    internal suspend fun onFinished(message: AppSnackbarMessage) {
        message.dedupeKey?.let { key -> mutex.withLock { activeDedupeKeys.remove(key) } }
    }
}

/**
 * Provides the app-shell [AppSnackbarManager] to feature screens so they can enqueue
 * transient feedback without direct access to `App.kt`. Null when no host is mounted.
 */
val LocalAppSnackbarManager = compositionLocalOf<AppSnackbarManager?> { null }

@Composable
fun AppSnackbarHost(
    manager: AppSnackbarManager,
    modifier: Modifier = Modifier,
) {
    val hostState = remember { SnackbarHostState() }
    var currentMessage by remember { mutableStateOf<AppSnackbarMessage?>(null) }

    LaunchedEffect(manager) {
        for (message in manager.messages) {
            currentMessage = message
            val result = hostState.showSnackbar(
                message = message.text,
                actionLabel = message.actionLabel,
                duration = message.duration,
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                message.onAction?.invoke()
            }
            currentMessage = null
            manager.onFinished(message)
        }
    }

    SnackbarHost(
        hostState = hostState,
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally),
    ) { data ->
        val message = currentMessage
        val severity = message?.severity ?: AppSnackbarSeverity.Info
        Snackbar(
            modifier = Modifier.widthIn(min = 280.dp, max = 560.dp),
            containerColor = severity.containerColor(),
            contentColor = severity.contentColor(),
            actionContentColor = severity.actionColor(),
            content = {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = severity.icon(),
                        contentDescription = null,
                        tint = severity.iconColor(),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = data.visuals.message,
                        modifier = Modifier.weight(1f),
                    )
                    data.visuals.actionLabel?.let { label ->
                        Spacer(Modifier.width(4.dp))
                        androidx.compose.material3.TextButton(
                            onClick = data::performAction,
                        ) {
                            Text(label)
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun AppSnackbarSeverity.containerColor(): Color = when (this) {
    AppSnackbarSeverity.Info,
    AppSnackbarSeverity.Success,
    AppSnackbarSeverity.Warning,
    AppSnackbarSeverity.Error,
    -> MaterialTheme.colorScheme.inverseSurface
}

@Composable
private fun AppSnackbarSeverity.contentColor(): Color = when (this) {
    AppSnackbarSeverity.Info,
    AppSnackbarSeverity.Success,
    AppSnackbarSeverity.Warning,
    AppSnackbarSeverity.Error,
    -> MaterialTheme.colorScheme.inverseOnSurface
}

@Composable
private fun AppSnackbarSeverity.actionColor(): Color = when (this) {
    AppSnackbarSeverity.Info,
    AppSnackbarSeverity.Success,
    AppSnackbarSeverity.Warning,
    AppSnackbarSeverity.Error,
    -> MaterialTheme.colorScheme.inversePrimary
}

@Composable
private fun AppSnackbarSeverity.iconColor(): Color =
    resolveSnackbarIconColor(severity = this, colorScheme = MaterialTheme.colorScheme)

/**
 * Resolves a snackbar severity icon color against [ColorScheme.inverseSurface], guaranteeing
 * >= 3:1 non-text contrast (WCAG 2.2 SC 1.4.11 G207) across Light, Dark, AMOLED, and seeded themes.
 */
fun resolveSnackbarIconColor(
    severity: AppSnackbarSeverity,
    colorScheme: ColorScheme,
): Color {
    val semantic = colorScheme.semanticColors
    val candidate = when (severity) {
        AppSnackbarSeverity.Info -> semantic.inverseInfo
        AppSnackbarSeverity.Success -> semantic.inverseSuccess
        AppSnackbarSeverity.Warning -> semantic.inverseWarning
        AppSnackbarSeverity.Error -> semantic.inverseError
    }
    return if (contrastRatio(candidate, colorScheme.inverseSurface) >= MinNonTextContrastRatio) {
        candidate
    } else {
        readableNonTextColorOnBackground(colorScheme.inverseOnSurface, colorScheme.inverseSurface)
    }
}

private fun AppSnackbarSeverity.icon(): ImageVector = when (this) {
    AppSnackbarSeverity.Info -> Icons.Filled.Info
    AppSnackbarSeverity.Success -> Icons.Filled.CheckCircle
    AppSnackbarSeverity.Warning -> Icons.Filled.Warning
    AppSnackbarSeverity.Error -> Icons.Filled.Error
}
