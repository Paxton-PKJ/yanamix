package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryCategoryEditorTest {
    private val serverId = ServerId("srv-1")
    private val libA = LibrarySummary(LibraryId("a"), serverId, "Movies")
    private val libB = LibrarySummary(LibraryId("b"), serverId, "Shows")

    @Test
    fun noNetChangeOnDismissSkipsPersistenceAndLocalRebuild() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = RecordingPreferenceRepo()
        val editor = LibraryCategoryEditor(repo, serverId, scope)
        editor.syncLoaded(
            libraries = listOf(libA, libB),
            preference = LibraryCategoryPreference(
                listOf(
                    LibraryCategoryVisibility(libA.id, visible = true),
                    LibraryCategoryVisibility(libB.id, visible = true),
                ),
            ),
        )

        var rebuilds = 0
        editor.onSheetOpen()
        editor.setVisible(libA.id, visible = false)
        assertEquals(listOf(false, true), editor.categories.value.map { it.visible })
        // Revert before dismiss -> zero net change.
        editor.setVisible(libA.id, visible = true)
        editor.onSheetDismiss { rebuilds++ }
        scope.advanceUntilIdle()

        assertEquals(0, rebuilds)
        assertEquals(0, repo.saved.size)
    }

    @Test
    fun reorderAndHidePersistsOnceAndRebuildsOnDismiss() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = RecordingPreferenceRepo()
        val editor = LibraryCategoryEditor(repo, serverId, scope)
        editor.syncLoaded(
            libraries = listOf(libA, libB),
            preference = LibraryCategoryPreference(
                listOf(
                    LibraryCategoryVisibility(libA.id, visible = true),
                    LibraryCategoryVisibility(libB.id, visible = true),
                ),
            ),
        )

        var rebuilds = 0
        editor.onSheetOpen()
        editor.reorder(listOf(libB.id)) // Missing libA must be appended safely.
        editor.setVisible(libA.id, visible = false)
        assertEquals(listOf(libB.id, libA.id), editor.categories.value.map { it.library.id })
        assertEquals(listOf(true, false), editor.categories.value.map { it.visible })
        assertEquals(0, repo.saved.size)

        editor.onSheetDismiss { rebuilds++ }
        scope.advanceUntilIdle()

        assertEquals(1, rebuilds)
        assertEquals(1, repo.saved.size)
        assertEquals(
            listOf(
                LibraryCategoryVisibility(libB.id, visible = true),
                LibraryCategoryVisibility(libA.id, visible = false),
            ),
            repo.saved.single().entries,
        )
    }

    private class RecordingPreferenceRepo : LibraryCategoryPreferenceRepository {
        val saved = mutableListOf<LibraryCategoryPreference>()

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(saved.lastOrNull() ?: LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            saved += preference
            return DomainResult.Success(Unit)
        }
    }
}
