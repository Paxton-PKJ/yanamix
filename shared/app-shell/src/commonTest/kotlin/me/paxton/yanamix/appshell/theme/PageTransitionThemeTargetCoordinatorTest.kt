package me.paxton.yanamix.appshell.theme

import kotlin.test.Test
import kotlin.test.assertEquals

class PageTransitionThemeTargetCoordinatorTest {

    @Test
    fun runningKeepsCommittedTargetUntilIdleThenCommitsLatest() {
        val coordinator = PageTransitionThemeTargetCoordinator(initialTarget = "library-scene")

        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(
                latestTarget = "settings-global",
                transitionRunning = true,
            ),
        )
        assertEquals(
            expected = "settings-global",
            actual = coordinator.targetFor(
                latestTarget = "settings-global",
                transitionRunning = false,
            ),
        )
    }

    @Test
    fun returningToDynamicSceneKeepsGlobalTargetUntilTransitionIsIdle() {
        val coordinator = PageTransitionThemeTargetCoordinator(initialTarget = "settings-global")

        assertEquals(
            expected = "settings-global",
            actual = coordinator.targetFor(
                latestTarget = "library-scene",
                transitionRunning = true,
            ),
        )
        assertEquals(
            expected = "library-scene",
            actual = coordinator.targetFor(
                latestTarget = "library-scene",
                transitionRunning = false,
            ),
        )
    }

    @Test
    fun rapidTabChangesCommitOnlyLatestTargetWhenTransitionBecomesIdle() {
        val coordinator = PageTransitionThemeTargetCoordinator(initialTarget = "library-scene")

        val targetsWhileRunning = listOf(
            coordinator.targetFor(latestTarget = "search-global", transitionRunning = true),
            coordinator.targetFor(latestTarget = "settings-global", transitionRunning = true),
            coordinator.targetFor(latestTarget = "details-scene", transitionRunning = true),
        )

        assertEquals(
            expected = listOf("library-scene", "library-scene", "library-scene"),
            actual = targetsWhileRunning,
        )
        assertEquals(
            expected = "details-scene",
            actual = coordinator.targetFor(
                latestTarget = "details-scene",
                transitionRunning = false,
            ),
        )
    }

    @Test
    fun sameTabTargetChangesCommitImmediatelyWhileTransitionIsIdle() {
        val coordinator = PageTransitionThemeTargetCoordinator(initialTarget = "library-scene-a")

        assertEquals(
            expected = "library-scene-b",
            actual = coordinator.targetFor(
                latestTarget = "library-scene-b",
                transitionRunning = false,
            ),
        )
        assertEquals(
            expected = "library-scene-c",
            actual = coordinator.targetFor(
                latestTarget = "library-scene-c",
                transitionRunning = false,
            ),
        )
    }
}
