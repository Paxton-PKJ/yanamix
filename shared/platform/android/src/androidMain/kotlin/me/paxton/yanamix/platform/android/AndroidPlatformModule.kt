package me.paxton.yanamix.platform.android

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.PersistentLogStorage
import me.paxton.yanamix.platform.api.logging.StorageBackedLogger
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

fun androidPlatformModule(context: Context): Module {
    val appContext = context.applicationContext
    return module {
        single { appContext }
        single { AndroidTokenStore(appContext) } bind TokenStore::class
        single { AndroidSettingsStore(appContext) } bind SettingsStore::class
        single { AndroidSystemLanguageProvider } bind SystemLanguageProvider::class
        single { AndroidSystemAppearanceProvider(appContext) } bind SystemAppearanceProvider::class
        single { AndroidSecureStorage(appContext) } bind SecureStorage::class
        single { AndroidNetworkMonitor(appContext) } bind NetworkMonitor::class
        single { AndroidAppFileSystem(appContext) } bind AppFileSystem::class
        // 日志跨进程存活（ADR-0068「一条阶段间依赖」）：内存段容量沿用原先的 2000，另落盘到 logs 目录。
        // 该目录在 filesDir 下而非 cacheDir，故不会被系统回收。
        single {
            PersistentLogStorage(
                logsDirectory = File(get<AppFileSystem>().directories.logs.value),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            )
        } bind LogStorage::class
        single<AppLogger> {
            StorageBackedLogger(
                delegate = AndroidAppLogger,
                sink = get<PersistentLogStorage>(),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            )
        }
        single { NoopCrashReporter } bind CrashReporter::class
        // Eager PlatformServices is the concrete production lifecycle root: resolving it constructs
        // the appearance/network callbacks, persistent log drain, and filesystem initializer.
        single(createdAtStart = true) {
            AndroidPlatformServices(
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
}

class AndroidTokenStore(context: Context) : TokenStore {
    private val appContext = context.applicationContext
    private val preferences by lazy {
        appContext.encryptedPreferences("yanamix_tokens_encrypted")
    }

    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
        preferences.getString(key, null)
    }

    override suspend fun write(key: String, value: String?) = withContext(Dispatchers.IO) {
        preferences.editAndCommit {
            if (value != null) putString(key, value) else remove(key)
        }
    }
}

class AndroidSettingsStore(context: Context) : SettingsStore {
    private val appContext = context.applicationContext
    private val preferences by lazy {
        appContext.privatePreferences("yanamix_settings")
    }

    override suspend fun readString(key: String): String? = withContext(Dispatchers.IO) {
        preferences.getString(key, null)
    }

    override suspend fun writeString(key: String, value: String?) = withContext(Dispatchers.IO) {
        preferences.editAndCommit {
            if (value != null) putString(key, value) else remove(key)
        }
    }

    override suspend fun readBoolean(key: String): Boolean? = withContext(Dispatchers.IO) {
        if (preferences.contains(key)) preferences.getBoolean(key, false) else null
    }

    override suspend fun writeBoolean(key: String, value: Boolean?) = withContext(Dispatchers.IO) {
        preferences.editAndCommit {
            if (value != null) putBoolean(key, value) else remove(key)
        }
    }
}

class AndroidSecureStorage(context: Context) : SecureStorage {
    private val appContext = context.applicationContext
    private val preferences by lazy {
        appContext.encryptedPreferences("yanamix_secure_storage_encrypted")
    }

    override suspend fun read(key: SecureStorageKey): String? = withContext(Dispatchers.IO) {
        preferences.getString(key.value, null)
    }

    override suspend fun write(key: SecureStorageKey, value: String?) = withContext(Dispatchers.IO) {
        preferences.editAndCommit {
            if (value != null) putString(key.value, value) else remove(key.value)
        }
    }

    override suspend fun remove(key: SecureStorageKey) = withContext(Dispatchers.IO) {
        preferences.editAndCommit { remove(key.value) }
    }
}

class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mutableState = MutableStateFlow(readCurrentState())

    override val state: StateFlow<NetworkState> = mutableState.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mutableState.value = readCurrentState()
        }

        override fun onLost(network: Network) {
            mutableState.value = readCurrentState()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            mutableState.value = readCurrentState()
        }
    }

    init {
        connectivityManager.registerDefaultNetworkCallback(callback)
    }

    private fun readCurrentState(): NetworkState {
        val network = connectivityManager.activeNetwork
            ?: return NetworkState(isOnline = false, type = NetworkType.Offline)
        val capabilities = connectivityManager.getNetworkCapabilities(network)
            ?: return NetworkState(isOnline = false, type = NetworkType.Offline)
        val type = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.Wifi
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.Cellular
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.Ethernet
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkType.Other
            else -> NetworkType.Other
        }
        return NetworkState(
            isOnline = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            type = type,
        )
    }
}

