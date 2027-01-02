package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.concurrent.Volatile
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.MinNonTextContrastRatio
import me.paxton.yanamix.ui.foundation.theme.contrastRatio
import me.paxton.yanamix.ui.foundation.theme.readableNonTextColorOnBackground
import me.paxton.yanamix.ui.foundation.theme.semanticColors
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/** Default bounded capacity for pending snackbars in [AppSnackbarManager]. */
const val DefaultSnackbarQueueCapacity: Int = 5

/** Window-scoped [AppSnackbarManager] for main and detached desktop windows. */
val LocalAppSnackbarManager = staticCompositionLocalOf<AppSnackbarManager?> { null }

enum class AppSnackbarSeverity {
    Info,
    Success,
    Warning,
    Error,
}

private fun AppSnackbarSeverity.evictionRank(): Int = when (this) {
    AppSnackbarSeverity.Info -> 0
    AppSnackbarSeverity.Success -> 1
    AppSnackbarSeverity.Warning -> 2
    AppSnackbarSeverity.Error -> 3
}

/**
 * Resolves the default [SnackbarDuration] for a snackbar message based on its [severity] and
 * whether it offers an interactive [actionLabel]. Errors and actionable snackbars default to
 * [SnackbarDuration.Long] so assistive-technology and TV/D-pad users have sufficient time to read
 * and act; actionless non-error notices default to [SnackbarDuration.Short].
 */
fun defaultSnackbarDuration(
    severity: AppSnackbarSeverity,
    actionLabel: String?,
): SnackbarDuration = if (severity == AppSnackbarSeverity.Error || actionLabel != null) {
    SnackbarDuration.Long
} else {
    SnackbarDuration.Short
}

/**
 * A transient, already-localized message. Callers own localization; this module only renders it.
 * [dedupeKey] suppresses duplicate messages while the same key is queued or visible.
 */
data class AppSnackbarMessage(
    val text: String,
    val severity: AppSnackbarSeverity = AppSnackbarSeverity.Info,
    val actionLabel: String? = null,
    val duration: SnackbarDuration = defaultSnackbarDuration(severity, actionLabel),
    val dedupeKey: String? = null,
    val onAction: (() -> Unit)? = null,
    val secondaryActionLabel: String? = null,
    val onSecondaryAction: (() -> Unit)? = null,
)

/**
 * Material 3 [SnackbarVisuals] implementation carrying [severity] alongside message metadata so
 * exiting snackbars preserve their icon, colors, and live-region semantics throughout fade-out
 * and preemption. [withDismissAction] is always `true` because [AppSnackbarHost] always renders
 * an interactive Close button, enabling automatic accessibility timeout extensions.
 */
internal data class AppSnackbarVisuals(
    override val message: String,
    override val actionLabel: String?,
    override val duration: SnackbarDuration,
    val severity: AppSnackbarSeverity,
    val secondaryActionLabel: String? = null,
) : SnackbarVisuals {
    override val withDismissAction: Boolean = true

    @Volatile
    private var secondaryActionTriggered: Boolean = false

    internal val isSecondaryActionTriggered: Boolean
        get() = secondaryActionTriggered

    internal fun triggerSecondaryAction(): Boolean {
        if (secondaryActionTriggered) return false
        secondaryActionTriggered = true
        return true
    }
}

internal fun appSnackbarSeverityIconTag(severity: AppSnackbarSeverity): String =
    "app-snackbar-icon-${severity.name.lowercase()}"

/**
 * Window-scoped snackbar queue. Owns bounded FIFO/priority ordering, deduplication, error
 * preemption, and dismissal/clearing, while [AppSnackbarHost] owns Material 3 presentation.
 */
