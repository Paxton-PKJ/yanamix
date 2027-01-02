package me.paxton.yanamix.platform.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.time.Instant
import java.util.Locale
import java.util.Properties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.appearance.SystemAppearanceProvider
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticBundleExporter
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.AtomicFileWriter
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

fun desktopPlatformModule(): Module = module {
	single { DesktopAppPaths() }
	single { DesktopSystemSecureStorage(get()) } bind SecureStorage::class
	single { CachingTokenStore(DesktopTokenStore(get())) }.onClose { it?.close() } bind TokenStore::class
	single { DesktopSettingsStore(get()) } bind SettingsStore::class
	single { DesktopSystemLanguageProvider } bind SystemLanguageProvider::class
	single { DesktopSystemAppearanceProvider(logger = get()) }.onClose { it?.close() } bind SystemAppearanceProvider::class
	single { DesktopNetworkMonitor(logger = get()) }.onClose { it?.close() } bind NetworkMonitor::class
	single { DesktopAppFileSystem(get()) } bind AppFileSystem::class
	// 日志跨进程存活（ADR-0068「一条阶段间依赖」）：内存段容量沿用原先的 2000，另落盘到 logs 目录。
	// 依赖 AppFileSystem 取目录，故其 init 已建好该目录；LaunchLogFileStore 仍会在首次写入前自行确认。
	single {
		PlatformLogResources(
			logsDirectory = File(get<AppFileSystem>().directories.logs.value),
			delegate = DesktopAppLogger,
			defaultMinLevel = resolveDesktopDefaultLogLevel(),
			settingsStore = get(),
		)
	} onClose { it?.close() }
	single { get<PlatformLogResources>().levelController }
	single { get<PlatformLogResources>().storage } bind LogStorage::class
	single<AppLogger> { get<PlatformLogResources>().logger }
	single {
		FileCrashReporter(
			logsDirectory = File(get<AppFileSystem>().directories.logs.value),
			platformId = "desktop",
		)
	} bind CrashReporter::class
	single<DiagnosticBundleExporter> { DesktopDiagnosticBundleExporter(fileSystem = get()) }
		// Eager PlatformServices is the concrete production lifecycle root: resolving it constructs the
		// appearance/network listeners, persistent log drain, and filesystem directory initializer.
		single(createdAtStart = true) {
			DesktopPlatformServices(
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

internal const val DESKTOP_LOG_LEVEL_PROPERTY = "yanamix.log.level"
internal const val DESKTOP_BUILD_MODE_PROPERTY = "yanamix.build.mode"
private const val JPACKAGE_APP_PATH_PROPERTY = "jpackage.app-path"

internal fun resolveDesktopDefaultLogLevel(
	explicitLevel: String? = System.getProperty(DESKTOP_LOG_LEVEL_PROPERTY),
	buildMode: String? = System.getProperty(DESKTOP_BUILD_MODE_PROPERTY),
	jpackageAppPath: String? = System.getProperty(JPACKAGE_APP_PATH_PROPERTY),
): LogLevel {
	explicitLevel?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
		LogLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }?.let { return it }
	}
	buildMode?.trim()?.lowercase(Locale.ROOT)?.let { mode ->
		when (mode) {
			"release" -> return LogLevel.Info
			"debug" -> return LogLevel.Verbose
		}
	}
	return if (!jpackageAppPath.isNullOrBlank()) LogLevel.Info else LogLevel.Verbose
}

class DesktopTokenStore(private val secureStorage: SecureStorage) : TokenStore {
	override suspend fun read(key: String): String? = secureStorage.read(SecureStorageKey("token.$key"))

	override suspend fun write(key: String, value: String?) = secureStorage.write(SecureStorageKey("token.$key"), value)
}

class DesktopSettingsStore private constructor(
	private val store: DesktopStringFileStore,
) : SettingsStore {
	constructor(paths: DesktopAppPaths) : this(
		DesktopStringFileStore(File(paths.configDirectory, "settings.properties")),
	)

	internal constructor(
		file: File,
		atomicFileWriter: AtomicFileWriter,
	) : this(DesktopStringFileStore(file, atomicFileWriter))

	override suspend fun readString(key: String): String? = store.read(key)

	override suspend fun writeString(key: String, value: String?) = store.write(key, value)

	override suspend fun readBoolean(key: String): Boolean? = store.read(key)?.toBooleanStrictOrNull()

	override suspend fun writeBoolean(key: String, value: Boolean?) = store.write(key, value?.toString())

	override suspend fun writeBatch(entries: List<SettingsStoreEntry>) {
		if (entries.isEmpty()) return
		val updates = entries.map { entry ->
			when (entry) {
				is SettingsStoreEntry.StringEntry -> entry.key to entry.value
				is SettingsStoreEntry.BooleanEntry -> entry.key to entry.value?.toString()
			}
		}
		store.writeBatch(updates)
	}
}

class DesktopSystemSecureStorage(paths: DesktopAppPaths = DesktopAppPaths()) : SecureStorage {
	private val backend: DesktopSecureStorageBackend = when {
		isWindows() -> WindowsCredentialManagerStorage(paths.credentialPrefix)
		isLinux() -> LinuxSecretServiceStorage
		else -> UnsupportedDesktopSecureStorage
	}

	override suspend fun read(key: SecureStorageKey): String? = backend.read(key)

	override suspend fun write(key: SecureStorageKey, value: String?) {
		if (value == null) {
			backend.remove(key)
		} else {
			backend.write(key, value)
		}
	}

	override suspend fun remove(key: SecureStorageKey) = backend.remove(key)
}

internal interface NetworkInterfaceSnapshot {
	val name: String?
	val displayName: String?
	val isUp: Boolean
	val isLoopback: Boolean
	val isVirtual: Boolean
	val isPointToPoint: Boolean
	val inetAddresses: Sequence<InetAddress>
}

private fun readSystemNetworkInterfaces(): Sequence<NetworkInterfaceSnapshot>? =
	NetworkInterface.getNetworkInterfaces()?.asSequence()?.map { networkInterface ->
		object : NetworkInterfaceSnapshot {
			override val name: String?
				get() = networkInterface.name
			override val displayName: String?
				get() = networkInterface.displayName
			override val isUp: Boolean
				get() = networkInterface.isUp
			override val isLoopback: Boolean
				get() = networkInterface.isLoopback
			override val isVirtual: Boolean
				get() = networkInterface.isVirtual
			override val isPointToPoint: Boolean
				get() = networkInterface.isPointToPoint
			override val inetAddresses: Sequence<InetAddress>
				get() = networkInterface.inetAddresses?.asSequence().orEmpty()
		}
	}

private fun InetAddress.isUsableNetworkAddress(): Boolean =
	!isLoopbackAddress && !isAnyLocalAddress && !isLinkLocalAddress && !isMulticastAddress

private val EXCLUDED_INTERFACE_NAME_PATTERN = Regex(
	"^(?:lo\\d*|docker\\d*|br-[0-9a-f]+|veth[0-9a-z_-]*|virbr\\d*|vmnet\\d*|vboxnet\\d*|" +
		"vnet\\d*|vnic\\d*|cni\\d*|flannel[0-9a-z._-]*|podman\\d*|cali[0-9a-f]+|weave|" +
		"kube-[0-9a-z._-]*|wsl\\d*|tun\\d*|tap\\d*|utun\\d*|wg\\d*|tailscale\\d*|zt[0-9a-z]*|" +
		"teredo[0-9a-z._-]*|isatap[0-9a-z._-]*|sit\\d*|gif\\d*|stf\\d*|ip6tnl\\d*|" +
		"dummy\\d*|awdl\\d*|llw\\d*)$",
)

private val EXCLUDED_DISPLAY_NAME_KEYWORDS = listOf(
	"docker",
	"vethernet",
	"hyper-v",
	"wsl",
	"virtualbox",
	"vbox",
	"vmware",
	"vmnet",
	"virtual ethernet",
	"host-only",
	"parallels",
	"qemu",
	"tap-windows",
	"wintun",
	"wireguard",
	"tailscale",
	"zerotier",
	"teredo",
	"isatap",
	"6to4",
	"loopback",
	"kernel debug",
	"wan miniport",
	"wi-fi direct virtual",
	"pseudo-interface",
	"vpn",
)

private fun isExcludedVirtualAdapter(
	name: String?,
	displayName: String?,
	isPointToPoint: Boolean,
): Boolean {
	val normalizedName = name?.trim()?.lowercase(Locale.ROOT).orEmpty()
	val normalizedDisplayName = displayName?.trim()?.lowercase(Locale.ROOT).orEmpty()
	if (normalizedName.isNotEmpty() && EXCLUDED_INTERFACE_NAME_PATTERN.matches(normalizedName)) {
		return true
	}
	if (normalizedDisplayName.isNotEmpty() &&
		EXCLUDED_DISPLAY_NAME_KEYWORDS.any { keyword -> normalizedDisplayName.contains(keyword) }
	) {
		return true
	}
	// Exclude unnamed point-to-point tunnel adapters while allowing named active routed uplinks (e.g. ppp0).
	if (isPointToPoint && normalizedName.isEmpty() && normalizedDisplayName.isEmpty()) {
		return true
	}
	return false
}

class DesktopNetworkMonitor internal constructor(
	private val logger: AppLogger? = null,
	private val pollIntervalMs: Long = DESKTOP_NETWORK_POLL_INTERVAL_MS,
	dispatcher: CoroutineDispatcher = Dispatchers.IO,
	private val interfaceProvider: () -> Sequence<NetworkInterfaceSnapshot>? = ::readSystemNetworkInterfaces,
) : NetworkMonitor {
	constructor(logger: AppLogger? = null) : this(
		logger = logger,
		pollIntervalMs = DESKTOP_NETWORK_POLL_INTERVAL_MS,
		dispatcher = Dispatchers.IO,
		interfaceProvider = ::readSystemNetworkInterfaces,
	)

	private val mutableState = MutableStateFlow(readCurrentState())
	private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
		if (failure !is CancellationException) {
			logger?.log(
				level = LogLevel.Error,
				tag = LOG_TAG,
				message = "Uncaught failure in DesktopNetworkMonitor background scope.",
				cause = failure,
			)
		}
	}
	internal val monitorScope = CoroutineScope(SupervisorJob() + dispatcher + exceptionHandler)

	override val state: StateFlow<NetworkState> = mutableState.asStateFlow()

	init {
		monitorScope.launch {
			while (true) {
				// The JDK has no cross-platform network-interface change callback; polling keeps desktop diagnostics current.
				delay(pollIntervalMs)
				mutableState.value = readCurrentState()
			}
		}
	}

	fun close() = monitorScope.cancel()

	private fun readCurrentState(): NetworkState {
		val interfaces = try {
			interfaceProvider()
		} catch (e: SocketException) {
			logInterfaceQueryFailure("Failed to enumerate network interfaces; reporting offline.", e)
			return NetworkState(isOnline = false, type = NetworkType.Offline)
		} ?: return NetworkState(isOnline = false, type = NetworkType.Offline)

		val hasActiveInterface = try {
			interfaces.any(::isActiveUsableInterface)
		} catch (e: SocketException) {
			logInterfaceQueryFailure("Failed to iterate network interfaces; reporting offline.", e)
			false
		}

		return if (hasActiveInterface) {
			NetworkState(isOnline = true, type = NetworkType.Other)
		} else {
			NetworkState(isOnline = false, type = NetworkType.Offline)
		}
	}

	private fun isActiveUsableInterface(networkInterface: NetworkInterfaceSnapshot): Boolean =
		try {
			networkInterface.isUp &&
				!networkInterface.isLoopback &&
				!networkInterface.isVirtual &&
				!isExcludedVirtualAdapter(
					name = networkInterface.name,
					displayName = networkInterface.displayName,
					isPointToPoint = networkInterface.isPointToPoint,
				) &&
				networkInterface.inetAddresses.any(InetAddress::isUsableNetworkAddress)
		} catch (e: SocketException) {
			logInterfaceQueryFailure("Failed to inspect network interface; skipping interface.", e)
			false
		}

	private fun logInterfaceQueryFailure(message: String, cause: SocketException) {
		logger?.log(
			level = LogLevel.Warning,
			tag = LOG_TAG,
			message = message,
			cause = cause,
		)
	}

	private companion object {
		const val DESKTOP_NETWORK_POLL_INTERVAL_MS = 2_000L
		const val LOG_TAG = "DesktopNetworkMonitor"
	}
}

