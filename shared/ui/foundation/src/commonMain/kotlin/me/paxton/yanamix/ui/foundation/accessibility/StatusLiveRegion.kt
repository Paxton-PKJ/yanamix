package me.paxton.yanamix.ui.foundation.accessibility

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay

/** Default settle window (ms) for high-churn status counts such as search and library filters. */
const val DefaultStatusDebounceMillis: Long = 500L

/** Delay (ms) before announcing player buffering to avoid speech spam on sub-second blips. */
const val BufferingStatusDebounceMillis: Long = 400L

/** Settle window (ms) for continuous gesture HUD announcements (quantized volume/brightness, seek preview). */
const val GestureHudStatusDebounceMillis: Long = 300L

/**
 * Semantic role mapping for WCAG 2.2 SC 4.1.3 (Status Messages) live regions:
 * - [Status] / [Progress]: W3C Technique ARIA22 (`LiveRegionMode.Polite`)
 * - [Log]: W3C Technique ARIA23 (`LiveRegionMode.Polite`)
 * - [Alert]: W3C Technique ARIA19 (`LiveRegionMode.Assertive`) for urgent blocking errors
 */
enum class StatusLiveRegionRole(val liveRegionMode: LiveRegionMode) {
    Status(LiveRegionMode.Polite),
    Progress(LiveRegionMode.Polite),
    Log(LiveRegionMode.Polite),
    Alert(LiveRegionMode.Assertive),
}

/**
 * Marks a composable as an accessibility live region without moving keyboard or accessibility focus.
 *
 * When [announcement] is non-null, it is exposed as `contentDescription` on this semantics node
 * (useful for mounted status hosts or icon/spinner containers). When [announcement] is null, the
 * node's existing text semantics are announced as-is.
 */
fun Modifier.statusLiveRegion(
    mode: LiveRegionMode = LiveRegionMode.Polite,
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = semantics(mergeDescendants = mergeDescendants) {
    liveRegion = mode
    if (announcement != null) {
        contentDescription = announcement
    }
}

/**
 * Marks a composable as an accessibility live region using a WCAG 2.2 SC 4.1.3 [role].
 */
fun Modifier.statusLiveRegion(
    role: StatusLiveRegionRole,
    announcement: String? = null,
    mergeDescendants: Boolean = false,
): Modifier = statusLiveRegion(
    mode = role.liveRegionMode,
    announcement = announcement,
    mergeDescendants = mergeDescendants,
)

/**
 * A mounted live-region container that debounces rapid [message] updates before exposing them to
 * assistive technologies.
 *
 * Keeping the host node mounted in place avoids inconsistent remount announcements across TalkBack,
 * VoiceOver, and NVDA while preventing speech-queue flooding during rapid typing, filtering,
 * sub-second buffering blips, or 60 fps gesture drags.
 *
 * @param message Current status text, or null/blank when no status is active.
 * @param modifier Optional modifier (e.g. `testTag`). Must not alter sibling layout spacing when
 *   placed inside a `Box` or overlay container.
 * @param debounceMillis Minimum stability window before a non-null [message] is exposed.
 * @param mode Live region politeness mode (defaults to [LiveRegionMode.Polite]).
 * @param clearImmediatelyOnNull When true, transitioning [message] to null clears the announced
 *   content immediately so the next sustained status change re-announces cleanly.
 */
@Composable
fun DebouncedStatusRegion(
    message: String?,
    modifier: Modifier = Modifier,
    debounceMillis: Long = DefaultStatusDebounceMillis,
    mode: LiveRegionMode = LiveRegionMode.Polite,
    clearImmediatelyOnNull: Boolean = true,
) {
    val normalized = message?.takeIf { it.isNotBlank() }
    var settledMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(normalized, debounceMillis, clearImmediatelyOnNull) {
        if (normalized == null) {
            if (clearImmediatelyOnNull) {
                settledMessage = null
            } else {
                if (debounceMillis > 0L) delay(debounceMillis)
                settledMessage = null
            }
        } else {
            if (debounceMillis > 0L) {
                delay(debounceMillis)
            }
            settledMessage = normalized
        }
    }

    Box(
        modifier = modifier.statusLiveRegion(
            mode = mode,
            announcement = settledMessage.orEmpty(),
        ),
    )
}

/**
 * Overload accepting a WCAG 2.2 SC 4.1.3 [role].
 */
@Composable
fun DebouncedStatusRegion(
    message: String?,
    role: StatusLiveRegionRole,
    modifier: Modifier = Modifier,
    debounceMillis: Long = DefaultStatusDebounceMillis,
    clearImmediatelyOnNull: Boolean = true,
) {
    DebouncedStatusRegion(
        message = message,
        modifier = modifier,
        debounceMillis = debounceMillis,
        mode = role.liveRegionMode,
        clearImmediatelyOnNull = clearImmediatelyOnNull,
    )
}
