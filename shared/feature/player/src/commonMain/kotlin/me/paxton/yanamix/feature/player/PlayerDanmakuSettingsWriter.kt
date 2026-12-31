package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

/** UI 传递操作而非组合期快照；仓储在写锁内把操作应用到最新持久值。 */
internal class PlayerDanmakuSettingsWriter(
    private val scope: CoroutineScope,
    private val repository: DanmakuSettingsRepository,
    private val logger: AppLogger?,
    private val onFailure: ((String, Throwable) -> Unit)?,
) {
    private val operations = Mutex()
    private fun write(operation: String, block: suspend () -> Unit) = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        currentCoroutineContext().ensureActive()
        operations.withLock {
            try {
                block()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                // app-shell 将此出口接到现有 SettingsWriteErrors（日志 + 双语 Snackbar）。
                reportDanmakuSettingsWriteFailure(logger, onFailure, operation, error)
            }
        }
    }

    fun updateConfig(transform: (DanmakuConfig) -> DanmakuConfig) = write("弹幕渲染设置") {
        var previous: DanmakuConfig? = null
        val updated = repository.updateConfig {
            previous = it
            transform(it)
        }
        if (previous?.enabled != updated.enabled) logDanmakuToggle(logger, updated.enabled)
    }

    fun addBlocklistEntry(pattern: String, isRegex: Boolean) {
        val trimmed = pattern.trim()
        if (trimmed.isEmpty()) return
        write("添加弹幕屏蔽词") {
            repository.updateBlocklist { entries ->
                if (entries.any { it.pattern == trimmed }) entries else entries + BlocklistEntry(trimmed, isRegex)
            }
        }
    }

    fun removeBlocklistEntry(entry: BlocklistEntry) = write("删除弹幕屏蔽词") {
        repository.updateBlocklist { entries -> entries.filterNot { it.pattern == entry.pattern } }
    }

    fun toggleBlocklistEntry(entry: BlocklistEntry, enabled: Boolean) = write("弹幕屏蔽词开关") {
        repository.updateBlocklist { entries ->
            entries.map { if (it.pattern == entry.pattern) it.copy(enabled = enabled) else it }
        }
    }
}

/** 手动选集绑定持久化的写入操作名（同时供壳层区分绑定保存失败的 Snackbar 展示与其余设置）。 */
const val DanmakuBindingSaveOperation: String = "弹幕选集绑定"

/** 自动加载前读取手动选集绑定失败时的读取操作名。 */
internal const val DanmakuBindingReadOperation: String = "读取弹幕选集绑定"

/**
 * 格式化脱敏后的异常类型详情（仅保留异常与首个不同根因的类简单名，不读取 `message` 或堆栈），
 * 供未捕获异常与加载/读写失败日志共用，避免本机路径或签名查询串泄漏到日志。
 */
internal fun formatSanitizedDanmakuThrowableDetail(error: Throwable): String {
    val errorType = error::class.simpleName ?: "Throwable"
    val causeType = error.firstDistinctCauseType()
    return if (causeType != null) {
        "exception_type=$errorType, cause_type=$causeType"
    } else {
        "exception_type=$errorType"
    }
}

/**
 * 将手动选集绑定写入失败以脱敏诊断形式写入 [AppLogger]：
 * 保留操作名与异常/根因类型（不读取或透传原始 `Throwable` 及 `message`），避免本机路径或签名查询串
 * 经控制台/持久化日志进入日志查看器（docs/development/logging.md:25）。
 */
fun logSanitizedDanmakuBindingWriteFailure(
    logger: AppLogger?,
    operation: String,
    error: Throwable,
) {
    if (logger == null) return
    val detail = formatSanitizedDanmakuThrowableDetail(error)
    logger.log(
        level = LogLevel.Error,
        tag = "PlayerDanmakuEffect",
        message = "设置写入失败: $operation ($detail)",
        cause = null,
    )
}

private fun Throwable.firstDistinctCauseType(): String? {
    val seen = mutableSetOf(this)
    var current = cause
    while (current != null && seen.add(current)) {
        if (current::class != this::class) return current::class.simpleName ?: "Throwable"
        current = current.cause
    }
    return null
}

internal fun reportDanmakuSettingsWriteFailure(
    logger: AppLogger?,
    onFailure: ((String, Throwable) -> Unit)?,
    operation: String,
    error: Throwable,
) {
    if (onFailure != null) {
        onFailure.invoke(operation, error)
    } else if (operation == DanmakuBindingSaveOperation) {
        logSanitizedDanmakuBindingWriteFailure(logger, operation, error)
    } else {
        logger?.log(LogLevel.Error, "PlayerDanmakuEffect", "设置写入失败: $operation", cause = error)
    }
}

internal fun reportDanmakuSettingsReadFailure(
    logger: AppLogger?,
    onFailure: ((String, Throwable) -> Unit)?,
    operation: String,
    error: Throwable,
) {
    if (onFailure != null) onFailure.invoke(operation, error)
    else {
        val errorType = error::class.simpleName ?: "Throwable"
        logger?.log(
            LogLevel.Error,
            "PlayerDanmakuEffect",
            "设置读取失败: $operation (type=$errorType)",
            cause = null,
            context = danmakuUiLogContext(),
        )
    }
}
