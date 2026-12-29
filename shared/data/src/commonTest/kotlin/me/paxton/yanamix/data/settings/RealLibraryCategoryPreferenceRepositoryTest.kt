package me.paxton.yanamix.data.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.platform.api.storage.SettingsStore

class RealLibraryCategoryPreferenceRepositoryTest {
    private val serverId = ServerId("server-1")
    private val preference = LibraryCategoryPreference(
        listOf(LibraryCategoryVisibility(LibraryId("library-1"), visible = false)),
    )

    @Test
    fun successfulSetEmitsServerScopedPreferenceChange() = runTest {
        val bus = RecordingDataChangeBus()
        val repository = RealLibraryCategoryPreferenceRepository(InMemorySettingsStore(), bus)

        val result = repository.set(serverId, preference)

        assertIs<DomainResult.Success<Unit>>(result)
        assertEquals(
            listOf<DataChangeEvent>(DataChangeEvent.LibraryCategoryPreferenceChanged(serverId)),
            bus.emitted,
        )
    }

    @Test
    fun failedSetDoesNotEmitPreferenceChange() = runTest {
        val bus = RecordingDataChangeBus()
        val repository = RealLibraryCategoryPreferenceRepository(
            settingsStore = InMemorySettingsStore(failWrites = true),
            dataChangeBus = bus,
        )

        val result = repository.set(serverId, preference)

        assertIs<DomainResult.Failure>(result)
        assertTrue(bus.emitted.isEmpty())
    }

    @Test
    fun cancellationFromStorageIsRethrownInsteadOfMappedToFailure() = runTest {
        val bus = RecordingDataChangeBus()
        val repository = RealLibraryCategoryPreferenceRepository(
            settingsStore = InMemorySettingsStore(throwCancellation = true),
            dataChangeBus = bus,
        )

        assertFailsWith<CancellationException> { repository.set(serverId, preference) }
        assertTrue(bus.emitted.isEmpty())
    }

    private class RecordingDataChangeBus : DataChangeBus {
        private val flow = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = flow
        val emitted = mutableListOf<DataChangeEvent>()

        override fun emit(event: DataChangeEvent) {
            emitted += event
        }
    }

    private class InMemorySettingsStore(
        private val failWrites: Boolean = false,
        private val throwCancellation: Boolean = false,
    ) : SettingsStore {
        private val strings = mutableMapOf<String, String?>()
        private val booleans = mutableMapOf<String, Boolean?>()

        override suspend fun readString(key: String): String? = strings[key]

        override suspend fun writeString(key: String, value: String?) {
            if (throwCancellation) throw CancellationException("test cancellation")
            if (failWrites) error("write failed")
            strings[key] = value
        }

        override suspend fun readBoolean(key: String): Boolean? = booleans[key]

        override suspend fun writeBoolean(key: String, value: Boolean?) {
            booleans[key] = value
        }
    }
}
