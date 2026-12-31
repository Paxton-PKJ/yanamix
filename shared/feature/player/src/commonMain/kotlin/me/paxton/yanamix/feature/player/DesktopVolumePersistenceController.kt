package me.paxton.yanamix.feature.player

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
 * - 连续拖动音量滑块只做防抖落盘（[debounceDelay]），避免高频磁盘写入阻塞播放命令；
 * - 切换静音立即合并最新待写音量与静音位落盘；
 * - 退出播放器调用 [flushPending] 将尚未落盘的最后一次滑块变更刷入存储。
 * - 存储写入失败只记录日志，不打断播放；[CancellationException] 原样传播。
 */
internal class DesktopVolumePersistenceController(
    private val repository: PlayerInteractionSettingsRepository,
    private val scope: CoroutineScope,
    private val appLogger: AppLogger? = null,
    private val debounceDelay: Duration = DefaultDebounceDelay,
) {
    private var pendingVolumePercent: Int? = null
    private var debounceJob: Job? = null

    fun onVolumeChanged(percent: Int) {
        val clamped = percent.coerceIn(PlayerVolumeMinPercent, PlayerVolumeMaxPercent)
        pendingVolumePercent = clamped
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceDelay)
            val toPersist = pendingVolumePercent ?: return@launch
            pendingVolumePercent = null
            persistUpdate(volumePercent = toPersist, muted = null)
        }
    }

    fun onMutedChanged(muted: Boolean) {
        debounceJob?.cancel()
        debounceJob = null
        val pendingVolume = pendingVolumePercent
        pendingVolumePercent = null
        scope.launch {
            persistUpdate(volumePercent = pendingVolume, muted = muted)
        }
    }

    fun flushPending() {
        debounceJob?.cancel()
        debounceJob = null
        val pendingVolume = pendingVolumePercent ?: return
        pendingVolumePercent = null
        scope.launch {
            withContext(NonCancellable) {
                persistUpdate(volumePercent = pendingVolume, muted = null)
            }
        }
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

    companion object {
        val DefaultDebounceDelay: Duration = 250.milliseconds
        private const val LOG_TAG = "DesktopVolumePersistence"
    }
}
