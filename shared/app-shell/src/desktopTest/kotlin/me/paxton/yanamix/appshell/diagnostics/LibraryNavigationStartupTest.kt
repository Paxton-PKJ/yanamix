package me.paxton.yanamix.appshell.diagnostics

import kotlin.test.Test

/** Full App/NavDisplay/Library. The controlled post-ready gate is not a natural stall. */
class LibraryNavigationStartupTest {
    @Test
    fun firstNavigationAndPinnedSidebarHaveMeasuredWorkAndPointerNavigation() =
        LibraryAppColdStartupTest().runNavigationStartup(blocked = false)

    @Test
    fun readyFullAppDrawGateHoldsQueuedInputUntilRelease() =
        LibraryAppColdStartupTest().runNavigationStartup(blocked = true)
}
