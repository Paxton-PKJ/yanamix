package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

/**
 * 设置写入失败的出口：记日志并交给 [onFailure] 展示（app-shell 接 Snackbar）。
 *
 * 设置类 Holder 在写失败时经此出口上报，避免异常抛进 Holder 作用域（根页作用域还会连带取消），
 * 并由各 Holder 在无更新编辑排队时把内存态收敛回最近一次已确认持久化值。
 */
class SettingsWriteErrors(
    private val logger: AppLogger? = null,
    private val onFailure: (Throwable) -> Unit = {},
) {
    /** @param tag 发起写入的实现类名（日志标签契约：tag 用实现类身份）。 */
    fun report(tag: String, operation: String, error: Throwable) {
        logger?.log(LogLevel.Error, tag, "设置写入失败: $operation", cause = error)
        onFailure(error)
    }

    /** 持久化设置读取失败日志出口：与写入失败区分，不标为「设置写入失败」，且不透传原始异常消息以防泄露路径或私有配置。 */
    fun reportRead(tag: String, operation: String, error: Throwable) {
        val errorType = error::class.simpleName ?: "Throwable"
        logger?.log(LogLevel.Error, tag, "设置读取失败: $operation (type=$errorType)", cause = null)
    }

    /** 持久化设置读取失败后拒绝编辑的脱敏上报出口：记脱敏日志并通知展示层，不泄露路径或原始异常消息。 */
    fun reportLoadFailedEdit(tag: String, operation: String) {
        logger?.log(LogLevel.Error, tag, "设置读取失败后拒绝写入: $operation", cause = null)
        onFailure(IllegalStateException("Settings could not be loaded; changes were not saved"))
    }

    /** 局部非致命失败告警出口（如文件选择器失败）：仅记录异常类型，不透传原始路径或私有配置，也不触发全局写失败提示。 */
    fun reportWarning(tag: String, operation: String, error: Throwable? = null) {
        val errorType = error?.let { it::class.simpleName ?: "Throwable" } ?: "None"
        logger?.log(LogLevel.Warning, tag, "Settings warning: $operation (type=$errorType)", cause = null)
    }

    /** 持久化设置/缓存写入失败的脱敏日志出口：不透传原始异常消息或 cause，仅记录操作名与异常类型。 */
    fun logSanitizedWrite(tag: String, operation: String, error: Throwable) {
        val errorType = error::class.simpleName ?: "Throwable"
        logger?.log(LogLevel.Error, tag, "设置写入失败: $operation (type=$errorType)", cause = null)
    }

    /** Records a structured Info breadcrumb after a setting edit or maintenance action succeeds. */
    fun reportInfo(
        tag: String,
        operation: String,
        message: String,
        domain: LogDomain? = null,
        extras: Map<String, String>? = null,
    ) {
        logger?.log(
            level = LogLevel.Info,
            tag = tag,
            message = message,
            cause = null,
            context = LogContext(
                domain = domain,
                operation = operation,
                extras = extras,
            ),
        )
    }
}

/** 启动一次设置写入；失败经 [errors] 上报，取消原样传播。 */
fun CoroutineScope.launchSettingsWrite(
    errors: SettingsWriteErrors,
    tag: String,
    operation: String,
    write: suspend () -> Unit,
): Job = launch {
    try {
        write()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        errors.report(tag, operation, error)
    }
}