object AndroidSystemLanguageProvider : SystemLanguageProvider {
    override fun currentLanguageTag(): String = Locale.getDefault().toLanguageTag()
}

class AndroidAppFileSystem(context: Context) : AppFileSystem {
    override val directories: AppDirectories = AppDirectories(
        cache = FileRef(context.cacheDir.absolutePath),
        database = FileRef(File(context.filesDir, "database").absolutePath),
        settings = FileRef(File(context.filesDir, "settings").absolutePath),
        downloads = FileRef(File(context.filesDir, "downloads").absolutePath),
        fonts = FileRef(File(context.filesDir, "fonts").absolutePath),
        // filesDir 而非 cacheDir：cacheDir 系统可随时回收，日志要跨进程存活（同 database，P3 先例）。
        logs = FileRef(File(context.filesDir, "logs").absolutePath),
    )

    init {
        directories.database.toFile().ensureDirectory()
        directories.settings.toFile().ensureDirectory()
        directories.downloads.toFile().ensureDirectory()
        directories.fonts.toFile().ensureDirectory()
        directories.logs.toFile().ensureDirectory()
    }

    override suspend fun exists(file: FileRef): Boolean = withContext(Dispatchers.IO) {
        file.toFile().exists()
    }

    override suspend fun readBytes(file: FileRef): ByteArray = withContext(Dispatchers.IO) {
        file.toFile().readBytes()
    }

    override suspend fun writeBytes(file: FileRef, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val target = file.toFile()
        target.parentFile?.ensureDirectory()
        target.writeBytes(bytes)
    }

    override suspend fun delete(file: FileRef) = withContext(Dispatchers.IO) {
        val target = file.toFile()
        if (target.exists()) {
            check(target.delete()) { "Failed to delete ${target.absolutePath}" }
        }
    }

    override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = withContext(Dispatchers.IO) {
        val root = allowedRoot.toFile().canonicalFile
        val target = directory.toFile().canonicalFile
        check(target != root && target.toPath().startsWith(root.toPath())) {
            "Refusing to recursively delete ${target.absolutePath} outside ${root.absolutePath}"
        }
        if (target.exists()) {
            check(target.deleteRecursively()) { "Failed to recursively delete ${target.absolutePath}" }
        }
    }

    override suspend fun createDirectories(directory: FileRef) = withContext(Dispatchers.IO) {
        directory.toFile().ensureDirectory()
    }
}

object AndroidAppLogger : AppLogger {
    override fun log(
        level: LogLevel,
        tag: String,
        message: String,
        cause: Throwable?,
        context: LogContext?,
    ) {
        // 在 tag 中编码域与操作，形如 `EmbyDatasource[Library/获取继续观看]`。
        // domain 用枚举 name（`Library`）而非本地化文案：logcat 面向开发者、须跨语言稳定；
        // 本地化只发生在应用内日志查看器（见 ADR-0048）。
        // 两者现均可空（传输层都不写），全空时不追加空方括号。
        val contextParts = listOfNotNull(context?.domain?.name, context?.operation)
        val enrichedTag = if (contextParts.isEmpty()) {
            tag
        } else {
            "$tag[${contextParts.joinToString("/")}]"
        }

        when (level) {
            LogLevel.Verbose -> Log.v(enrichedTag, message, cause)
            LogLevel.Debug -> Log.d(enrichedTag, message, cause)
            LogLevel.Info -> Log.i(enrichedTag, message, cause)
            LogLevel.Warning -> Log.w(enrichedTag, message, cause)
            LogLevel.Error -> Log.e(enrichedTag, message, cause)
        }
    }
}

class AndroidPlatformServices(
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

private fun Context.privatePreferences(name: String): SharedPreferences =
    getSharedPreferences(name, Context.MODE_PRIVATE)

// Restored ciphertext can predate the backup exclusions. Preserve it and report the
// original storage failure instead of deleting credentials or opening a plaintext store.
private fun Context.encryptedPreferences(name: String): SharedPreferences = try {
    val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
    EncryptedSharedPreferences.create(
        name,
        masterKeyAlias,
        this,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )
} catch (error: java.security.GeneralSecurityException) {
    throw IllegalStateException("Cannot open Android encrypted preferences: $name", error)
} catch (error: java.io.IOException) {
    throw IllegalStateException("Cannot read Android encrypted preferences: $name", error)
}

private inline fun SharedPreferences.editAndCommit(block: SharedPreferences.Editor.() -> Unit) {
    val committed = edit().apply(block).commit()
    check(committed) { "Failed to commit SharedPreferences ${this::class.java.name}" }
}

private fun FileRef.toFile(): File = File(value)

private fun File.ensureDirectory() {
    if (exists()) {
        check(isDirectory) { "Path is not a directory: $absolutePath" }
    } else {
        check(mkdirs()) { "Failed to create directory: $absolutePath" }
    }
}
