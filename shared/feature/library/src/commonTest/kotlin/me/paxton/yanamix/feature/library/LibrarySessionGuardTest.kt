package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.SessionIdentity

class LibrarySessionGuardTest {
    private val serverId = ServerId("srv-1")

    @Test
    fun readSessionIdentityMapsActiveLoggedOutUnsupportedAndFailure() = runTest {
        var nextResult: () -> DomainResult<SessionIdentity> = { DomainResult.Success(SessionIdentity.Active("acct-1")) }
        val guard = LibrarySessionGuard(FakeSessionMediaRepo { nextResult() }, serverId)

        assertEquals(LibrarySessionIdentityRead.Active("acct-1"), guard.readSessionIdentity())

        nextResult = { DomainResult.Success(SessionIdentity.LoggedOut) }
        assertEquals(LibrarySessionIdentityRead.LoggedOut, guard.readSessionIdentity())

        nextResult = { DomainResult.Failure(DomainError.Unsupported("not supported")) }
        assertEquals(LibrarySessionIdentityRead.Unsupported, guard.readSessionIdentity())

        nextResult = { DomainResult.Failure(DomainError.StorageFailure("disk err")) }
        assertIs<LibrarySessionIdentityRead.Failed>(guard.readSessionIdentity())

        nextResult = { throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> { guard.readSessionIdentity() }
    }

    @Test
    fun checkSessionDetectsSupersededAndIgnoresUnsupportedOrigin() = runTest {
        var currentIdentity: DomainResult<SessionIdentity> = DomainResult.Success(SessionIdentity.Active("acct-1"))
        val guard = LibrarySessionGuard(FakeSessionMediaRepo { currentIdentity }, serverId)

        assertEquals(
            LibrarySessionCheckResult.Valid,
            guard.checkSession(LibrarySessionIdentityRead.Unsupported),
        )
        assertEquals(
            LibrarySessionCheckResult.Valid,
            guard.checkSession(LibrarySessionIdentityRead.Active("acct-1")),
        )

        currentIdentity = DomainResult.Success(SessionIdentity.Active("acct-2"))
        assertEquals(
            LibrarySessionCheckResult.Superseded,
            guard.checkSession(LibrarySessionIdentityRead.Active("acct-1")),
        )

        guard.activeSessionIdentity = "acct-1"
        assertTrue(guard.isSessionSwitched("acct-2"))
        assertFalse(guard.isSessionSwitched("acct-1"))
        assertFalse(guard.isSessionSwitched(null))
    }

    private class FakeSessionMediaRepo(
        private val sessionProvider: () -> DomainResult<SessionIdentity>,
    ) : MediaRepository {
        override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<SessionIdentity> =
            sessionProvider()

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("unused")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("unused")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("unused")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("unused")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("unused")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("unused")
        override suspend fun resolveItemLibraryIds(
            serverId: ServerId,
            itemIds: Set<MediaId>,
        ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> = error("unused")
    }
}
