package me.paxton.yanamix.feature.player

import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.player.PlayerInteractionSettingsRepository
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMaxPercent
import me.paxton.yanamix.videoplayer.api.PlayerVolumeMinPercent

/**
 * 桌面端播放器音量与静音状态的防抖持久化控制器。
 *
 * - 连续拖动音量滑块只做可取消的防抖等待（[debounceDelay]），避免高频磁盘写入阻塞播放命令；
 * - 防抖结束、切换静音或退出刷盘后，变更进入串行持久化队列，由独立于页面 [scope] `Job` 的协程顺序落盘，
 *   不会因后续静音、退出或页面作用域销毁而被取消；
 * - 队列排空后自动释放临时持久化作用域，不遗留后台协程；
 * - 存储写入失败只记录日志，不打断播放；[CancellationException] 原样传播。
 */
internal class DesktopVolumePersistenceController(
    private val repository: PlayerInteractionSettingsRepository,
    private val scope: CoroutineScope,
    private val appLogger: AppLogger? = null,
    private val debounceDelay: Duration = DefaultDebounceDelay,
) {
    private val stateLock = Any()
    private val persistenceContext: CoroutineContext = scope.coroutineContext.minusKey(Job)

    // 仅处于防抖等待中、尚未进入持久化队列的音量值。
    private var debouncedVolumePercent: Int? = null
    // 仅承载可取消的 delay(debounceDelay) 等待，绝不直接执行 repository.updateConfig。
    private var debounceJob: Job? = null

    // 已进入串行持久化队列的最新待写音量与静音状态。
    private var queuedVolumePercent: Int? = null
    private var queuedMuted: Boolean? = null
    // 当前正在串行落盘的持久化协程，独立于页面 scope 的 Job。
    private var persistJob: Job? = null

    fun onVolumeChanged(percent: Int) {
        val clamped = percent.coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
        lateinit var newDebounceJob: Job
        val previousDebounce = withPlayerEventQueueLock(stateLock) {
            debouncedVolumePercent = clamped
            val previous = debounceJob
            newDebounceJob = scope.launch(start = CoroutineStart.LAZY) {
                delay(debounceDelay)
                promoteDebouncedVolumeToQueue(expectedJob = coroutineContext[Job])
            }
            debounceJob = newDebounceJob
            previous
        }
        previousDebounce?.cancel()
        newDebounceJob.start()
    }

    fun onMutedChanged(muted: Boolean) {
        var previousDebounce: Job? = null
        val drainToStart = withPlayerEventQueueLock(stateLock) {
            previousDebounce = debounceJob
            debounceJob = null
            val pendingVolume = debouncedVolumePercent
            debouncedVolumePercent = null
            if (pendingVolume != null) {
                queuedVolumePercent = pendingVolume
            }
            queuedMuted = muted
            prepareDrainLocked()
        }
        previousDebounce?.cancel()
        drainToStart?.start()
    }

    fun flushPending() {
        var previousDebounce: Job? = null
        val drainToStart = withPlayerEventQueueLock(stateLock) {
            previousDebounce = debounceJob
            debounceJob = null
            val pendingVolume = debouncedVolumePercent
            debouncedVolumePercent = null
            if (pendingVolume != null) {
                queuedVolumePercent = pendingVolume
            }
            if (queuedVolumePercent != null || queuedMuted != null) {
                prepareDrainLocked()
            } else {
                null
            }
        }
        previousDebounce?.cancel()
        drainToStart?.start()
    }

    private fun promoteDebouncedVolumeToQueue(expectedJob: Job?) {
        val drainToStart = withPlayerEventQueueLock(stateLock) {
            if (debounceJob !== expectedJob) return@withPlayerEventQueueLock null
            debounceJob = null
            val pendingVolume = debouncedVolumePercent ?: return@withPlayerEventQueueLock null
            debouncedVolumePercent = null
            queuedVolumePercent = pendingVolume
            prepareDrainLocked()
        }
        drainToStart?.start()
    }

    private fun prepareDrainLocked(): Job? {
        if (persistJob != null) return null
        val drainScope = CoroutineScope(SupervisorJob() + persistenceContext)
        val job = drainScope.launch(start = CoroutineStart.LAZY) {
            try {
                while (true) {
                    val next = withPlayerEventQueueLock(stateLock) {
                        val volume = queuedVolumePercent
                        val muted = queuedMuted
                        if (volume == null && muted == null) {
                            persistJob = null
                            null
                        } else {
                            queuedVolumePercent = null
                            queuedMuted = null
                            PendingWrite(volumePercent = volume, muted = muted)
                        }
                    } ?: break
                    persistUpdate(volumePercent = next.volumePercent, muted = next.muted)
                }
            } finally {
                withPlayerEventQueueLock(stateLock) {
                    if (persistJob === coroutineContext[Job]) {
                        persistJob = null
                    }
                }
                drainScope.cancel()
            }
        }
        persistJob = job
        return job
    }

    private suspend fun persistUpdate(volumePercent: Int?, muted: Boolean?) {
        if (volumePercent == null && muted == null) return
        try {
            repository.updateConfig { current ->
                current.copy(
                    desktopVolumePercent = volumePercent ?: current.desktopVolumePercent,
                    desktopMuted = muted ?: current.desktopMuted,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            val errorType = error::class.simpleName ?: "Throwable"
            appLogger?.log(
                LogLevel.Warning,
                LOG_TAG,
                "桌面音量设置保存失败 (type=$errorType)",
                cause = null,
                context = LogContext(domain = LogDomain.Playback),
            )
        }
    }

    private data class PendingWrite(
        val volumePercent: Int?,
        val muted: Boolean?,
    )

    companion object {
        val DefaultDebounceDelay: Duration = 250.milliseconds
        private const val LOG_TAG = "DesktopVolumePersistence"
    }
}
