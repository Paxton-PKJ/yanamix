package me.paxton.yanamix.platform.android

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.file.JvmAppFileSystem
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.FileCrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.platform.api.logging.PlatformLogResources
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.platform.api.storage.CachingTokenStore
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.dsl.onClose

fun androidPlatformModule(context: Context, isTv: Boolean = false): Module {
    val appContext = context.applicationContext
    return module {
        single { appContext }
        single { CachingTokenStore(AndroidTokenStore(appContext)) }.onClose { it?.close() } bind TokenStore::class
        single { AndroidSettingsStore(appContext) } bind SettingsStore::class
        single { AndroidSystemLanguageProvider } bind SystemLanguageProvider::class
        single { AndroidSystemAppearanceProvider(appContext) }.onClose { it?.close() } bind SystemAppearanceProvider::class
        single { AndroidSecureStorage(appContext) } bind SecureStorage::class
        single { AndroidNetworkMonitor(appContext) }.onClose { it?.close() } bind NetworkMonitor::class
        single { AndroidAppFileSystem(appContext) } bind AppFileSystem::class
        // 日志跨进程存活（ADR-0068「一条阶段间依赖」）：内存段容量沿用原先的 2000，另落盘到 logs 目录。
        // 该目录在 filesDir 下而非 cacheDir，故不会被系统回收。
        single {
            PlatformLogResources(
                logsDirectory = File(get<AppFileSystem>().directories.logs.value),
                delegate = AndroidAppLogger,
                defaultMinLevel = resolveAndroidDefaultLogLevel(appContext),
                settingsStore = get(),
            )
        } onClose { it?.close() }
        single { get<PlatformLogResources>().levelController }
        single { get<PlatformLogResources>().storage } bind LogStorage::class
        single<AppLogger> { get<PlatformLogResources>().logger }
        single {
            FileCrashReporter(
                logsDirectory = File(get<AppFileSystem>().directories.logs.value),
                platformId = if (isTv) "android-tv" else "android-mobile",
            )
        } bind CrashReporter::class
        single<DiagnosticBundleExporter> {
            if (isTv) {
                AndroidTvDiagnosticBundleExporter(appContext)
            } else {
                AndroidMobileDiagnosticBundleExporter(appContext)
            }
        }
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

internal fun resolveAndroidDefaultLogLevel(context: Context): LogLevel {
    val applicationInfo = context.applicationInfo
    val isDebuggable = applicationInfo != null &&
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    return if (isDebuggable) LogLevel.Verbose else LogLevel.Info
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

class AndroidSettingsStore private constructor(
    private val preferencesProvider: () -> SharedPreferences,
) : SettingsStore {
    constructor(context: Context) : this(
        preferencesProvider = { context.applicationContext.privatePreferences("yanamix_settings") },
    )

    internal constructor(preferences: SharedPreferences) : this(
        preferencesProvider = { preferences },
    )

    private val preferences by lazy { preferencesProvider() }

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

    override suspend fun writeBatch(entries: List<SettingsStoreEntry>) = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext
        preferences.editAndCommit {
            entries.forEach { entry ->
                when (entry) {
                    is SettingsStoreEntry.StringEntry -> {
                        val value = entry.value
                        if (value != null) putString(entry.key, value) else remove(entry.key)
                    }
                    is SettingsStoreEntry.BooleanEntry -> {
                        val value = entry.value
                        if (value != null) putBoolean(entry.key, value) else remove(entry.key)
                    }
                }
            }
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

internal data class AndroidNetworkCapabilitiesSnapshot(
    val hasInternet: Boolean,
    val type: NetworkType,
)

internal interface AndroidNetworkCallbackReceiver {
    fun onAvailable(network: Any)
    fun onCapabilitiesChanged(network: Any, capabilities: AndroidNetworkCapabilitiesSnapshot)
    fun onLost(network: Any)
}

internal interface AndroidNetworkCallbackRegistrar {
    fun readInitialNetwork(): Pair<Any, AndroidNetworkCapabilitiesSnapshot>?
    fun register(receiver: AndroidNetworkCallbackReceiver): () -> Unit
}

private class AndroidConnectivityManagerRegistrar(
    private val connectivityManager: ConnectivityManager,
) : AndroidNetworkCallbackRegistrar {
    override fun readInitialNetwork(): Pair<Any, AndroidNetworkCapabilitiesSnapshot>? {
        val network = connectivityManager.activeNetwork ?: return null
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return null
        return network to capabilities.toSnapshot()
    }

    override fun register(receiver: AndroidNetworkCallbackReceiver): () -> Unit {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                receiver.onAvailable(network)
            }

            override fun onLost(network: Network) {
                receiver.onLost(network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                receiver.onCapabilitiesChanged(network, networkCapabilities.toSnapshot())
            }
        }
        connectivityManager.registerDefaultNetworkCallback(callback)
        return { connectivityManager.unregisterNetworkCallback(callback) }
    }
}

internal fun NetworkCapabilities.toSnapshot(): AndroidNetworkCapabilitiesSnapshot {
    val type = when {
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.Wifi
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.Cellular
        hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.Ethernet
        hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkType.Other
        else -> NetworkType.Other
    }
    return AndroidNetworkCapabilitiesSnapshot(
        hasInternet = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        type = type,
    )
}

class AndroidNetworkMonitor internal constructor(
    registrar: AndroidNetworkCallbackRegistrar,
) : NetworkMonitor {
    constructor(context: Context) : this(
        AndroidConnectivityManagerRegistrar(
            context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager,
        ),
    )

    private val lock = Any()
    // registerDefaultNetworkCallback tracks only the single system default network: once a new
    // default network becomes available, Android stops sending callbacks (including onLost) for
    // the previous default network, and onLost only applies to the last default network.
    private var currentNetwork: Any? = null
    private var currentCapabilities: AndroidNetworkCapabilitiesSnapshot? = null
    // Retained only across the brief onAvailable(new) -> onCapabilitiesChanged(new) window so a
    // seamless default-network switch does not emit a spurious Online -> Offline -> Online edge.
    // Evicted as soon as the new default network reports capabilities (online or offline) or is lost.
    private var handoverNetwork: Any? = null
    private var handoverCapabilities: AndroidNetworkCapabilitiesSnapshot? = null
    private var closed = false
    private val mutableState: MutableStateFlow<NetworkState>
    private val unregister: () -> Unit

    override val state: StateFlow<NetworkState>

    private val receiver = object : AndroidNetworkCallbackReceiver {
        override fun onAvailable(network: Any) {
            synchronized(lock) {
                if (closed) return
                if (network != currentNetwork) {
                    val previousCapabilities = currentCapabilities
                    if (currentNetwork != null && previousCapabilities != null && previousCapabilities.hasInternet) {
                        handoverNetwork = currentNetwork
                        handoverCapabilities = previousCapabilities
                    } else {
                        handoverNetwork = null
                        handoverCapabilities = null
                    }
                    currentNetwork = network
                    currentCapabilities = null
                }
                mutableState.value = deriveStateLocked()
            }
        }

        override fun onCapabilitiesChanged(network: Any, capabilities: AndroidNetworkCapabilitiesSnapshot) {
            synchronized(lock) {
                if (closed) return
                if (network == handoverNetwork && network != currentNetwork) {
                    handoverCapabilities = capabilities
                } else {
                    currentNetwork = network
                    currentCapabilities = capabilities
                    handoverNetwork = null
                    handoverCapabilities = null
                }
                mutableState.value = deriveStateLocked()
            }
        }

        override fun onLost(network: Any) {
            synchronized(lock) {
                if (closed) return
                when (network) {
                    currentNetwork -> {
                        currentNetwork = null
                        currentCapabilities = null
                        handoverNetwork = null
                        handoverCapabilities = null
                    }
                    handoverNetwork -> {
                        handoverNetwork = null
                        handoverCapabilities = null
                    }
                }
                mutableState.value = deriveStateLocked()
            }
        }
    }

    init {
        val initialState = synchronized(lock) {
            registrar.readInitialNetwork()?.let { (network, capabilities) ->
                currentNetwork = network
                currentCapabilities = capabilities
            }
            deriveStateLocked()
        }
        mutableState = MutableStateFlow(initialState)
        state = mutableState.asStateFlow()
        unregister = registrar.register(receiver)
    }

    fun close() {
        val toUnregister = synchronized(lock) {
            if (closed) return
            closed = true
            currentNetwork = null
            currentCapabilities = null
            handoverNetwork = null
            handoverCapabilities = null
            unregister
        }
        toUnregister()
    }

    private fun deriveStateLocked(): NetworkState {
        val activeCapabilities = currentCapabilities ?: handoverCapabilities
        return if (activeCapabilities != null && activeCapabilities.hasInternet) {
            NetworkState(isOnline = true, type = activeCapabilities.type)
        } else {
            NetworkState(isOnline = false, type = NetworkType.Offline)
        }
    }
}

object AndroidSystemLanguageProvider : SystemLanguageProvider {
    override fun currentLanguageTag(): String = Locale.getDefault().toLanguageTag()
}

class AndroidAppFileSystem(context: Context) : JvmAppFileSystem() {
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