object DesktopSystemLanguageProvider : SystemLanguageProvider {
	override fun currentLanguageTag(): String = Locale.getDefault().toLanguageTag()
}

class DesktopAppFileSystem(paths: DesktopAppPaths) : JvmAppFileSystem() {
	override val directories: AppDirectories = AppDirectories(
		cache = FileRef(paths.cacheDirectory.absolutePath),
		database = FileRef(paths.databaseDirectory.absolutePath),
		settings = FileRef(paths.configDirectory.absolutePath),
		downloads = FileRef(paths.downloadsDirectory.absolutePath),
		fonts = FileRef(paths.fontsDirectory.absolutePath),
		logs = FileRef(paths.logsDirectory.absolutePath),
	)

	init {
		paths.configDirectory.ensureDirectory()
		paths.cacheDirectory.ensureDirectory()
		paths.databaseDirectory.ensureDirectory()
		paths.downloadsDirectory.ensureDirectory()
		paths.fontsDirectory.ensureDirectory()
		paths.logsDirectory.ensureDirectory()
	}
}

object DesktopAppLogger : AppLogger {
	override fun log(
		level: LogLevel,
		tag: String,
		message: String,
		cause: Throwable?,
		context: LogContext?,
	) {
		DiagnosticAppLogs.record(level.name, tag, message)
		// 在 tag 中编码域与操作，形如 `EmbyDatasource[Library/获取继续观看]`。
		// domain 用枚举 name（`Library`）而非本地化文案：控制台输出面向开发者、须跨语言稳定；
		// 本地化只发生在应用内日志查看器（见 ADR-0048）。
		// 两者现均可空（传输层都不写），全空时不追加空方括号。
		val contextParts = listOfNotNull(context?.domain?.name, context?.operation)
		val enrichedTag = if (contextParts.isEmpty()) {
			tag
		} else {
			"$tag[${contextParts.joinToString("/")}]"
		}

		val line = "${Instant.now()} ${level.name}/$enrichedTag: $message"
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
	override val systemLanguageProvider: SystemLanguageProvider,
	override val systemAppearanceProvider: SystemAppearanceProvider,
	override val networkMonitor: NetworkMonitor,
	override val fileSystem: AppFileSystem,
	override val logger: AppLogger,
	override val crashReporter: CrashReporter,
) : PlatformServices

internal interface DesktopSecureStorageBackend {
	suspend fun read(key: SecureStorageKey): String?
	suspend fun write(key: SecureStorageKey, value: String)
	suspend fun remove(key: SecureStorageKey)
}

internal class WindowsCredentialManagerStorage(
	private val prefix: String = "Yanamix/",
	private val api: () -> Advapi32 = { Advapi32.INSTANCE },
) : DesktopSecureStorageBackend {
	override suspend fun read(key: SecureStorageKey): String? = withContext(Dispatchers.IO) {
		val credentialPointer = PointerByReference()
		val exists = api().CredReadW(WString(windowsTargetName(key)), CRED_TYPE_GENERIC, 0, credentialPointer)
		if (!exists) {
			val error = Native.getLastError()
			if (error == ERROR_NOT_FOUND) return@withContext null
			error("Failed to read Windows credential ${key.value}: Win32 error $error")
		}
		try {
			val credential = CREDENTIAL(credentialPointer.value)
			credential.read()
			credential.CredentialBlob?.getByteArray(0, credential.CredentialBlobSize)?.decodeToString()
		} finally {
			api().CredFree(credentialPointer.value)
		}
	}

	override suspend fun write(key: SecureStorageKey, value: String) = withContext(Dispatchers.IO) {
		val bytes = value.encodeToByteArray()
		Memory(bytes.size.toLong()).use { blob ->
			blob.write(0, bytes, 0, bytes.size)
			val credential = CREDENTIAL().apply {
				Flags = 0
				Type = CRED_TYPE_GENERIC
				TargetName = WString(windowsTargetName(key))
				Comment = WString("Yanamix desktop secure storage")
				CredentialBlobSize = bytes.size
				CredentialBlob = blob
				Persist = CRED_PERSIST_LOCAL_MACHINE
				UserName = WString("Yanamix")
			}
			credential.write()
			if (!api().CredWriteW(credential, 0)) {
				error("Failed to write Windows credential ${key.value}: Win32 error ${Native.getLastError()}")
			}
		}
	}

	override suspend fun remove(key: SecureStorageKey) = withContext(Dispatchers.IO) {
		if (!api().CredDeleteW(WString(windowsTargetName(key)), CRED_TYPE_GENERIC, 0)) {
			val error = Native.getLastError()
			if (error != ERROR_NOT_FOUND) {
				error("Failed to delete Windows credential ${key.value}: Win32 error $error")
			}
		}
	}

	private fun windowsTargetName(key: SecureStorageKey): String = "$prefix${key.value}"
}

private const val CRED_TYPE_GENERIC = 1
private const val CRED_PERSIST_LOCAL_MACHINE = 2
private const val ERROR_NOT_FOUND = 1168

/** Enumerates only the confirmed portable namespace, never the installed or another UUID's keys. */
internal fun removeWindowsPortableCredentials(prefix: String, api: Advapi32 = Advapi32.INSTANCE) {
	require(Regex("Yanamix/portable/(stable|preview|nightly)/[0-9a-f-]{36}/").matches(prefix))
	val count = com.sun.jna.ptr.IntByReference()
	val credentials = PointerByReference()
	if (!api.CredEnumerateW(WString("$prefix*"), 0, count, credentials)) {
		val error = Native.getLastError()
		if (error == ERROR_NOT_FOUND) return
		error("Failed to enumerate portable Windows credentials: Win32 error $error")
	}
	try {
		val targets = (0 until count.value).map { index ->
			val pointer = credentials.value.getPointer(index.toLong() * Native.POINTER_SIZE)
			val credential = CREDENTIAL(pointer).apply { read() }
			require(credential.Type == CRED_TYPE_GENERIC) { "Unexpected credential type in portable namespace" }
			val target = requireNotNull(credential.TargetName).toString()
			require(target.startsWith(prefix)) { "Credential enumeration escaped the portable namespace" }
			target
		}
		var failure: IllegalStateException? = null
		for (target in targets) {
			if (!api.CredDeleteW(WString(target), CRED_TYPE_GENERIC, 0)) {
				val error = Native.getLastError()
				if (error != ERROR_NOT_FOUND) {
					val deletionFailure = IllegalStateException("Failed to delete portable Windows credential: Win32 error $error")
					if (failure == null) failure = deletionFailure else failure.addSuppressed(deletionFailure)
				}
			}
		}
		failure?.let { throw it }
	} finally {
		api.CredFree(credentials.value)
	}
}

private object LinuxSecretServiceStorage : DesktopSecureStorageBackend {
	override suspend fun read(key: SecureStorageKey): String? = withContext(Dispatchers.IO) {
		val result = runSecretTool("lookup", key)
		when (result.exitCode) {
			0 -> result.output.trimEnd('\r', '\n')
			1 -> null
			else -> error(secretToolError("read", key, result))
		}
	}

