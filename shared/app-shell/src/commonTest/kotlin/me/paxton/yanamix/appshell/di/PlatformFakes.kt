package me.paxton.yanamix.appshell.di

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

class FakeTokenStore : TokenStore {
    private val store = mutableMapOf<String, String>()
    override suspend fun read(key: String): String? = store[key]
    override suspend fun write(key: String, value: String?) {
        if (value != null) store[key] = value else store.remove(key)
    }
}

class FakeSettingsStore : SettingsStore {
    private val strings = mutableMapOf<String, String>()
    private val booleans = mutableMapOf<String, Boolean>()

    override suspend fun readString(key: String): String? = strings[key]
    override suspend fun writeString(key: String, value: String?) {
        if (value != null) strings[key] = value else strings.remove(key)
    }

    override suspend fun readBoolean(key: String): Boolean? = booleans[key]
    override suspend fun writeBoolean(key: String, value: Boolean?) {
        if (value != null) booleans[key] = value else booleans.remove(key)
    }
}

class FakeSecureStorage : SecureStorage {
    private val store = mutableMapOf<String, String>()
    override suspend fun read(key: SecureStorageKey): String? = store[key.value]
    override suspend fun write(key: SecureStorageKey, value: String?) {
        if (value != null) store[key.value] = value else store.remove(key.value)
    }

    override suspend fun remove(key: SecureStorageKey) {
        store.remove(key.value)
    }
}

class FakeNetworkMonitor : NetworkMonitor {
    private val mutableState = MutableStateFlow(NetworkState(isOnline = true))

    override val state: StateFlow<NetworkState> = mutableState.asStateFlow()
}

class FakeSystemLanguageProvider(
    private val languageTag: String? = "en",
) : SystemLanguageProvider {
    override fun currentLanguageTag(): String? = languageTag
}

class FakeAppFileSystem : AppFileSystem {
    override val directories: AppDirectories =
        AppDirectories(
            cache = FileRef("cache"),
            database = FileRef("database"),
            settings = FileRef("settings"),
            downloads = FileRef("downloads"),
            fonts = FileRef("fonts"),
            logs = FileRef("logs"),
        )

    override suspend fun exists(file: FileRef): Boolean = false
    override suspend fun readBytes(file: FileRef): ByteArray = ByteArray(0)
    override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = Unit
    override suspend fun delete(file: FileRef) = Unit
    override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = Unit
    override suspend fun createDirectories(directory: FileRef) = Unit
    override suspend fun moveAtomically(source: FileRef, target: FileRef) = Unit
}

class FakeAppLogger : AppLogger {
    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) = Unit
}

class FakePlatformServices(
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

val platformFakeModule get() = module {
    singleOf(::FakeTokenStore) bind TokenStore::class
    singleOf(::FakeSettingsStore) bind SettingsStore::class
    // Constructor DSL resolves even optional arguments from Koin; use the fake's default tag here.
    single { FakeSystemLanguageProvider() } bind SystemLanguageProvider::class
    single { FixedSystemAppearanceProvider() } bind SystemAppearanceProvider::class
    singleOf(::FakeSecureStorage) bind SecureStorage::class
    singleOf(::FakeNetworkMonitor) bind NetworkMonitor::class
    singleOf(::FakeAppFileSystem) bind AppFileSystem::class
    singleOf(::FakeAppLogger) bind AppLogger::class
    single { me.paxton.yanamix.platform.api.logging.NoopCrashReporter } bind CrashReporter::class
    single {
        FakePlatformServices(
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
}
