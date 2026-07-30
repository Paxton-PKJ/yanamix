package me.paxton.yanamix.data

import kotlin.test.Test
import kotlin.test.assertIs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.data.fake.FakeMediaRepository
import me.paxton.yanamix.data.media.CachingMediaRepository
import me.paxton.yanamix.data.media.FakeMediaUserDataUseCase
import me.paxton.yanamix.data.media.MediaUserDataUseCase
import me.paxton.yanamix.data.media.RealMediaUserDataUseCase
import me.paxton.yanamix.data.playback.RealPlaybackUseCase
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.FixedSystemAppearanceProvider
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.bind
import org.koin.dsl.module

class DataModuleTest {
    @Test
    fun fakeDataModuleUsesFakeMediaRepositoryWithoutDatasource() {
        val koin = startKoin { modules(dataFakeModule) }.koin
        try {
            assertIs<FakeMediaRepository>(koin.get<MediaRepository>())
            assertIs<FakeMediaUserDataUseCase>(koin.get<MediaUserDataUseCase>())
        } finally {
            stopKoin()
        }
    }

    @Test
    fun realServerModuleUsesRealMediaRepositoryWhenPlatformAndDatasourceAreProvided() {
        val supportModule = module {
            single { FakeDatasource() } bind MediaDatasource::class
            single { MemorySettingsStore() } bind SettingsStore::class
            single { TestSystemLanguageProvider() } bind SystemLanguageProvider::class
            single { FixedSystemAppearanceProvider() } bind SystemAppearanceProvider::class
            single { MemoryTokenStore() } bind TokenStore::class
            single { MemorySecureStorage() } bind SecureStorage::class
            single { TestNetworkMonitor() } bind NetworkMonitor::class
            single { TestFileSystem() } bind AppFileSystem::class
            single { TestLogger() } bind AppLogger::class
            single { NoopCrashReporter } bind CrashReporter::class
            single {
                TestPlatformServices(
                    tokenStore = get(),
                    secureStorage = get(),
                    settingsStore = get(),
                    systemLanguageProvider = get(),
                    systemAppearanceProvider = get(),
                    networkMonitor = get(),
                    fileSystem = get(),
                    logger = get(),
                    crashReporter = get(),
                )
            } bind PlatformServices::class
            single { FakeMediaPlayerFactory() } bind MediaPlayerFactory::class
        }
        val koin = startKoin { modules(supportModule, dataRealServerModule) }.koin
        try {
            assertIs<CachingMediaRepository>(koin.get<MediaRepository>())
            assertIs<RealMediaUserDataUseCase>(koin.get<MediaUserDataUseCase>())
            assertIs<RealPlaybackUseCase>(koin.get<me.paxton.yanamix.data.playback.PlaybackUseCase>())
        } finally {
            stopKoin()
        }
    }

    private class FakeDatasource : MediaDatasource {
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> = unsupported()
        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> = DatasourceResult.Success(session)
        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> = DatasourceResult.Success(Unit)
        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class TestSystemLanguageProvider : SystemLanguageProvider {
        override fun currentLanguageTag(): String = "en"
    }

    private class MemorySecureStorage : SecureStorage {
        private val values = mutableMapOf<String, String>()
        override suspend fun read(key: SecureStorageKey): String? = values[key.value]
        override suspend fun write(key: SecureStorageKey, value: String?) {
            if (value == null) values.remove(key.value) else values[key.value] = value
        }
        override suspend fun remove(key: SecureStorageKey) {
            values.remove(key.value)
        }
    }

    private class TestNetworkMonitor : NetworkMonitor {
        private val mutableState = MutableStateFlow(NetworkState(isOnline = true))
        override val state: StateFlow<NetworkState> = mutableState.asStateFlow()
    }

    private class TestFileSystem : AppFileSystem {
        override val directories: AppDirectories = AppDirectories(
            cache = FileRef("build/test-cache"),
            settings = FileRef("build/test-settings"),
            downloads = FileRef("build/test-downloads"),
            fonts = FileRef("build/test-fonts"),
        )

        override suspend fun exists(file: FileRef): Boolean = false
        override suspend fun readBytes(file: FileRef): ByteArray = ByteArray(0)
        override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = Unit
        override suspend fun delete(file: FileRef) = Unit
        override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = Unit
        override suspend fun createDirectories(directory: FileRef) = Unit
    }

    private class TestLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }

    private class TestPlatformServices(
        override val tokenStore: TokenStore,
        override val secureStorage: SecureStorage,
        override val settingsStore: SettingsStore,
        override val systemLanguageProvider: SystemLanguageProvider,
        override val systemAppearanceProvider: SystemAppearanceProvider,
        override val networkMonitor: NetworkMonitor,
        override val fileSystem: AppFileSystem,
        override val logger: AppLogger,
        override val crashReporter: CrashReporter,
    ) : PlatformServices

    private class FakeMediaPlayerFactory : MediaPlayerFactory {
        override val capabilities: PlayerCapabilities = PlayerCapabilities()
        override suspend fun createPlayer(): MediaPlayer = error("not needed")
    }
}
