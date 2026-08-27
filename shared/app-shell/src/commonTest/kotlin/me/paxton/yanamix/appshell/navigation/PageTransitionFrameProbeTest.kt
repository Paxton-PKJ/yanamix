package me.paxton.yanamix.appshell.navigation

import kotlin.test.Test
import kotlin.test.assertEquals

class PageTransitionFrameProbeTest {
    @Test
    fun libraryBrowseTransitionIncludesLibraryAndCurrentTabItemCount() {
        assertEquals(
            " 库=电影 条目数=137",
            formatLibraryBrowseProbeContext(
                fromRoute = "Library",
                toRoute = "LibraryBrowse",
                context = LibraryBrowseProbeContext("电影", 137),
            ),
        )
    }

    @Test
    fun unrelatedTransitionDoesNotLeakPreviousLibraryContext() {
        assertEquals(
            "",
            formatLibraryBrowseProbeContext(
                fromRoute = "Library",
                toRoute = "Details",
                context = LibraryBrowseProbeContext("陈旧库", 999),
            ),
        )
    }

    @Test
    fun libraryBrowseLoadingStateIsExplicitlyUnknown() {
        assertEquals(
            " 库=电视剧 条目数=n/a",
            formatLibraryBrowseProbeContext(
                fromRoute = "LibraryBrowse",
                toRoute = "Library",
                context = LibraryBrowseProbeContext("电视剧", null),
            ),
        )
    }
}
