package me.paxton.yanamix.feature.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 串行化单配置对象设置的状态持有者辅助：
 * - 以 [CoroutineStart.UNDISPATCHED] 和操作 [Mutex] 保证首次加载先进入临界区，后续编辑按调用顺序排在其后；
 * - 首次加载完成前触发的编辑先乐观更新内存态并记录为变换函数，加载完成后在已持久化快照上按序重放；
 * - 非取消读取/解码失败经 [SettingsWriteErrors.reportRead] 上报并标记 [loadFailed]，后续编辑不再写回仓储，
 *   绝不用占位默认值覆盖持久化原件；
 * - 取消异常在所有 `try/catch` 中原样重抛。
 */
internal class SerializedSettingsStateHolder<T>(
    initialValue: T,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors,
    private val tag: String,
    private val readOperation: String,
    private val load: suspend () -> T,
    private val persist: suspend ((T) -> T) -> T,
) {
    private val _state = MutableStateFlow(initialValue)
    val state: StateFlow<T> = _state.asStateFlow()

    private val operations = Mutex()
    private var initialized = false
    private var loadFailed = false
    private var confirmedState: T = initialValue
    private var pendingEdits = 0
    private val initialEdits = mutableListOf<(T) -> T>()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().ensureActive()
            operations.withLock {
                try {
                    val loaded = load()
                    confirmedState = loaded
                    _state.value = initialEdits.fold(loaded) { current, transform -> transform(current) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    loadFailed = true
                    _state.value = confirmedState
                    writeErrors.reportRead(tag, readOperation, error)
                } finally {
                    initialized = true
                    initialEdits.clear()
                }
            }
        }
    }

    fun update(
        operation: String,
        transform: (T) -> T,
        onPersisted: ((T) -> Unit)? = null,
    ) {
        if (loadFailed) {
            writeErrors.reportLoadFailedEdit(tag, operation)
            return
        }
        if (!initialized) initialEdits += transform
        _state.value = transform(_state.value)
        pendingEdits++
        var decremented = false
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                currentCoroutineContext().ensureActive()
                operations.withLock {
                    if (loadFailed) {
                        if (!decremented) {
                            decremented = true
                            pendingEdits--
                        }
                        if (pendingEdits == 0) {
                            _state.value = confirmedState
                        }
                        writeErrors.reportLoadFailedEdit(tag, operation)
                        return@withLock
                    }
                    val persisted = try {
                        persist(transform)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        if (!decremented) {
                            decremented = true
                            pendingEdits--
                        }
                        if (pendingEdits == 0) {
                            _state.value = confirmedState
                        }
                        writeErrors.report(tag, operation, error)
                        return@withLock
                    }
                    confirmedState = persisted
                    if (!decremented) {
                        decremented = true
                        pendingEdits--
                    }
                    if (pendingEdits == 0) {
                        _state.value = confirmedState
                    }
                    onPersisted?.invoke(persisted)
                }
            } finally {
                if (!decremented) {
                    decremented = true
                    pendingEdits--
                    if (pendingEdits == 0) {
                        _state.value = confirmedState
                    }
                }
            }
        }
        if (job.isCancelled && !decremented) {
            decremented = true
            pendingEdits--
            if (pendingEdits == 0) {
                _state.value = confirmedState
            }
        }
    }
}