	override suspend fun write(key: SecureStorageKey, value: String) = withContext(Dispatchers.IO) {
		val result = runSecretTool("store", key, "--label", "Yanamix ${key.value}", input = value)
		if (result.exitCode != 0) {
			error(secretToolError("write", key, result))
		}
	}

	override suspend fun remove(key: SecureStorageKey) = withContext(Dispatchers.IO) {
		val result = runSecretTool("clear", key)
		if (result.exitCode != 0 && result.exitCode != 1) {
			error(secretToolError("delete", key, result))
		}
	}

	private fun runSecretTool(command: String, key: SecureStorageKey, vararg extraArgs: String, input: String? = null): ProcessResult {
		val process = ProcessBuilder(
			listOf("secret-tool", command) + extraArgs + listOf("application", "Yanamix", "key", key.value),
		).redirectErrorStream(true).start()
		if (input != null) {
			process.outputStream.bufferedWriter().use { writer -> writer.write(input) }
		} else {
			process.outputStream.close()
		}
		val stdout = ByteArrayOutputStream()
		process.inputStream.use { inputStream -> inputStream.copyTo(stdout) }
		return ProcessResult(process.waitFor(), stdout.toString(Charsets.UTF_8))
	}

	private fun secretToolError(action: String, key: SecureStorageKey, result: ProcessResult): String =
		"Failed to $action Linux Secret Service secret ${key.value}: exit ${result.exitCode}; ${result.output}"
}

private object UnsupportedDesktopSecureStorage : DesktopSecureStorageBackend {
	override suspend fun read(key: SecureStorageKey): String? = unsupported()
	override suspend fun write(key: SecureStorageKey, value: String) = unsupported()
	override suspend fun remove(key: SecureStorageKey) = unsupported()

