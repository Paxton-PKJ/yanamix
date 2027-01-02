package me.paxton.yanamix.platform.api.logging

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * 线程安全的运行时最低日志级别控制器。
 *
 * - 通过 [MutableStateFlow] 持有当前生效的 [LogLevel]，调用方读取 [currentLevel] 无锁且实时生效。
 * - 支持通过可选的 [SettingsStore] 加载与持久化诊断用 Verbose 覆盖开关（使发布包无需重编即可临时开启
 *   `LogLevel.Verbose`，排查结束后可干净恢复到 [defaultLevel]）。
 * - 持久化读写失败走 [onFailure]（默认 stderr），不经过 [AppLogger] 避免递归。
 */
class LogLevelController(
    val defaultLevel: LogLevel = LogLevel.Verbose,
    private val settingsStore: SettingsStore? = null,
    private val settingsKey: String = DIAGNOSTIC_VERBOSE_OVERRIDE_KEY,
    private val onFailure: (String, Throwable) -> Unit = ::reportLogStorageFailureToStderr,
) {
    private val _minLevel = MutableStateFlow(defaultLevel)
    val minLevel: StateFlow<LogLevel> = _minLevel.asStateFlow()

    val currentLevel: LogLevel
        get() = _minLevel.value

    private val _diagnosticVerboseEnabled = MutableStateFlow(false)
    val diagnosticVerboseEnabled: StateFlow<Boolean> = _diagnosticVerboseEnabled.asStateFlow()

    /** 避免启动异步加载覆盖运行期已发生的显式级别修改。 */
    private val explicitlyModified = AtomicBoolean(false)

    /** 立即更新运行期最低日志级别，无需重启。 */
    fun setMinLevel(level: LogLevel) {
        explicitlyModified.set(true)
        _minLevel.value = level
    }

    /** 立即恢复到构建默认级别，并关闭内存态诊断 Verbose 覆盖标志。 */
    fun resetToDefault() {
        explicitlyModified.set(true)
        _diagnosticVerboseEnabled.value = false
        _minLevel.value = defaultLevel
    }

    /**
     * 从 [SettingsStore] 加载持久化的诊断 Verbose 覆盖开关。
     * 若加载完成前已发生显式级别变更，则不覆盖最新运行态。
     */
    suspend fun loadPersistedOverride() {
        val store = settingsStore ?: return
        val enabled = try {
            store.readBoolean(settingsKey) == true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onFailure("读取诊断日志级别覆盖设置失败（key=$settingsKey）", error)
            return
        }
        if (explicitlyModified.get()) return
        _diagnosticVerboseEnabled.value = enabled
        _minLevel.value = if (enabled) LogLevel.Verbose else defaultLevel
    }

    /**
     * 切换诊断 Verbose 覆盖开关：持久化到 [SettingsStore] 并立即更新生效的最低日志级别。
     * 关闭时恢复到 [defaultLevel]。
     *
     * 若持久化写入失败（非 [CancellationException]），通过 [onFailure] 上报并仍应用内存态运行期覆盖，
     * 返回 `false` 表示未持久化（仅本次会话生效）；返回 `true` 表示持久化成功或未配置 [settingsStore]。
     */
    suspend fun setDiagnosticVerboseEnabled(enabled: Boolean): Boolean {
        var persisted = true
        val store = settingsStore
        if (store != null) {
            try {
                store.writeBoolean(settingsKey, enabled)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                persisted = false
                onFailure("写入诊断日志级别覆盖设置失败（key=$settingsKey）", error)
            }
        }
        explicitlyModified.set(true)
        _diagnosticVerboseEnabled.value = enabled
        _minLevel.value = if (enabled) LogLevel.Verbose else defaultLevel
        return persisted
    }

    companion object {
        const val DIAGNOSTIC_VERBOSE_OVERRIDE_KEY = "logging.diagnostic_verbose_override"
    }
}
