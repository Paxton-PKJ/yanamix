package me.paxton.yanamix.platform.desktop

import java.io.File
import java.net.NetworkInterface
import java.time.Instant
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.NoopCrashReporter
import me.paxton.yanamix.platform.api.network.NetworkMonitor
import me.paxton.yanamix.platform.api.network.NetworkState
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

fun desktopPlatformModule(): Module = module {
	single { DesktopAppPaths() }
	single { DesktopTokenStore(get()) } bind TokenStore::class
	single { DesktopSettingsStore(get()) } bind SettingsStore::class
	single { DesktopSecureStorage(get()) } bind SecureStorage::class
	single { DesktopNetworkMonitor } bind NetworkMonitor::class
	single { DesktopAppFileSystem(get()) } bind AppFileSystem::class
	single { DesktopAppLogger } bind AppLogger::class
	single { NoopCrashReporter } bind CrashReporter::class
	single {
		DesktopPlatformServices(
			tokenStore = get(),
			secureStorage = get(),
			settingsStore = get(),
			networkMonitor = get(),
			fileSystem = get(),
			logger = get(),
			crashReporter = get(),
		)
	} bind PlatformServices::class
}

class DesktopTokenStore(paths: DesktopAppPaths) : TokenStore {
	private val store = DesktopStringFileStore(File(paths.configDirectory, "tokens.properties"))

	override suspend fun read(key: String): String? = store.read(key)

	override suspend fun write(key: String, value: String?) = store.write(key, value)
}

class DesktopSettingsStore(paths: DesktopAppPaths) : SettingsStore {
	private val store = DesktopStringFileStore(File(paths.configDirectory, "settings.properties"))

	override suspend fun readString(key: String): String? = store.read(key)

	override suspend fun writeString(key: String, value: String?) = store.write(key, value)

	override suspend fun readBoolean(key: String): Boolean? = store.read(key)?.toBooleanStrict()

	override suspend fun writeBoolean(key: String, value: Boolean?) = store.write(key, value?.toString())
}

class DesktopSecureStorage(paths: DesktopAppPaths) : SecureStorage {
	private val store = DesktopStringFileStore(File(paths.configDirectory, "secure-storage.properties"))

	override suspend fun read(key: SecureStorageKey): String? = store.read(key.value)

	override suspend fun write(key: SecureStorageKey, value: String?) = store.write(key.value, value)

	override suspend fun remove(key: SecureStorageKey) = store.write(key.value, null)
}

object DesktopNetworkMonitor : NetworkMonitor {
	override val currentState: NetworkState
		get() {
			val hasActiveInterface = NetworkInterface.getNetworkInterfaces()
				.asSequence()
				.any { networkInterface ->
					networkInterface.isUp && !networkInterface.isLoopback && !networkInterface.isVirtual
				}

			return if (hasActiveInterface) {
				NetworkState(isOnline = true, type = NetworkType.Other)
			} else {
				NetworkState(isOnline = false, type = NetworkType.Offline)
			}
		}
}

class DesktopAppFileSystem(paths: DesktopAppPaths) : AppFileSystem {
	override val directories: AppDirectories = AppDirectories(
		cache = FileRef(paths.cacheDirectory.absolutePath),
		settings = FileRef(paths.configDirectory.absolutePath),
		downloads = FileRef(paths.downloadsDirectory.absolutePath),
	)

	init {
		paths.configDirectory.ensureDirectory()
		paths.cacheDirectory.ensureDirectory()
		paths.downloadsDirectory.ensureDirectory()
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

	override suspend fun createDirectories(directory: FileRef) = withContext(Dispatchers.IO) {
		directory.toFile().ensureDirectory()
	}
}

object DesktopAppLogger : AppLogger {
	override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?) {
		val line = "${Instant.now()} ${level.name}/$tag: $message"
		when (level) {
			LogLevel.Warning,
			LogLevel.Error -> System.err.println(line)
			LogLevel.Verbose,
			LogLevel.Debug,
			LogLevel.Info -> println(line)
		}
		cause?.printStackTrace(if (level == LogLevel.Warning || level == LogLevel.Error) System.err else System.out)
	}
}

class DesktopPlatformServices(
	override val tokenStore: TokenStore,
	override val secureStorage: SecureStorage,
	override val settingsStore: SettingsStore,
	override val networkMonitor: NetworkMonitor,
	override val fileSystem: AppFileSystem,
	override val logger: AppLogger,
	override val crashReporter: CrashReporter,
) : PlatformServices

class DesktopAppPaths {
	val configDirectory: File = appDataRoot().resolve("Yanamix")
	val cacheDirectory: File = cacheRoot().resolve("Yanamix")
	val downloadsDirectory: File = File(System.getProperty("user.home"), "Downloads").resolve("Yanamix")
}

private class DesktopStringFileStore(
	private val file: File,
) {
	private val mutex = Mutex()
	private var cachedProperties: Properties? = null

	suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
		mutex.withLock {
			loadCachedProperties().getProperty(key)
		}
	}

	suspend fun write(key: String, value: String?) = withContext(Dispatchers.IO) {
		mutex.withLock {
			file.parentFile?.ensureDirectory()
			val properties = loadCachedProperties()
			if (value != null) {
				properties.setProperty(key, value)
			} else {
				properties.remove(key)
			}
			file.outputStream().use { output ->
				properties.store(output, "Yanamix desktop platform store")
			}
		}
	}

	private fun loadCachedProperties(): Properties {
		val cached = cachedProperties
		if (cached != null) return cached
		return loadProperties().also { cachedProperties = it }
	}

	private fun loadProperties(): Properties = Properties().apply {
		if (file.exists()) {
			file.inputStream().use(::load)
		}
	}
}

private fun appDataRoot(): File {
	val osName = System.getProperty("os.name").lowercase()
	val userHome = File(System.getProperty("user.home"))
	return when {
		osName.contains("win") -> File(System.getenv("APPDATA") ?: File(userHome, "AppData/Roaming").path)
		else -> File(System.getenv("XDG_CONFIG_HOME") ?: File(userHome, ".config").path)
	}
}

private fun cacheRoot(): File {
	val osName = System.getProperty("os.name").lowercase()
	val userHome = File(System.getProperty("user.home"))
	return when {
		osName.contains("win") -> File(System.getenv("LOCALAPPDATA") ?: File(userHome, "AppData/Local").path)
		else -> File(System.getenv("XDG_CACHE_HOME") ?: File(userHome, ".cache").path)
	}
}

private fun FileRef.toFile(): File = File(value)

private fun File.ensureDirectory() {
	if (exists()) {
		check(isDirectory) { "Path is not a directory: $absolutePath" }
	} else {
		check(mkdirs()) { "Failed to create directory: $absolutePath" }
	}
}
