package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class AndroidAccessibilityTimeoutTest {

    @Test
    fun explicitOffAlwaysRemainsOffEvenWithAccessibilityEnabled() {
        var queried = false
        val resolved = resolveAndroidAutoHideTimeout(
            configuredTimeout = null,
            sdkInt = 34,
            isTouchExplorationEnabled = true,
            queryRecommendedTimeoutMillis = {
                queried = true
                10_000
            },
        )
        assertNull(resolved)
        assertEquals(false, queried)
    }

    @Test
    fun api29PlusExtendsTimeoutWhenRecommendedIsLongerAndNeverShortens() {
        val extended = resolveAndroidAutoHideTimeout(
            configuredTimeout = 3.seconds,
            sdkInt = 29,
            isTouchExplorationEnabled = false,
            queryRecommendedTimeoutMillis = { 15_000 },
        )
        assertEquals(15.seconds, extended)

        val preserved = resolveAndroidAutoHideTimeout(
            configuredTimeout = 30.seconds,
            sdkInt = 34,
            isTouchExplorationEnabled = false,
            queryRecommendedTimeoutMillis = { 10_000 },
        )
        assertEquals(30.seconds, preserved)
    }

    @Test
    fun api29PlusDisablesAutoHideWhenRecommendedIsMaxValue() {
        val disabled = resolveAndroidAutoHideTimeout(
            configuredTimeout = 3.seconds,
            sdkInt = 34,
            isTouchExplorationEnabled = true,
            queryRecommendedTimeoutMillis = { Int.MAX_VALUE },
        )
        assertNull(disabled)
    }

    @Test
    fun api24To28DisablesAutoHideOnlyWhenTouchExplorationIsActive() {
        val withTalkBack = resolveAndroidAutoHideTimeout(
            configuredTimeout = 3.seconds,
            sdkInt = 28,
            isTouchExplorationEnabled = true,
            queryRecommendedTimeoutMillis = { error("Must not query API 29 method on API 28") },
        )
        assertNull(withTalkBack)

        val withoutTalkBack = resolveAndroidAutoHideTimeout(
            configuredTimeout = 10.seconds,
            sdkInt = 24,
            isTouchExplorationEnabled = false,
            queryRecommendedTimeoutMillis = { error("Must not query API 29 method on API 24") },
        )
        assertEquals(10.seconds, withoutTalkBack)
    }
}
