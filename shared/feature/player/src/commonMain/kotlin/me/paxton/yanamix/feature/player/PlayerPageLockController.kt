package me.paxton.yanamix.feature.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerStatsOverlayVisibilitySupport
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState
import me.paxton.yanamix.ui.strings.AppStrings

/**
 * 播放页全页锁定的**生产所有者**：把「锁定 / 解除」这一对页面会话动作与它们的跨层前置收敛在一处，
 * PlayerRoute 只做透明转发（与 PlayerScreenshotActionController 同一分工）。
 *
 * 为什么锁定不能是「点一下就把 boolean 置真」：
 * - native 统计 OSD 由后端直接画在画面上，**不受 Compose 子树卸载影响**。锁定承诺「全页只剩解除按钮」，
 *   若统计还亮着就违背承诺。故锁定必须**先抑制成功再呈现锁态**；抑制失败就**不锁定**并给局部提示，
 *   而不是把用户锁进一个仍显示统计、且没有常规退出路径的页面。
 * - 截图可能在途（用户刚点了截图、保存尚未返回）。锁定前必须取消它，否则会在锁定后仍写出截图文件——那
 *   既穿透了锁态，也让用户在一个只剩解除按钮的页面上莫名多出一张图。
 *
 * 解除的方向相反：**先恢复 UI 可操作**（[PlayerPageLockState.unlock]），再去恢复 native 统计；恢复失败只给
 * 局部提示，绝不因为一次恢复失败把用户困在锁定态。
 *
 * 任务生命周期（这是本类与「裸几行布尔」的关键差别）：
 * - 所有 native 动作（抑制 / 恢复）都在同一把 [nativeOps] 下**串行**执行，绝不并发——否则「解除的恢复」
 *   与「再次锁定的抑制」会交错，旧恢复可能把新锁覆盖掉。
 * - [epoch] 是「最新意图」编号：每次锁定 / 解除 / 退出自增。旧任务的迟到结果若发现编号已变，**既不写锁态、
 *   也不写提示**（尤其不能把新一轮已经置上的状态清掉）。
 * - [onExit]（退出播放页 / [dispose]）会**取消**在途任务并拒绝迟到结果：退出动画期间 route 被保留时，
 *   晚返回的 native 抑制不得再把页面锁上。
 *
 * 与「换集 / 退出」的隔离：抑制发生在哪台 player 上，就只从**那一台**恢复（[suppressedOnPlayer]）。这样即便
 * 期间发生换 player 或退出，也不会有旧任务把「恢复」写到新实例上。
 */
