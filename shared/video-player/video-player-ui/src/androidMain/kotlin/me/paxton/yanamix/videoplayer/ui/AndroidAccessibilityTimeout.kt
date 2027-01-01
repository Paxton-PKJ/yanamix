package me.paxton.yanamix.videoplayer.ui

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Resolves the effective auto-hide timeout on Android, honoring active assistive technologies
 * (TalkBack / Switch Access) via [AccessibilityManager.getRecommendedTimeoutMillis] on API 29+
 * and touch exploration state on API 24-28.
 *
 * - If the user explicitly configured `Off` (`configuredTimeout == null`), always returns `null`.
 * - On API 29+, queries [AccessibilityManager.FLAG_CONTENT_CONTROLS]. If the platform returns
 *   [Int.MAX_VALUE] (or a negative overflow value), auto-hide is disabled (`null`); otherwise
 *   returns at least [configuredTimeout] so system accessibility settings only extend, never shorten.
 * - On API 24-28 (`minSdk = 24`), if touch exploration (TalkBack) is active, disables auto-hide
 *   (`null`); otherwise returns [configuredTimeout].
 */
internal fun resolveAndroidAutoHideTimeout(
    configuredTimeout: Duration?,
    sdkInt: Int,
    isTouchExplorationEnabled: Boolean,
    queryRecommendedTimeoutMillis: (Int) -> Int,
): Duration? {
    val baseTimeout = configuredTimeout ?: return null
    val baseMillis = baseTimeout.inWholeMilliseconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    return if (sdkInt >= Build.VERSION_CODES.Q) {
        val recommended = queryRecommendedTimeoutMillis(baseMillis)
        if (recommended == Int.MAX_VALUE || recommended < 0) {
            null
        } else {
            maxOf(baseMillis, recommended).milliseconds
        }
    } else if (isTouchExplorationEnabled) {
        null
    } else {
        baseTimeout
    }
}

@Composable
internal fun rememberAndroidEffectiveAutoHideTimeout(
    configuredTimeout: Duration?,
): Duration? {
    val context = LocalContext.current
    val accessibilityManager = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }
    var accessibilityVersion by remember { mutableIntStateOf(0) }

    DisposableEffect(accessibilityManager) {
        if (accessibilityManager == null) {
            return@DisposableEffect onDispose {}
        }
        val stateListener = AccessibilityManager.AccessibilityStateChangeListener {
            accessibilityVersion += 1
        }
        val touchExplorationListener = AccessibilityManager.TouchExplorationStateChangeListener {
            accessibilityVersion += 1
        }
        accessibilityManager.addAccessibilityStateChangeListener(stateListener)
        accessibilityManager.addTouchExplorationStateChangeListener(touchExplorationListener)
        onDispose {
            accessibilityManager.removeAccessibilityStateChangeListener(stateListener)
            accessibilityManager.removeTouchExplorationStateChangeListener(touchExplorationListener)
        }
    }

    return remember(configuredTimeout, accessibilityManager, accessibilityVersion) {
        if (accessibilityManager == null) {
            configuredTimeout
        } else {
            resolveAndroidAutoHideTimeout(
                configuredTimeout = configuredTimeout,
                sdkInt = Build.VERSION.SDK_INT,
                isTouchExplorationEnabled = accessibilityManager.isTouchExplorationEnabled,
                queryRecommendedTimeoutMillis = { baseMillis ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        accessibilityManager.getRecommendedTimeoutMillis(
                            baseMillis,
                            AccessibilityManager.FLAG_CONTENT_CONTROLS,
                        )
                    } else {
                        baseMillis
                    }
                },
            )
        }
    }
}