class AppSnackbarManager(
    private val maxQueueSize: Int = DefaultSnackbarQueueCapacity,
) {
    init {
        require(maxQueueSize >= 1) { "maxQueueSize must be >= 1, got $maxQueueSize" }
    }

    private val mutex = Mutex()
    private val pendingQueue = ArrayDeque<AppSnackbarMessage>()
    private val activeDedupeKeys = mutableSetOf<String>()
    private val wakeupSignal = Channel<Unit>(Channel.CONFLATED)
    private val modalDialogTokens = MutableStateFlow<Set<Any>>(emptySet())

    private var currentMessage: AppSnackbarMessage? = null
    private var currentDismissAction: (() -> Unit)? = null

    @Volatile
    private var activeDismissAction: (() -> Unit)? = null

    /** `true` while one or more modal dialogs are pausing delivery from this manager. */
    val isPausedForModalDialog: Boolean
        get() = modalDialogTokens.value.isNotEmpty()

    /**
     * Pauses dequeuing of pending snackbars while a modal dialog window covers this manager's
     * host. Queued messages remain intact (preserving priority and deduplication) and resume once
     * every registered modal dialog scope exits, avoiding silent timeouts and duplicate
     * announcements.
     */
    fun enterModalDialogScope(token: Any) {
        modalDialogTokens.update { it + token }
    }

    /**
     * Exits a previously entered modal dialog scope and resumes pending snackbar delivery once
     * no modal dialog scopes remain active.
     */
    fun exitModalDialogScope(token: Any) {
        var becameUnpaused = false
        modalDialogTokens.update { current ->
            val updated = current - token
            becameUnpaused = current.isNotEmpty() && updated.isEmpty()
            updated
        }
        if (becameUnpaused) {
            wakeupSignal.trySend(Unit)
        }
    }

    suspend fun show(message: AppSnackbarMessage): Boolean {
        var dismissToInvoke: (() -> Unit)? = null
        val accepted = mutex.withLock {
            val key = message.dedupeKey
            if (key != null && key in activeDedupeKeys) {
                return@withLock false
            }

            if (pendingQueue.size >= maxQueueSize && !evictOldestLowestSeverityIfEligibleLocked(message.severity)) {
                return@withLock false
            }

            if (key != null) {
                activeDedupeKeys.add(key)
            }

            if (message.severity == AppSnackbarSeverity.Error) {
                val insertIndex = pendingQueue.indexOfFirst { it.severity != AppSnackbarSeverity.Error }
                    .let { if (it == -1) pendingQueue.size else it }
                pendingQueue.add(insertIndex, message)

                val active = currentMessage
                if (active != null && active.severity != AppSnackbarSeverity.Error) {
                    dismissToInvoke = clearCurrentLocked()
                }
            } else {
                pendingQueue.addLast(message)
            }

            wakeupSignal.trySend(Unit)
            true
        }
        dismissToInvoke?.invoke()
        return accepted
    }

    /**
     * Dismisses the currently visible snackbar (if any) without clearing queued messages.
     * Returns `true` if an active snackbar was dismissed.
     */
    suspend fun dismissCurrent(): Boolean {
        val dismissToInvoke = mutex.withLock {
            if (currentMessage == null) return false
            clearCurrentLocked()
        }
        dismissToInvoke?.invoke()
        return true
    }

    /**
     * Clears all pending queued messages, resets deduplication state, and dismisses the
     * currently visible snackbar (if any).
     */
    suspend fun clear() {
        val dismissToInvoke = mutex.withLock {
            pendingQueue.clear()
            activeDedupeKeys.clear()
            val dismiss = currentDismissAction
            currentMessage = null
            currentDismissAction = null
            activeDismissAction = null
            dismiss
        }
        dismissToInvoke?.invoke()
    }

    /**
     * Non-suspending best-effort dismissal of the currently visible snackbar (e.g. from keyboard
     * `Key.Escape` handlers). Returns `true` if an active snackbar dismiss handler was invoked.
     */
    fun tryDismissCurrent(): Boolean {
        val dismiss = activeDismissAction ?: return false
        dismiss()
        return true
    }

    internal suspend fun tryNextMessage(): AppSnackbarMessage? = mutex.withLock {
        if (modalDialogTokens.value.isNotEmpty()) return@withLock null
        val next = pendingQueue.removeFirstOrNull() ?: return@withLock null
        currentMessage = next
        currentDismissAction = null
        activeDismissAction = null
        next
    }

    internal suspend fun awaitNextMessage(): AppSnackbarMessage {
        while (true) {
            modalDialogTokens.first { it.isEmpty() }
            val next = tryNextMessage()
            if (next != null) return next
            wakeupSignal.receive()
        }
    }

    internal suspend fun registerDismissHandler(
        message: AppSnackbarMessage,
        onDismiss: () -> Unit,
    ): Boolean = mutex.withLock {
        if (currentMessage !== message) return@withLock false
        currentDismissAction = onDismiss
        activeDismissAction = onDismiss
        true
    }

    internal suspend fun onFinished(message: AppSnackbarMessage) {
        withContext(NonCancellable) {
            mutex.withLock {
                if (currentMessage === message) {
                    clearCurrentLocked()
                }
            }
        }
    }

    private fun evictOldestLowestSeverityIfEligibleLocked(incomingSeverity: AppSnackbarSeverity): Boolean {
        var evictIndex = 0
        var lowestRank = pendingQueue[0].severity.evictionRank()
        for (index in 1 until pendingQueue.size) {
            val rank = pendingQueue[index].severity.evictionRank()
            if (rank < lowestRank) {
                lowestRank = rank
                evictIndex = index
            }
        }
        if (incomingSeverity.evictionRank() < lowestRank) {
            return false
        }
        val evicted = pendingQueue.removeAt(evictIndex)
        evicted.dedupeKey?.let { key ->
            if (currentMessage?.dedupeKey != key && pendingQueue.none { it.dedupeKey == key }) {
                activeDedupeKeys.remove(key)
            }
        }
        return true
    }

    private fun clearCurrentLocked(): (() -> Unit)? {
        val active = currentMessage
        val dismiss = currentDismissAction
        currentMessage = null
        currentDismissAction = null
        activeDismissAction = null
        active?.dedupeKey?.let { key ->
            if (pendingQueue.none { it.dedupeKey == key }) {
                activeDedupeKeys.remove(key)
            }
        }
        return dismiss
    }
}