	private fun unsupported(): Nothing = error(
		"Desktop system secure storage is supported on Windows Credential Manager and Linux Secret Service only.",
	)
}

private data class ProcessResult(
	val exitCode: Int,
	val output: String,
)

@Structure.FieldOrder(
	"Flags",
	"Type",
	"TargetName",
	"Comment",
	"LastWritten",
	"CredentialBlobSize",
	"CredentialBlob",
	"Persist",
	"AttributeCount",
	"Attributes",
	"TargetAlias",
	"UserName",
)
internal open class CREDENTIAL() : Structure() {
	@JvmField var Flags: Int = 0
	@JvmField var Type: Int = 0
	@JvmField var TargetName: WString? = null
	@JvmField var Comment: WString? = null
	@JvmField var LastWritten: FILETIME = FILETIME()
	@JvmField var CredentialBlobSize: Int = 0
	@JvmField var CredentialBlob: Pointer? = null
	@JvmField var Persist: Int = 0
	@JvmField var AttributeCount: Int = 0
	@JvmField var Attributes: Pointer? = null
	@JvmField var TargetAlias: WString? = null
	@JvmField var UserName: WString? = null

	constructor(pointer: Pointer) : this() {
		useMemory(pointer)
	}
}

@Structure.FieldOrder("dwLowDateTime", "dwHighDateTime")
internal open class FILETIME : Structure() {
	@JvmField var dwLowDateTime: Int = 0
	@JvmField var dwHighDateTime: Int = 0
}

internal interface Advapi32 : StdCallLibrary {
	fun CredReadW(targetName: WString, type: Int, flags: Int, credential: PointerByReference): Boolean
	fun CredWriteW(credential: CREDENTIAL, flags: Int): Boolean
	fun CredDeleteW(targetName: WString, type: Int, flags: Int): Boolean
	fun CredEnumerateW(filter: WString, flags: Int, count: com.sun.jna.ptr.IntByReference, credentials: PointerByReference): Boolean
	fun CredFree(buffer: Pointer)

