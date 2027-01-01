package me.paxton.yanamix.platform.api

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import me.paxton.yanamix.platform.api.network.NetworkType
import me.paxton.yanamix.platform.api.storage.SecureStorage
import me.paxton.yanamix.platform.api.storage.SecureStorageKey
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider

class PlatformApiContractTest {
    @Test
    fun storageContractsCanBeImplementedByMemoryFakes() {
        val tokenStore = MemoryTokenStore()
        val secureStorage = MemorySecureStorage()
        val settingsStore = MemorySettingsStore()

        runSuspend { tokenStore.write("session", "token") }
        runSuspend { secureStorage.write(SecureStorageKey("secret"), "value") }
        runSuspend { settingsStore.writeBoolean("dark", value = true) }

        assertEquals("token", runSuspend { tokenStore.read("session") })
        assertEquals("value", runSuspend { secureStorage.read(SecureStorageKey("secret")) })
        assertEquals(expected = true, actual = runSuspend { settingsStore.readBoolean("dark") })
    }

    @Test
    fun loggerCrashReporterAndFileSystemCanBeComposed() {
        val services = FakePlatformServices()
        val file = FileRef("cache/example.bin")
        val bytes = byteArrayOf(1, 2, 3)

        services.logger.log(LogLevel.Info, tag = "test", message = "hello")
        services.crashReporter.record(IllegalStateException("boom"))
        runSuspend { services.fileSystem.writeBytes(file, bytes) }

        assertEquals(NetworkType.Wifi, services.networkMonitor.state.value.type)
        assertEquals(NetworkType.Wifi, services.networkMonitor.currentState.type)
        assertEquals("en", services.systemLanguageProvider.currentLanguageTag())
        assertContentEquals(bytes, runSuspend { services.fileSystem.readBytes(file) })
        assertTrue(runSuspend { services.fileSystem.exists(file) })
    }

    @Test
    fun fileSystemDeleteCanBeImplemented() {
        val fileSystem = MemoryFileSystem()
        val file = FileRef("cache/example.bin")

        runSuspend { fileSystem.writeBytes(file, byteArrayOf(1)) }
        runSuspend { fileSystem.delete(file) }

        assertFalse(runSuspend { fileSystem.exists(file) })
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            },
        )
        return outcome!!.getOrThrow()
    }

    private class FakePlatformServices : PlatformServices {
        override val tokenStore: TokenStore = MemoryTokenStore()
        override val secureStorage: SecureStorage = MemorySecureStorage()
        override val settingsStore: SettingsStore = MemorySettingsStore()
        override val systemLanguageProvider: SystemLanguageProvider = FixedSystemLanguageProvider()
        override val systemAppearanceProvider: SystemAppearanceProvider = FixedSystemAppearanceProvider()
        override val networkMonitor: NetworkMonitor = FixedNetworkMonitor()
        override val fileSystem: AppFileSystem = MemoryFileSystem()
        override val logger: AppLogger = RecordingLogger()
        override val crashReporter: CrashReporter = RecordingCrashReporter()
    }

    private class MemoryTokenStore : TokenStore {
        private val values = mutableMapOf<String, String>()

        override suspend fun read(key: String): String? = values[key]

        override suspend fun write(key: String, value: String?) {
            if (value == null) {
                values.remove(key)
            } else {
                values[key] = value
            }
        }
    }

    private class MemorySecureStorage : SecureStorage {
        private val values = mutableMapOf<SecureStorageKey, String>()

        override suspend fun read(key: SecureStorageKey): String? = values[key]

        override suspend fun write(key: SecureStorageKey, value: String?) {
            if (value == null) {
                values.remove(key)
            } else {
                values[key] = value
            }
        }

        override suspend fun remove(key: SecureStorageKey) {
            values.remove(key)
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()

        override suspend fun readString(key: String): String? = strings[key]

        override suspend fun writeString(key: String, value: String?) {
            if (value == null) {
                strings.remove(key)
            } else {
                strings[key] = value
            }
        }

        override suspend fun readBoolean(key: String): Boolean? = booleans[key]

        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) {
                booleans.remove(key)
            } else {
                booleans[key] = value
            }
        }
    }

    private class FixedNetworkMonitor : NetworkMonitor {
        override val state: StateFlow<NetworkState> = MutableStateFlow(
            NetworkState(
            isOnline = true,
            type = NetworkType.Wifi,
            ),
        )
    }

    private class FixedSystemLanguageProvider : SystemLanguageProvider {
        override fun currentLanguageTag(): String = "en"
    }

    private class MemoryFileSystem : AppFileSystem {
        private val values = mutableMapOf<FileRef, ByteArray>()

        override val directories: AppDirectories = AppDirectories(
            cache = FileRef("cache"),
            database = FileRef("database"),
            settings = FileRef("settings"),
            downloads = FileRef("downloads"),
            fonts = FileRef("fonts"),
            logs = FileRef("logs"),
        )

        override suspend fun exists(file: FileRef): Boolean = values.containsKey(file)

        override suspend fun readBytes(file: FileRef): ByteArray = values.getValue(file)

        override suspend fun writeBytes(file: FileRef, bytes: ByteArray) {
            values[file] = bytes
        }

        override suspend fun delete(file: FileRef) {
            values.remove(file)
        }

        override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) = Unit
        override suspend fun createDirectories(directory: FileRef) = Unit
        override suspend fun moveAtomically(source: FileRef, target: FileRef) {
            val bytes = values.remove(source) ?: error("file not found: ${source.value}")
            values[target] = bytes
        }
    }

    private class RecordingLogger : AppLogger {
        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) = Unit
    }

    private class RecordingCrashReporter : CrashReporter {
        override fun record(error: Throwable, context: Map<String, String>) = Unit
    }
}