@Composable
fun AppSnackbarHost(
    manager: AppSnackbarManager,
    modifier: Modifier = Modifier,
    snackbarModifier: Modifier = Modifier,
) {
    AppSnackbarHost(
        manager = manager,
        hostState = remember { SnackbarHostState() },
        modifier = modifier,
        snackbarModifier = snackbarModifier,
    )
}

@Composable
internal fun AppSnackbarHost(
    manager: AppSnackbarManager,
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    snackbarModifier: Modifier = Modifier,
) {
    val modalOverlayRegistry = LocalModalOverlayRegistry.current

    LaunchedEffect(manager, hostState) {
        while (true) {
            val message = manager.awaitNextMessage()
            val stillActive = manager.registerDismissHandler(message) {
                hostState.currentSnackbarData?.dismiss()
            }
            if (!stillActive) {
                continue
            }
            val visuals = AppSnackbarVisuals(
                message = message.text,
                actionLabel = message.actionLabel,
                duration = message.duration,
                severity = message.severity,
                secondaryActionLabel = message.secondaryActionLabel,
            )
            try {
                val result = hostState.showSnackbar(visuals)
                if (result == SnackbarResult.ActionPerformed) {
                    message.onAction?.invoke()
                } else if (visuals.isSecondaryActionTriggered) {
                    message.onSecondaryAction?.invoke()
                }
            } finally {
                manager.onFinished(message)
            }
        }
    }

    SnackbarHost(
        hostState = hostState,
        modifier = modifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .onPreviewKeyEvent { event ->
                if (
                    event.type == KeyEventType.KeyDown &&
                    event.key == Key.Escape &&
                    modalOverlayRegistry?.hasActiveOverlay != true
                ) {
                    val currentData = hostState.currentSnackbarData
                    if (currentData != null) {
                        currentData.dismiss()
                        true
                    } else {
                        false
                    }
                } else {
                    false
                }
            },
    ) { data ->
        val visuals = data.visuals as? AppSnackbarVisuals
        val severity = visuals?.severity ?: AppSnackbarSeverity.Info
        val liveRegionRole = if (severity == AppSnackbarSeverity.Error) {
            StatusLiveRegionRole.Alert
        } else {
            StatusLiveRegionRole.Status
        }
        val colorScheme = MaterialTheme.colorScheme
        val focusRingColor = resolveSnackbarFocusRingColor(colorScheme)
        val focusRingHaloColor = resolveSnackbarFocusRingHaloColor(colorScheme)
        val dismissLabel = appStringResource(AppStrings.common_dismiss)

        Snackbar(
            modifier = snackbarModifier.widthIn(min = 280.dp, max = 560.dp),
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
                        modifier = Modifier
                            .size(20.dp)
                            .testTag(appSnackbarSeverityIconTag(severity)),
                    )
                    Text(
                        text = data.visuals.message,
                        modifier = Modifier
                            .weight(1f)
                            .statusLiveRegion(liveRegionRole),
                    )
                    data.visuals.actionLabel?.let { label ->
                        Spacer(Modifier.width(4.dp))
                        val actionInteractionSource = remember { MutableInteractionSource() }
                        val actionFocused by actionInteractionSource.collectIsFocusedAsState()
                        TextButton(
                            onClick = data::performAction,
                            interactionSource = actionInteractionSource,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = severity.actionColor(),
                            ),
                            modifier = Modifier.yanamixFocusRing(
                                focused = actionFocused,
                                shape = ButtonDefaults.textShape,
                                inset = true,
                                ringColor = focusRingColor,
                                haloColor = focusRingHaloColor,
                            ),
                        ) {
                            Text(label)
                        }
                    }
                    visuals?.secondaryActionLabel?.let { secondaryLabel ->
                        val secondaryInteractionSource = remember { MutableInteractionSource() }
                        val secondaryFocused by secondaryInteractionSource.collectIsFocusedAsState()
                        TextButton(
                            onClick = {
                                if (hostState.currentSnackbarData === data && visuals.triggerSecondaryAction()) {
                                    data.dismiss()
                                }
                            },
                            interactionSource = secondaryInteractionSource,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = severity.contentColor(),
                            ),
                            modifier = Modifier.yanamixFocusRing(
                                focused = secondaryFocused,
                                shape = ButtonDefaults.textShape,
                                inset = true,
                                ringColor = focusRingColor,
                                haloColor = focusRingHaloColor,
                            ),
                        ) {
                            Text(secondaryLabel)
                        }
                    }
                    val closeInteractionSource = remember { MutableInteractionSource() }
                    val closeFocused by closeInteractionSource.collectIsFocusedAsState()
                    IconButton(
                        onClick = data::dismiss,
                        interactionSource = closeInteractionSource,
                        colors = IconButtonDefaults.iconButtonColors(
                            contentColor = severity.contentColor(),
                        ),
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .yanamixFocusRing(
                                focused = closeFocused,
                                shape = CircleShape,
                                inset = true,
                                ringColor = focusRingColor,
                                haloColor = focusRingHaloColor,
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = dismissLabel,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            },
        )
    }
}

