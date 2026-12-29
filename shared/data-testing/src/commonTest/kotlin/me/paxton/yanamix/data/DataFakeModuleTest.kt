package me.paxton.yanamix.data

import kotlinx.coroutines.Job
import me.paxton.yanamix.data.fake.FakeMediaRepository
import me.paxton.yanamix.data.media.FakeMediaUserDataUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DataFakeModuleTest {
    @Test
    fun independentDataApplicationsDoNotShareOrCloseEachOthersSettings() {
        val first = koinApplication { modules(settingsModule(), dataFakeModule) }
        val second = koinApplication { modules(settingsModule(), dataFakeModule) }
        try {
            val firstSettings = first.koin.get<SettingsRepository>()
            val secondSettings = second.koin.get<SettingsRepository>()
            val firstJob = first.koin.get<FakeDataResources>().scope.coroutineContext[Job]!!
            val secondJob = second.koin.get<FakeDataResources>().scope.coroutineContext[Job]!!
            assertNotSame(firstSettings, secondSettings)
            assertNotSame(firstJob, secondJob)
            first.close()
            assertFalse(firstJob.isActive)
            assertTrue(firstJob.isCompleted)
            assertSame(secondSettings, second.koin.get<SettingsRepository>())
            assertTrue(secondJob.isActive)
            second.close()
            assertTrue(secondJob.isCompleted)
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun fakeDataModuleUsesFakeMediaRepositoryWithoutDatasource() {
        val application = koinApplication { modules(dataFakeModule) }
        try {
            assertIs<FakeMediaRepository>(application.koin.get<MediaRepository>())
            assertIs<FakeMediaUserDataUseCase>(application.koin.get<MediaUserDataUseCase>())
        } finally {
            application.close()
        }
    }

    private fun settingsModule() = module {
        single<SettingsStore> { MemorySettingsStore() }
    }

    private class MemorySettingsStore : SettingsStore {
        override suspend fun readString(key: String): String? = null
        override suspend fun writeString(key: String, value: String?) = Unit
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}