	companion object {
		val INSTANCE: Advapi32 = Native.load("Advapi32", Advapi32::class.java)
	}
}

class DesktopAppPaths(private val portableProfile: DesktopPortableProfile? = DesktopPortableRuntime.profile) {
	val configDirectory: File = portableProfile?.dataDirectory?.toFile() ?: appDataRoot().resolve("Yanamix")
	val cacheDirectory: File = portableProfile?.dataDirectory?.resolve("cache")?.toFile() ?: desktopCacheDirectory()
	val databaseDirectory: File = configDirectory.resolve("database")
	val downloadsDirectory: File = portableProfile?.dataDirectory?.resolve("downloads")?.toFile()
		?: File(System.getProperty("user.home"), "Downloads").resolve("Yanamix")
	val credentialPrefix: String = portableProfile?.credentialPrefix ?: "Yanamix/"
	// 弹幕导入字体文件目录（app 私有 config 区，ADR-0035）。
	val fontsDirectory: File = configDirectory.resolve("fonts")
	// 应用日志滚动文件目录。放 config 区而非 cache 区：cache 可被系统/清理工具回收，而日志要跨进程存活。
	val logsDirectory: File = configDirectory.resolve("logs")
}

private fun isWindows(): Boolean = System.getProperty("os.name").lowercase().contains("win")

private fun isLinux(): Boolean = System.getProperty("os.name").lowercase().contains("linux")

internal class DesktopStringFileStore(
	private val file: File,
	private val atomicFileWriter: AtomicFileWriter = AtomicFileWriter.Default,
) {
	private val writeMutex = Mutex()

	@Volatile
	private var snapshot: Map<String, String>? = null

	suspend fun read(key: String): String? {
		snapshot?.let { return it[key] }
		return loadSnapshot()[key]
	}

	suspend fun write(key: String, value: String?) = writeBatch(listOf(key to value))

	suspend fun writeBatch(entries: List<Pair<String, String?>>) = withContext(Dispatchers.IO) {
		if (entries.isEmpty()) return@withContext
		writeMutex.withLock {
			file.parentFile?.ensureDirectory()
			val current = snapshot ?: loadPropertiesMap()
			val updated = current.toMutableMap().apply {
				entries.forEach { (key, value) ->
					if (value != null) {
						put(key, value)
					} else {
						remove(key)
					}
				}
			}.toMap()
			val properties = Properties().apply {
				updated.forEach { (k, v) -> setProperty(k, v) }
			}
			atomicFileWriter.write(file) { output ->
				properties.store(output, "Yanamix desktop platform store")
			}
			snapshot = updated
		}
	}

	private suspend fun loadSnapshot(): Map<String, String> = withContext(Dispatchers.IO) {
		writeMutex.withLock {
			snapshot?.let { return@withLock it }
			loadPropertiesMap().also { snapshot = it }
		}
	}

	private fun loadPropertiesMap(): Map<String, String> {
		val properties = Properties().apply {
			if (file.exists()) {
				file.inputStream().use(::load)
			}
		}
		return buildMap(properties.size) {
			for (name in properties.stringPropertyNames()) {
				put(name, properties.getProperty(name))
			}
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

private fun desktopCacheDirectory(): File {
	val overridePath = System.getProperty("yanamix.desktop.cacheDir")?.takeIf { it.isNotBlank() }
	return overridePath?.let(::File) ?: cacheRoot().resolve("Yanamix")
}

private fun File.ensureDirectory() {
	if (exists()) {
		check(isDirectory) { "Path is not a directory: $absolutePath" }
	} else {
		check(mkdirs()) { "Failed to create directory: $absolutePath" }
	}
}
