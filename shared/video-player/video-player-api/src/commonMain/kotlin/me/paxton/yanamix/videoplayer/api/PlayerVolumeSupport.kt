package me.paxton.yanamix.videoplayer.api

import kotlinx.coroutines.flow.StateFlow

const val PlayerVolumeMinPercent: Int = 0
const val PlayerVolumeMaxPercent: Int = 100
const val PlayerVolumeDefaultPercent: Int = 100

/**
 * 播放器音频音量与静音状态的只读快照。
 *
 * [volumePercent] 始终归一化到 `[PlayerVolumeMinPercent, PlayerVolumeMaxPercent]`（`0..100`）；
 * [isMuted] 与 [volumePercent] 相互独立（静音时保留用户调节的音量百分比，取消静音后原样恢复）。
 */
data class PlayerVolumeState(
    val volumePercent: Int = PlayerVolumeDefaultPercent,
    val isMuted: Boolean = false,
)

/**
 * 播放器内音量调节与静音控制的**可选**后端能力。
 *
 * 为什么不放进 [MediaPlayer]：桌面端需要播放器内音量与静音控制（经 libmpv `volume`/`mute` 属性驱动），
 * 而 Android / TV 沿用系统音量流与触摸手势控制，把该能力作为必实现方法会强迫其他后端提供无效桩。
 * 可选接口让调用方以 `player as? PlayerVolumeSupport` 做能力门控（与 [PlayerScreenshotSupport]、
 * [PlayerStatsOverlayVisibilitySupport] 同一口径）。
 *
 * 契约：
 * - [setVolumePercent] 将输入夹紧到 `0..100` 后写入底层音频属性；
 * - [setMuted] 切换静音状态，不覆盖已保存的音量百分比；
 * - 失败一律作为**动作级** [PlayerResult.Failure] 返回，不得将 [MediaPlayer.state] 切到 [PlayerState.Error]
 *   或发射 [PlayerEvent.ErrorOccurred]；
 * - 调用方取消时按 [kotlinx.coroutines.CancellationException] 原样传播；
 * - 播放器释放后调用必须安全返回 `PlayerResult.Failure(PlayerError.InvalidState(...))`，不得触碰已释放句柄。
 */
interface PlayerVolumeSupport {
    val volumeState: StateFlow<PlayerVolumeState>

    suspend fun setVolumePercent(percent: Int): PlayerResult<Unit>

    suspend fun setMuted(muted: Boolean): PlayerResult<Unit>
}