internal class PlayerPageLockController(
    private val lockState: PlayerPageLockState,
    private val scope: CoroutineScope,
    private val screenshotController: PlayerScreenshotActionController,
    private val logger: AppLogger? = null,
) {
    private val _notice = MutableStateFlow<PlayerFeedbackNotice?>(null)
    val notice: StateFlow<PlayerFeedbackNotice?> = _notice.asStateFlow()

    /**
     * 锁定前置（取消在途截图 + 抑制 native 统计）正在进行。对外**可观察**：PlayerRoute 据此让截图入口
     * 在等待期间保持禁用，避免「native 抑制还没回来、页面尚未锁，用户又点了一次截图」。
     */
    private val _transitioning = MutableStateFlow(false)
    val transitioning: StateFlow<Boolean> = _transitioning.asStateFlow()

    /** 最新意图编号：锁定 / 解除 / 退出各自自增一次；旧任务据此拒绝写锁态与提示。 */
    private var epoch = 0

    /** native 动作（抑制 / 恢复）的串行化边界：同一时刻最多一个在跑，新请求排队而非并发。 */
    private val nativeOps = Mutex()

    /** 当前在途的锁定前置任务；退出 / 释放时取消它。 */
    private var activeJob: Job? = null

    /** 当前是否已对某台 player 施加了抑制；解除时据此决定是否要恢复。 */
    private var statsSuppressed = false
    private var suppressedOnPlayer: MediaPlayer? = null

    /** 已退出 / 已释放：不再接受任何锁定请求，也不让迟到结果写回。 */
    private var exiting = false

    fun dismissNotice() {
        _notice.value = null
    }

    /**
     * 截图**执行期**门控：锁定中或锁定前置（抑制 native 统计）在途时返回 false。
     *
     * 读的是**实时值**（[exiting] / [lockState] 的当前值 / [_transitioning].value），不是 UI 的
     * `collectAsState` 重组快照——从「截图按钮被点到」到「点击回调执行」之间锁态可能已经翻转（例如抑制统计
     * 在途），此时即便按钮在点击那一刻还是 enabled，也必须拒绝再起一轮截图，否则锁定后仍会写出截图、穿透锁态。
     *
     * [exiting] 也要拒绝：退出动画期间 route 仍被保留（[onExit] 刚取消了在途截图），若此时点击回调放行，
     * 又会起一轮截图并可能在页面滑走后才写出图片文件。[onActive] 恢复活跃后条件自动回到正常。
     *
     * 生产 Route 的截图点击回调**直接调用本方法**（而不是读可能落后的重组快照），是这条门控的唯一实现处。
     */
    fun canStartScreenshot(): Boolean = !exiting && !lockState.isLocked && !_transitioning.value

    /**
     * 请求锁定。无 native 统计抑制能力的后端（经典 mpv / Android / 假装配）直接置锁；有该能力的后端
     * 先抑制成功再置锁。
     */
    fun requestLock(player: MediaPlayer?) {
        if (exiting || lockState.isLocked || _transitioning.value) return
        // 锁定第一步：取消在途截图并清提示，杜绝锁定后仍写出截图（穿透锁态）。
        screenshotController.cancelActive()
        _notice.value = null

        val support = player as? PlayerStatsOverlayVisibilitySupport
        if (support == null) {
            // 无 native 抑制能力：发布锁态前再确认一次没有在途截图（取消与置锁之间可能又起一轮）。
            screenshotController.cancelActive()
            lockState.lock()
            return
        }
        val request = ++epoch
        _transitioning.value = true
        activeJob = scope.launch {
            try {
                val result = nativeOps.withLock { suppressSafely(support, true) }
                if (request != epoch) return@launch // 已被更新的意图 / 退出取代：迟到结果不写
                when (result) {
                    is PlayerResult.Success -> {
                        // 锁态发布前**再次**取消在途截图：等待 native 抑制的窗口里入口曾短暂可用，
                        // 可能又起了一轮截图；不取消仍会在锁定后写出截图文件。
                        screenshotController.cancelActive()
                        if (request != epoch) return@launch
                        statsSuppressed = true
                        suppressedOnPlayer = player
                        lockState.lock()
                    }
                    is PlayerResult.Failure -> {
                        logger?.log(
                            LogLevel.Warning,
                            PlayerPageLockLogTag,
                            "锁定前抑制统计 OSD 失败: ${result.error.message}",
                        )
                        _notice.value = PlayerFeedbackNotice(
                            text = lockSuppressFailedText(),
                            severity = AppSnackbarSeverity.Error,
                        )
                    }
                    null -> _notice.value = PlayerFeedbackNotice(
                        text = lockSuppressFailedText(),
                        severity = AppSnackbarSeverity.Error,
                    )
                }
            } finally {
                // 只在仍是**本次**请求时归位前置态：onExit（取消旧 job）→ onActive → 新 requestLock 会把
                // _transitioning 重新置真，被取消的旧 job 的 finally 可能延迟到这里才执行；若无条件清零，
                // 就会把新请求的门控清掉（截图在 native 抑制仍挂起时重新可用）。epoch 变化即代表本请求已被
                // 更新的意图取代，其迟到结果（含 finally）不得触碰新状态——与锁态 / 提示同一口径。
                if (request == epoch) _transitioning.value = false
            }
        }
    }

    /**
     * 请求解除。先恢复 UI 可操作，再恢复 native 统计（失败仅局部提示）。
     */
    fun requestUnlock() {
        if (exiting) return
        val request = ++epoch
        lockState.unlock()
        val target = suppressedOnPlayer
        if (!statsSuppressed) return
        statsSuppressed = false
        suppressedOnPlayer = null
        val support = target as? PlayerStatsOverlayVisibilitySupport ?: return
        activeJob = scope.launch {
            val result = nativeOps.withLock { suppressSafely(support, false) }
            if (request != epoch) return@launch
            when (result) {
                is PlayerResult.Success -> Unit
                is PlayerResult.Failure -> {
                    logger?.log(
                        LogLevel.Warning,
                        PlayerPageLockLogTag,
                        "解除锁定时恢复统计 OSD 失败: ${result.error.message}",
                    )
                    _notice.value = PlayerFeedbackNotice(
                        text = unlockRestoreFailedText(),
                        severity = AppSnackbarSeverity.Warning,
                    )
                }
                null -> _notice.value = PlayerFeedbackNotice(
                    text = unlockRestoreFailedText(),
                    severity = AppSnackbarSeverity.Warning,
                )
            }
        }
    }

    /**
     * 退出播放页（isExiting）：取消在途锁定任务并拒绝其迟到结果——退出动画期间 route 仍被保留，
     * 若晚返回的 native 抑制还能置锁，用户就在离开时被锁进一个正在滑走的页面。
     */
    fun onExit() {
        if (exiting) return
        exiting = true
        epoch += 1
        activeJob?.cancel()
        activeJob = null
        _transitioning.value = false
        _notice.value = null
    }

    /**
     * 恢复活跃：退出动画被重入中止（同一 route 槽位 isExiting 回到 false）时调用。
     *
     * [onExit] 把 exiting 永久置真以拒绝迟到结果；若退出并未真正发生（动画取消 / 重入），必须显式清除它，
     * 否则该 controller 会永久拒绝再次锁定。epoch 再自增一次，把退出前那批任务隔离出去——它们的迟到结果
     * 不能再写新活跃状态。幂等：仅在 exiting 为真时动作（首次组合与重复重组不受影响）。
     */
    fun onActive() {
        if (!exiting) return
        exiting = false
        epoch += 1
    }

    /** route 卸载：与 [onExit] 同一语义（scope 本身也会被取消，二者互为兜底）。 */
    fun dispose() = onExit()

    /**
     * 执行一次 native 抑制 / 恢复，"普通 Exception 不逃逸"：记日志并当作失败（返回 null）。
     *
     * 刻意**不** catch `Throwable`：取消（[CancellationException]）与 VM 级 Error（OOM 等）必须继续向上抛，
     * 不能被伪装成「锁定失败」，与截图动作同一口径（贯穿调用链的语义一致）。
     */
    private suspend fun suppressSafely(
        support: PlayerStatsOverlayVisibilitySupport,
        suppressed: Boolean,
    ): PlayerResult<Unit>? = try {
        support.setStatsOverlaySuppressed(suppressed)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        logger?.log(
            LogLevel.Warning,
            PlayerPageLockLogTag,
            "锁定统计 OSD 操作异常 (suppressed=$suppressed): ${error.lockLogDescription()}",
        )
        null
    }
}

/** 技术描述：只含类型与 message，不带媒体 URI / token 等值。 */
private fun Throwable.lockLogDescription(): String =
    "${this::class.simpleName}: ${message?.takeIf { it.isNotBlank() } ?: "(no message)"}"

internal const val PlayerPageLockLogTag = "PlayerRoute"

internal fun lockSuppressFailedText(): UiText =
    UiText.Resource(AppStrings.player_lock_suppress_failed)

internal fun unlockRestoreFailedText(): UiText =
    UiText.Resource(AppStrings.player_unlock_restore_failed)