/**
 * Resolves a snackbar focus ring color against [ColorScheme.inverseSurface], guaranteeing
 * >= 3:1 non-text contrast (WCAG 2.2 SC 2.4.7, SC 2.4.13, SC 1.4.11) across Light, Dark,
 * AMOLED, and seeded themes.
 */
fun resolveSnackbarFocusRingColor(colorScheme: ColorScheme): Color {
    val preferred = colorScheme.inversePrimary
    return if (contrastRatio(preferred, colorScheme.inverseSurface) >= MinNonTextContrastRatio) {
        preferred
    } else {
        readableNonTextColorOnBackground(colorScheme.inverseOnSurface, colorScheme.inverseSurface)
    }
}

/**
 * Resolves the contrasting outer halo color for dual-stroke snackbar focus rings on
 * [ColorScheme.inverseSurface].
 */
fun resolveSnackbarFocusRingHaloColor(colorScheme: ColorScheme): Color =
    if (colorScheme.inverseSurface.luminance() < 0.5f) {
        Color.Black
    } else {
        Color.White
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

internal fun AppSnackbarSeverity.icon(): ImageVector = when (this) {
    AppSnackbarSeverity.Info -> Icons.Filled.Info
    AppSnackbarSeverity.Success -> Icons.Filled.CheckCircle
    AppSnackbarSeverity.Warning -> Icons.Filled.Warning
    AppSnackbarSeverity.Error -> Icons.Filled.Error
}
